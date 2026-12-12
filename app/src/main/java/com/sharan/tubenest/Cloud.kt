package com.sharan.tubenest

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Sends finished files to Google Drive or OneDrive through their own phone apps
 * (no extra sign-in: it uses the account already signed in to those apps).
 * The phone copy always stays in Movies/TubeNest or Music/TubeNest.
 */
object Cloud {
    val targets = linkedMapOf(
        "gdrive" to Pair("com.google.android.apps.docs", "Google Drive"),
        "onedrive" to Pair("com.microsoft.skydrive", "OneDrive"),
    )

    private val prefs get() = Engine.app.getSharedPreferences("tubenest", Context.MODE_PRIVATE)
    var auto: String
        get() = prefs.getString("cloud", "gdrive") ?: "gdrive"
        set(v) { prefs.edit().putString("cloud", v).apply() }

    fun label(id: String) = targets[id]?.second ?: id

    fun installed(ctx: Context, id: String): Boolean {
        val pkg = targets[id]?.first ?: return false
        return try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }
    }

    /** Intent that opens the Drive/OneDrive "upload" screen with these files, or null if that app isn't installed. */
    fun intent(ctx: Context, id: String, uris: List<Uri>, mime: String): Intent? {
        if (uris.isEmpty() || !installed(ctx, id)) return null
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        i.type = mime
        i.setPackage(targets[id]!!.first)
        val clip = ClipData.newRawUri("", uris[0])
        for (k in 1 until uris.size) clip.addItem(ClipData.Item(uris[k]))
        i.clipData = clip
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return i
    }

    fun forJob(ctx: Context, id: String, job: Job): Intent? {
        val uris = job.files.map { Uri.parse(it.optString("uri")) }
        val mimes = job.files.map { it.optString("mime") }.distinct()
        val mime = mimes.singleOrNull() ?: if (job.kind == "audio") "audio/*" else "video/*"
        return intent(ctx, id, uris, mime)
    }
}
