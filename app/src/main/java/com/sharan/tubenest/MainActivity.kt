package com.sharan.tubenest

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private var pageReady = false
    private var pendingShare: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.setBackgroundColor(0xFF140B22.toInt())
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.host == "appassets.androidplatform.net") return false
                // The YouTube preview player lives in an iframe; let it load inside the app.
                if (!request.isForMainFrame) return false
                startActivity(Intent(Intent.ACTION_VIEW, u)); return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                pendingShare?.let { sendShare(it) }; pendingShare = null
            }
        }
        web.addJavascriptInterface(Bridge(), "TN")
        Engine.listener = { ev -> push(ev) }
        web.loadUrl("https://appassets.androidplatform.net/assets/web/index.html")
        handleShare(intent)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (Build.VERSION.SDK_INT <= 28 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    override fun onResume() { super.onResume(); visible = this }
    override fun onPause() { if (visible === this) visible = null; super.onPause() }

    companion object { @Volatile var visible: MainActivity? = null }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onDestroy() {
        if (Engine.listener != null) Engine.listener = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.tnBack ? tnBack() : false") { r ->
            if (r != "true") @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val text = (i.getStringExtra(Intent.EXTRA_TEXT) ?: "") + " " + (i.getStringExtra(Intent.EXTRA_SUBJECT) ?: "")
        if (text.isBlank()) return
        if (pageReady) sendShare(text) else pendingShare = text
    }

    private fun sendShare(text: String) = push(JSONObject().put("type", "share").put("text", text))

    private fun push(ev: JSONObject) {
        runOnUiThread {
            if (!isFinishing) web.evaluateJavascript("window.tnEvent && tnEvent(${ev})", null)
        }
    }

    /** What the screen (index.html) can ask the phone to do. */
    inner class Bridge {
        @JavascriptInterface fun engine(): String = Engine.engineState().toString()
        @JavascriptInterface fun updateEngine() = Engine.updateEngine()
        @JavascriptInterface fun probe(reqId: String, url: String, playlist: Boolean) = Engine.probe(reqId, url, playlist)
        @JavascriptInterface fun search(reqId: String, url: String, start: Int, end: Int) = Engine.search(reqId, url, start, end)
        @JavascriptInterface fun notes(reqId: String, url: String) = Engine.notes(reqId, url)
        @JavascriptInterface fun copy(text: String) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("TubeNest", text))
        }
        @JavascriptInterface fun enqueue(spec: String): String = Engine.enqueue(JSONObject(spec)).id
        @JavascriptInterface fun cancel(id: String) = Engine.cancel(id)
        @JavascriptInterface fun clearFinished() = Engine.clearFinished()
        @JavascriptInterface fun jobs(): String =
            JSONArray(synchronized(Engine.jobs) { Engine.jobs.map { it.toJson() } }).toString()
        @JavascriptInterface fun library(): String = History.all().toString()
        @JavascriptInterface fun forget(id: String) = History.remove(id)

        @JavascriptInterface fun deleteItem(id: String): Boolean {
            val arr = History.all()
            var ok = true
            for (i in 0 until arr.length()) {
                val it = arr.getJSONObject(i)
                if (it.optString("id") != id) continue
                val files = it.optJSONArray("files") ?: JSONArray()
                for (k in 0 until files.length()) {
                    val uri = files.getJSONObject(k).optString("uri")
                    if (!Saver.delete(this@MainActivity, uri) && Saver.exists(this@MainActivity, uri)) ok = false
                }
            }
            History.remove(id)
            return ok
        }

        @JavascriptInterface fun exists(uri: String): Boolean = Saver.exists(this@MainActivity, uri)

        @JavascriptInterface fun open(uri: String, mime: String) {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: Exception) { toast("No app found to play this file") }
            }
        }

        @JavascriptInterface fun share(uri: String, mime: String) {
            runOnUiThread {
                val s = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(s, "Share"))
            }
        }

        @JavascriptInterface fun openUrl(url: String) {
            runOnUiThread { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { } }
        }

        @JavascriptInterface fun clipboard(): String {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return ""
            val sb = StringBuilder()
            for (i in 0 until clip.itemCount) sb.append(clip.getItemAt(i).coerceToText(this@MainActivity)).append('\n')
            return sb.toString()
        }

        /** Which cloud apps are on the phone, and which one gets every download automatically. */
        @JavascriptInterface fun clouds(): String {
            val o = JSONObject().put("auto", Cloud.auto)
            val a = JSONArray()
            for (id in Cloud.targets.keys) a.put(JSONObject().put("id", id).put("name", Cloud.label(id))
                .put("installed", Cloud.installed(this@MainActivity, id)))
            return o.put("list", a).toString()
        }
        @JavascriptInterface fun setCloudAuto(id: String) { Cloud.auto = id }
        @JavascriptInterface fun toCloud(id: String, urisJson: String, mime: String): Boolean {
            val arr = JSONArray(urisJson)
            val uris = (0 until arr.length()).map { Uri.parse(arr.getString(it)) }
            val i = Cloud.intent(this@MainActivity, id, uris, mime.ifEmpty { "*/*" }) ?: run {
                toast(Cloud.label(id) + " app isn't installed. Get it from Play Store."); return false }
            runOnUiThread { try { startActivity(i) } catch (e: Exception) { toast("Couldn't open " + Cloud.label(id)) } }
            return true
        }

        @JavascriptInterface fun toast(msg: String) = this@MainActivity.toast(msg)
        @JavascriptInterface fun version(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }

    private fun toast(msg: String) = runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
}
