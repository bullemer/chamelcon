package tv.matchday.camera.cloud

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Recordings on the phone and their upload to the bucket.
 *
 * Layout: <app movies dir>/Matchday/<yyyyMMdd_HHmmss_mode>/part-001.mp4 …
 *   `part-001.mp4.part`   piece being written (renamed when complete; left-overs of a killed
 *                         app are removed by the next upload run)
 *   `part-001.mp4.upload` multipart state (upload id, ETags of finished parts) for resuming
 *   `part-001.mp4.done`   uploaded, local copy kept ("keep on phone")
 */
object CloudUploads {
    private const val WORK = "cloud-upload"
    private const val PART = 16 * 1024 * 1024
    private const val LEGACY_MARKER = ".recording"

    /** The session being recorded right now. In memory on purpose: it ends with the process. */
    @Volatile private var activeSession: File? = null

    /** Shown by the cloud screen: what the worker is doing (same process). */
    @Volatile var current: String? = null
    @Volatile var progress: Float = 0f
    @Volatile var lastError: String? = null
    @Volatile var lastDone: String? = null

    fun root(ctx: Context) = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir, "Matchday")

    /** Name of a recording that starts now: `20261204_153000_<mode>`. */
    fun sessionName(mode: String): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_" + mode

    /** New session folder [name] (see [sessionName]) for a recording. */
    fun newSession(ctx: Context, name: String): File = File(root(ctx), name).apply { mkdirs(); activeSession = this }

    fun finishSession(ctx: Context, dir: File) {
        if (activeSession == dir) activeSession = null
        if (dir.listFiles().isNullOrEmpty()) dir.delete()  // stopped before the first key frame
        schedule(ctx)
    }

    /** Removes what a killed app left behind: unfinished pieces (not playable) and empty folders. */
    private fun cleanUp(ctx: Context) {
        root(ctx).listFiles().orEmpty().filter { it.isDirectory && it != activeSession }.forEach { d ->
            d.listFiles().orEmpty().filter { it.name.endsWith(".part") || it.name.endsWith(".upload.tmp") || it.name == LEGACY_MARKER }.forEach { it.delete() }
            if (d.listFiles().isNullOrEmpty()) d.delete()
        }
    }

    /** True while a stream is being recorded (uploads then respect the speed limit). */
    val recording get() = activeSession != null

    /** Uploaded pieces whose phone copy was kept ("keep a copy"). */
    fun kept(ctx: Context): List<File> = root(ctx).listFiles().orEmpty().filter { it.isDirectory }
        .flatMap { d -> d.listFiles().orEmpty().filter { it.name.endsWith(".mp4") && File(it.path + ".done").exists() } }

    /** Deletes the kept copies (they are in the bucket); returns how many. */
    fun deleteKept(ctx: Context): Int {
        val files = kept(ctx)
        files.forEach { it.delete(); File(it.path + ".done").delete() }
        root(ctx).listFiles().orEmpty().filter { it.isDirectory && it != activeSession && it.listFiles().isNullOrEmpty() }.forEach { it.delete() }
        return files.size
    }

    /**
     * One line for the streaming screens and the start screen: an upload problem, the running
     * upload, or what is waiting; null when there is nothing to say.
     */
    fun statusLine(ctx: Context): String? {
        lastError?.let { return "⚠ Upload problem: $it" }
        current?.let { return "Uploading ${it.substringAfterLast('/')}: ${(progress * 100).toInt()} %" }
        val n = pending(ctx).size
        return if (n > 0) "$n piece(s) waiting for upload" else null
    }

    /** Recorded pieces not uploaded yet, oldest first. */
    fun pending(ctx: Context): List<File> = root(ctx).listFiles().orEmpty().filter { it.isDirectory }
        .flatMap { d -> d.listFiles().orEmpty().filter { it.name.endsWith(".mp4") && !File(it.path + ".done").exists() } }
        .sortedBy { it.path }

    fun isRecording(f: File) = f.parentFile == activeSession

    /**
     * Starts (or queues) the upload with the network rule from the settings. Needs complete
     * bucket settings only: pieces recorded earlier are uploaded even after recording was
     * switched off. Returns false when the settings are incomplete.
     */
    fun schedule(ctx: Context): Boolean {
        val c = CloudConfig.load(ctx)
        if (!c.canUpload) return false
        val net = if (c.uploadWhen == CloudConfig.UploadWhen.WIFI) NetworkType.UNMETERED else NetworkType.CONNECTED
        val req = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(net).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        val app = ctx.applicationContext
        kotlin.concurrent.thread(name = "cloud-schedule") {
            runCatching {
                val wm = WorkManager.getInstance(app)
                // A running upload is not interrupted (it would lose the part in flight): the new
                // run follows it. A job that only waits (retry delay, or an older network rule)
                // is replaced, or new pieces and "Upload now" would queue behind its delay.
                val running = wm.getWorkInfosForUniqueWork(WORK).get().any { it.state == androidx.work.WorkInfo.State.RUNNING }
                wm.enqueueUniqueWork(WORK, if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, req)
            }
        }
        return true
    }

    /**
     * A network with working internet for the upload. Chosen explicitly: the process may be
     * bound to a camera network without internet (Falcon hotspot, router at the pitch).
     */
    private fun internet(ctx: Context, unmeteredOnly: Boolean): android.net.Network? {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val ok = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }.filter { (_, c) ->
            c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                (!unmeteredOnly || c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        }
        // A VPN is the route the system uses when present; otherwise prefer the unmetered network.
        return (ok.firstOrNull { it.second.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) }
            ?: ok.firstOrNull { it.second.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
            ?: ok.firstOrNull())?.first
    }

    /** S3 client whose connections use [internet]; fails with a retryable error when there is none. */
    fun client(ctx: Context, c: CloudConfig): S3Client {
        val app = ctx.applicationContext
        return S3Client(c, open = { url ->
            (internet(app, c.uploadWhen == CloudConfig.UploadWhen.WIFI)
                ?: throw IOException(if (c.uploadWhen == CloudConfig.UploadWhen.WIFI) "no Wi-Fi with internet" else "no internet connection"))
                .openConnection(url)
        }, limitKbps = { if (recording) CloudConfig.load(app).limitKbps else 0 })
    }

    /** A finished piece: upload now unless the settings say "after the stream". */
    fun pieceDone(ctx: Context) {
        if (CloudConfig.load(ctx).uploadWhen != CloudConfig.UploadWhen.AFTER) schedule(ctx)
    }

    class UploadWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
        override fun doWork(): Result {
            val c = CloudConfig.load(applicationContext)
            if (!c.canUpload) return Result.success()
            val client = client(applicationContext, c)
            cleanUp(applicationContext)
            tryForeground("Uploading recordings …")
            try {
                while (!isStopped) {
                    val next = pending(applicationContext).firstOrNull {
                        !(c.uploadWhen == CloudConfig.UploadWhen.AFTER && isRecording(it))
                    } ?: break
                    upload(client, c, next)
                }
                lastError = null
                return Result.success()
            } catch (e: S3Client.S3Error) {
                lastError = "${e.message}"
                return if (e.permanent) Result.failure() else Result.retry()
            } catch (e: IOException) {
                // Stopped by the system (time limit, network gone): not an error, it resumes.
                if (!isStopped) lastError = "Network: ${e.message ?: e.javaClass.simpleName} (retrying)"
                return Result.retry()
            } finally {
                current = null; progress = 0f
            }
        }

        private fun upload(client: S3Client, c: CloudConfig, f: File) {
            val key = c.objectKey(f.parentFile!!.name, f.name)
            current = "${f.parentFile!!.name}/${f.name}"; progress = 0f
            val stateFile = File(f.path + ".upload")
            val len = f.length()
            if (len < PART) {
                client.put(key, f.readBytes(), "video/mp4")
            } else {
                var st = stateFile.takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
                    ?.takeIf { it.optString("key") == key && it.optInt("part") == PART }
                if (st == null) {
                    st = JSONObject().put("key", key).put("part", PART).put("uploadId", client.createMultipart(key, "video/mp4")).put("etags", JSONArray())
                    writeAtomically(stateFile, st.toString())
                }
                val uploadId = st.getString("uploadId")
                val etags = st.getJSONArray("etags")
                val parts = ((len + PART - 1) / PART).toInt()
                val buf = ByteArray(PART)
                try {
                    RandomAccessFile(f, "r").use { raf ->
                        for (n in etags.length() + 1..parts) {
                            if (isStopped) throw IOException("stopped")
                            raf.seek((n - 1).toLong() * PART)
                            val l = minOf(PART.toLong(), len - (n - 1).toLong() * PART).toInt()
                            raf.readFully(buf, 0, l)
                            etags.put(client.uploadPart(key, uploadId, n, buf, l))
                            writeAtomically(stateFile, st.toString())
                            progress = n.toFloat() / parts
                            tryForeground("Uploading ${f.parentFile!!.name}/${f.name}: ${(progress * 100).toInt()} %")
                        }
                    }
                    client.complete(key, uploadId, List(etags.length()) { etags.getString(it) })
                } catch (e: S3Client.S3Error) {
                    if (e.code == "NoSuchUpload") { stateFile.delete(); throw IOException("upload expired, starting the piece again") }
                    // The bucket refuses for good (key, rights, region): drop the half upload so it
                    // does not lie in the bucket unseen (and cost), and start clean once settings are fixed.
                    if (e.permanent) { runCatching { client.abort(key, uploadId) }; stateFile.delete() }
                    throw e
                }
            }
            stateFile.delete()
            if (c.keepLocal) File(f.path + ".done").createNewFile() else f.delete()
            lastDone = key
            // Remove empty session folders.
            f.parentFile?.takeIf { d -> d != activeSession && d.listFiles().isNullOrEmpty() }?.delete()
        }

        /** Temp file + rename, so a crash mid-write never leaves a half-written resume state. */
        private fun writeAtomically(f: File, text: String) {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw IOException("could not save ${f.name}") }
        }

        /** Keeps a long upload running as a foreground job (allowed while the app streams or is open). */
        private fun tryForeground(text: String) {
            runCatching {
                val nm = applicationContext.getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel(CHANNEL) == null)
                    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cloud upload", NotificationManager.IMPORTANCE_LOW))
                val n = NotificationCompat.Builder(applicationContext, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_upload)
                    .setContentTitle("Matchday Camera cloud upload").setContentText(text)
                    .setOngoing(true).setOnlyAlertOnce(true).build()
                val info = if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    else ForegroundInfo(NOTIFICATION_ID, n)
                setForegroundAsync(info).get(2, TimeUnit.SECONDS)
            }
        }
    }

    private const val CHANNEL = "upload"
    private const val NOTIFICATION_ID = 7302
}
