package tv.matchday.camera.cloud

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Minimal S3 client: single PUT, multipart upload, delete. Blocking; background threads only. */
class S3Client(
    private val c: CloudConfig,
    /** Opens the connection, e.g. on a chosen network; default: the process's default route. */
    private val open: (URL) -> java.net.URLConnection = { it.openConnection() },
    /** Upload speed limit in kbit/s, asked again for every chunk; 0 = none. */
    private val limitKbps: () -> Int = { 0 },
) {

    /** HTTP status + S3 error code, for deciding between "retry later" and "settings are wrong". */
    class S3Error(val status: Int, val code: String, message: String) : IOException(message) {
        /** Wrong key, bucket, region or permission: retrying does not help. */
        val permanent get() = status in listOf(301, 400, 401, 403, 404, 405) && code != "RequestTimeout" && code != "RequestTimeTooSkewed"
    }

    private val ep = c.endpoint()

    private fun target(key: String): Pair<String, String> {
        // The signed host must equal the Host header: the HTTP stack leaves out a default port.
        val host = URL(ep.base).let { if (it.port > 0 && it.port != it.defaultPort) "${it.host}:${it.port}" else it.host }
        val path = S3Signer.encodePath(if (ep.pathStyle) "/${c.bucket}/$key" else "/$key")
        return host to path
    }

    private class Response(val status: Int, val body: String, val headers: Map<String, List<String>>)

    private fun call(method: String, key: String, query: Map<String, String>, body: ByteArray?, len: Int = body?.size ?: 0,
                     headers: Map<String, String> = emptyMap()): Response {
        val (host, path) = target(key)
        val sha = if (body == null) S3Signer.EMPTY_SHA256 else S3Signer.hex(S3Signer.sha256(body, 0, len))
        val signed = S3Signer.sign(method, host, path, query, headers, sha, c.accessKey, c.secretKey, ep.region, amzDate())
        val qs = query.entries.joinToString("&") { (k, v) -> if (v.isEmpty()) S3Signer.encode(k, true) else "${S3Signer.encode(k, true)}=${S3Signer.encode(v, true)}" }
        val base = URL(ep.base)
        val url = URL("${base.protocol}://$host$path" + if (qs.isNotEmpty()) "?$qs" else "")
        val con = open(url) as HttpURLConnection
        con.instanceFollowRedirects = false  // a redirect (wrong region) must surface, not be re-signed blindly
        try {
            con.requestMethod = method
            con.connectTimeout = 15_000
            con.readTimeout = 120_000
            signed.forEach { (k, v) -> con.setRequestProperty(k, v) }
            if (body != null || method == "PUT" || method == "POST") {
                con.doOutput = true
                con.setFixedLengthStreamingMode(len)
                con.outputStream.use { if (body != null) write(it, body, len) }
            }
            val status = con.responseCode
            val text = (if (status >= 400) con.errorStream else con.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            // CompleteMultipartUpload may answer 200 with an <Error> body.
            if (status >= 300 || text.contains("<Error>")) {
                val code = tag(text, "Code") ?: "HTTP$status"
                throw S3Error(status, code, "$code: ${tag(text, "Message") ?: "HTTP $status"}")
            }
            return Response(status, text, con.headerFields.filterKeys { it != null })
        } finally {
            con.disconnect()
        }
    }

    /** Writes [len] bytes, paced to [limitKbps] so an upload leaves room for a running live stream. */
    private fun write(out: java.io.OutputStream, body: ByteArray, len: Int) {
        var off = 0
        var since = System.nanoTime(); var sent = 0L
        while (off < len) {
            val n = minOf(CHUNK, len - off)
            out.write(body, off, n); off += n
            val kbps = limitKbps()
            if (kbps <= 0) { since = System.nanoTime(); sent = 0; continue }
            sent += n
            val aheadNs = sent * 8_000_000L / kbps - (System.nanoTime() - since)  // time these bytes should take, minus time taken
            if (aheadNs > 1_000_000) try { Thread.sleep(aheadNs / 1_000_000) } catch (e: InterruptedException) { throw IOException("stopped") }
        }
    }

    fun put(key: String, data: ByteArray, contentType: String = "application/octet-stream") {
        call("PUT", key, emptyMap(), data, headers = mapOf("Content-Type" to contentType))
    }

    fun delete(key: String) { call("DELETE", key, emptyMap(), null) }

    fun createMultipart(key: String, contentType: String): String {
        val r = call("POST", key, mapOf("uploads" to ""), ByteArray(0), headers = mapOf("Content-Type" to contentType))
        return tag(r.body, "UploadId") ?: throw IOException("No UploadId in the answer")
    }

    /** Uploads part [n] (1-based, at least 5 MiB except the last) and returns its ETag. */
    fun uploadPart(key: String, uploadId: String, n: Int, data: ByteArray, len: Int): String {
        val r = call("PUT", key, mapOf("partNumber" to n.toString(), "uploadId" to uploadId), data, len)
        return r.headers.entries.firstOrNull { it.key.equals("ETag", true) }?.value?.firstOrNull()
            ?: throw IOException("No ETag for part $n")
    }

    fun complete(key: String, uploadId: String, etags: List<String>) {
        val xml = buildString {
            append("<CompleteMultipartUpload>")
            etags.forEachIndexed { i, e -> append("<Part><PartNumber>${i + 1}</PartNumber><ETag>${escape(e)}</ETag></Part>") }
            append("</CompleteMultipartUpload>")
        }.toByteArray()
        call("POST", key, mapOf("uploadId" to uploadId), xml, headers = mapOf("Content-Type" to "application/xml"))
    }

    fun abort(key: String, uploadId: String) { call("DELETE", key, mapOf("uploadId" to uploadId), null) }

    /** Writes and removes a small object; returns null when that worked, else why not. */
    fun test(): String? = try {
        val key = c.objectKey("", ".matchday-test-${System.currentTimeMillis()}")
        put(key, "Matchday Camera upload test\n".toByteArray(), "text/plain")
        runCatching { delete(key) }  // a key without delete permission is fine
        null
    } catch (e: S3Error) {
        when (e.code) {
            "InvalidAccessKeyId", "SignatureDoesNotMatch" -> "Access key or secret is wrong (${e.code})"
            "NoSuchBucket" -> "Bucket \"${c.bucket}\" not found"
            "AccessDenied" -> "Access denied: wrong secret, or the key may not write to this bucket"
            "PermanentRedirect", "AuthorizationHeaderMalformed" -> "Wrong region for this bucket (${e.code})"
            else -> e.message
        }
    } catch (e: Exception) {
        "Could not reach the storage: ${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private const val CHUNK = 16 * 1024

        fun amzDate(): String = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

        fun tag(xml: String, name: String): String? =
            Regex("<$name>([^<]*)</$name>").find(xml)?.groupValues?.get(1)
                ?.replace("&quot;", "\"")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&amp;", "&")

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}
