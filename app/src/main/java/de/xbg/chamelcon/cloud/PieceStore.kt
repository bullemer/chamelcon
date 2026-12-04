package de.xbg.chamelcon.cloud

import android.content.ContentValues
import android.content.Context
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/** Where [SegmentRecorder] puts its MP4 pieces. */
interface PieceStore {
    /** Free bytes where the pieces go. */
    val usableSpace: Long

    /** Starts piece [index] (1, 2, …). */
    fun create(index: Int): Piece

    interface Piece {
        val muxer: MediaMuxer
        /** Closes the piece after the muxer; [complete] false = it does not play and is removed. True when it was kept. */
        fun finish(complete: Boolean): Boolean
    }
}

/**
 * Pieces as files in [dir]: written as `<name>.part` and renamed when complete, so a file with
 * its final name always plays (left-overs of a killed app are recognisable).
 */
class FolderStore(private val dir: File, private val name: (Int) -> String) : PieceStore {
    override val usableSpace: Long get() { dir.mkdirs(); return dir.usableSpace }

    override fun create(index: Int): PieceStore.Piece {
        dir.mkdirs()
        val part = File(dir, name(index) + ".part")
        val m = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        return object : PieceStore.Piece {
            override val muxer = m
            override fun finish(complete: Boolean): Boolean {
                if (complete && part.length() > 0 && part.renameTo(File(dir, name(index)))) return true
                part.delete()
                return false
            }
        }
    }
}

/**
 * Recordings on the phone itself, where the gallery and the file manager show them: the videos
 * folder, album "Chamelcon". A file appears there when it is complete (while it is written the
 * gallery hides it). Before Android 10 an app cannot write there without the storage
 * permission: the files then go to the app's own folder, which those versions show in the file
 * manager.
 */
object PhoneRecording {
    private const val PREFS = "settings"
    private const val KEY = "phoneRecord"
    const val ALBUM = "Chamelcon"
    /** A new file starts after this time, so a recording cut short (empty battery) loses little. */
    const val FILE_MS = 30 * 60_000L

    /** The "also record to the phone" switch on the streaming screens. */
    fun wanted(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun setWanted(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** File name of piece [index] of [session] (`20261204_153000_falcon`). */
    fun fileName(session: String, index: Int) = "Chamelcon_$session" + (if (index > 1) "_$index" else "") + ".mp4"

    private fun gallery() = Build.VERSION.SDK_INT >= 29
    private fun ownFolder(ctx: Context) = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir, "Recordings")

    /** Where the user finds the files. */
    fun place(ctx: Context) = if (gallery()) "gallery, album $ALBUM (folder Movies/$ALBUM)"
        else "folder " + ownFolder(ctx).path.substringAfter("/0/", ownFolder(ctx).path)

    fun freeBytes(ctx: Context): Long = (ctx.getExternalFilesDir(null) ?: ctx.filesDir).usableSpace

    /** One line under the switch: where the files go and how much room there is. */
    fun summary(ctx: Context) = "Saved in the ${place(ctx)} · %.0f GB free".format(freeBytes(ctx) / 1e9)

    fun store(ctx: Context, session: String): PieceStore =
        if (gallery()) GalleryStore(ctx.applicationContext, session) else FolderStore(ownFolder(ctx)) { fileName(session, it) }

    /** Android 10 and later: the pieces are entries of the phone's media collection. */
    private class GalleryStore(private val ctx: Context, private val session: String) : PieceStore {
        override val usableSpace get() = freeBytes(ctx)

        /**
         * A recording cut short (app killed, battery empty) leaves a file that does not play and
         * that the gallery never shows, but that takes room. Only one recording runs at a time,
         * so when a new one starts every unfinished file of this app is such a left-over.
         */
        @androidx.annotation.RequiresApi(29)
        private fun removeLeftovers() = runCatching {
            val resolver = ctx.contentResolver
            val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val where = "${MediaStore.Video.Media.IS_PENDING} = 1 AND ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ? AND ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("Chamelcon_%.mp4", "%" + Environment.DIRECTORY_MOVIES + "/" + ALBUM + "/%")
            val ids = ArrayList<Long>()
            val cursor = if (Build.VERSION.SDK_INT >= 30) resolver.query(videos, arrayOf(MediaStore.Video.Media._ID), android.os.Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, where)
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }, null) else @Suppress("DEPRECATION") resolver.query(MediaStore.setIncludePending(videos), arrayOf(MediaStore.Video.Media._ID), where, args, null)
            cursor?.use { while (it.moveToNext()) ids.add(it.getLong(0)) }
            ids.forEach { runCatching { resolver.delete(android.content.ContentUris.withAppendedId(videos, it), null, null) } }
        }

        @androidx.annotation.RequiresApi(29)
        override fun create(index: Int): PieceStore.Piece {
            val resolver = ctx.contentResolver
            if (index == 1) removeLeftovers()
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName(session, index))
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + ALBUM)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri: Uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("the phone's video folder did not take a new file")
            val fd: ParcelFileDescriptor
            val m: MediaMuxer
            try {
                fd = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("the new video file could not be opened")
                m = try { MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) } catch (e: Exception) { fd.close(); throw e }
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            return object : PieceStore.Piece {
                override val muxer = m
                override fun finish(complete: Boolean): Boolean {
                    runCatching { fd.close() }
                    if (complete) {
                        // Only now the gallery shows it.
                        val shown = runCatching {
                            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) > 0
                        }.getOrDefault(false)
                        if (shown) return true
                    }
                    runCatching { resolver.delete(uri, null, null) }
                    return false
                }
            }
        }
    }
}
