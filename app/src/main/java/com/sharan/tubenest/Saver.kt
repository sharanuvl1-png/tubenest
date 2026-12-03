package com.sharan.tubenest

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/** Moves a finished file into the phone's Movies/TubeNest or Music/TubeNest, so the gallery and music apps see it. */
object Saver {
    fun mime(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
            ?: if (f.extension.lowercase() in listOf("mp3", "m4a", "opus", "ogg", "aac")) "audio/*" else "video/*"

    fun publish(ctx: Context, f: File, audio: Boolean, sub: String?): JSONObject {
        val type = mime(f)
        val isAudio = audio || type.startsWith("audio")
        val top = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        val rel = "$top/TubeNest" + (sub?.let { "/" + safe(it) } ?: "")
        val uri: Uri
        if (Build.VERSION.SDK_INT >= 29) {
            val coll = if (isAudio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                       else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, type)
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val cr = ctx.contentResolver
            uri = cr.insert(coll, v) ?: throw IllegalStateException("Could not save ${f.name}")
            cr.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 16) } }
            v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0)
            cr.update(uri, v, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dest = File(Environment.getExternalStoragePublicDirectory(top), rel.substringAfter('/'))
            dest.mkdirs()
            val target = File(dest, f.name)
            f.copyTo(target, overwrite = true)
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(target.absolutePath), arrayOf(type), null)
            uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", target)
        }
        return JSONObject().put("name", f.name).put("uri", uri.toString()).put("size", f.length())
            .put("mime", type).put("path", "$rel/${f.name}")
    }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)

    fun delete(ctx: Context, uri: String): Boolean = try {
        val u = Uri.parse(uri)
        if (u.authority == ctx.packageName + ".files") {
            // legacy path: resolve the real file behind our FileProvider link
            ctx.contentResolver.delete(u, null, null) > 0
        } else ctx.contentResolver.delete(u, null, null) > 0
    } catch (e: Exception) { false }

    fun exists(ctx: Context, uri: String): Boolean = try {
        ctx.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
    } catch (e: Exception) { false }
}
