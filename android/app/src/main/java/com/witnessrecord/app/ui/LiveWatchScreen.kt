package com.witnessrecord.app.ui

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.witnessrecord.app.R
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import org.json.JSONObject

private val WatchBackground = Color(0xFF09090B)

/**
 * A Witness Realtime watch link, shown full screen. Mirrors the iOS
 * `LiveWatchView`: the link loads in a web view, so the same viewer as the
 * browser does the decryption, signature and chain checks.
 *
 * The link's #fragment is the decryption key: it goes straight into the web
 * view and is never logged or stored. Nothing from the page is kept: no
 * cache, storage or cookies. The user agent carries " WitnessApp/1", which
 * hides the page's "open in the app" bar.
 */
@Composable
fun LiveWatchScreen(link: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var downloaded by remember { mutableStateOf<File?>(null) }
    val main = remember { Handler(Looper.getMainLooper()) }

    val bridge = remember {
        WatchDownloadBridge(
            context.applicationContext,
            onDone = { file -> main.post { downloaded = file } },
            onFail = { main.post { Toast.makeText(context, R.string.watch_download_failed, Toast.LENGTH_SHORT).show() } },
        )
    }
    val web = remember { buildWatchWebView(context, link, bridge) }

    BackHandler(onBack = onClose)
    DisposableEffect(Unit) {
        onDispose {
            // Stops playback and the live connection as soon as the viewer closes.
            web.stopLoading()
            web.loadUrl("about:blank")
            web.destroy()
            bridge.cleanUp()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(WatchBackground)
            .systemBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
            Text(
                stringResource(R.string.rt_about_title),
                color = Color.White,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            IconButton(onClick = { web.reload() }) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.watch_reload),
                    tint = Color.White,
                )
            }
        }
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
    }

    downloaded?.let { file ->
        AlertDialog(
            onDismissRequest = { downloaded = null },
            title = { Text(stringResource(R.string.watch_saved_title)) },
            text = { Text(stringResource(R.string.watch_saved_msg)) },
            confirmButton = {
                TextButton(onClick = {
                    val ok = saveToMovies(context, file)
                    Toast.makeText(
                        context,
                        if (ok) R.string.watch_saved else R.string.watch_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    downloaded = null
                }) { Text(stringResource(R.string.watch_save_movies)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { share(context, file); downloaded = null }) {
                        Text(stringResource(R.string.watch_share))
                    }
                    TextButton(onClick = { downloaded = null }) { Text(stringResource(R.string.action_cancel)) }
                }
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
private fun buildWatchWebView(context: Context, link: String, bridge: WatchDownloadBridge): WebView {
    val origin = runCatching {
        val u = URI(link)
        "${u.scheme}://${u.authority}"
    }.getOrDefault("")
    val host = runCatching { URI(link).host }.getOrNull()

    return WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(0xFF09090B.toInt())
        keepScreenOn = true
        settings.apply {
            javaScriptEnabled = true            // the viewer is a script
            domStorageEnabled = false           // it keeps nothing
            cacheMode = WebSettings.LOAD_NO_CACHE
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString + " WitnessApp/1"
        }
        // Nothing from a watch link is kept. The app has no other web view.
        CookieManager.getInstance().setAcceptCookie(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                view.evaluateJavascript(BLOB_HOOK, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(BLOB_HOOK, null)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "https" || url.scheme == "http") {
                    if (url.host == host) return false
                    // The website link in the footer, the Play Store: outside the app.
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                return true
            }
        }

        // The page's "Save a copy" makes a blob: download. DownloadListener
        // can't read blob: URLs, so the page's own Blob (see BLOB_HOOK) is read
        // in the page and handed over in chunks through the bridge.
        setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (origin.isNotEmpty() && url.startsWith("blob:$origin")) {
                var name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                if (!name.endsWith(".mp4", ignoreCase = true)) name = "witness-realtime.mp4"
                evaluateJavascript(blobScript(url, name), null)
            }
        }
        addJavascriptInterface(bridge, WatchDownloadBridge.NAME)
        loadUrl(link)
    }
}

/**
 * The page's CSP blocks fetching a blob: URL (connect-src 'self'), so the page
 * is asked for the Blob object itself. This hook, installed as the page loads,
 * remembers each Blob next to its URL the way the browser's own registry does
 * (a revoked URL is forgotten a minute later, so a revoke right after the
 * click can't race the download).
 */
private const val BLOB_HOOK = """
(function(){
  if(window.__witnessHook){return;} window.__witnessHook=1;
  var m={}, c=URL.createObjectURL.bind(URL), r=URL.revokeObjectURL.bind(URL);
  URL.createObjectURL=function(o){var u=c(o); if(o instanceof Blob){m[u]=o;} return u;};
  URL.revokeObjectURL=function(u){setTimeout(function(){delete m[u];},60000); return r(u);};
  window.__witnessBlobs=m;
})();
"""

/** Reads the remembered Blob and passes it to the bridge in 512 KB base64 pieces. */
private fun blobScript(url: String, name: String): String = """
(function(url,name){
  var B=window.${WatchDownloadBridge.NAME};
  var b=window.__witnessBlobs&&window.__witnessBlobs[url];
  if(!b){B.fail();return;}
  var size=b.size, step=524288, off=0;
  if(!B.begin(name)){return;}
  (function next(){
    if(off>=size){B.end();return;}
    var r=new FileReader();
    r.onerror=function(){B.fail();};
    r.onload=function(){var s=r.result; if(!B.chunk(s.substring(s.indexOf(',')+1))){return;} off+=step; next();};
    r.readAsDataURL(b.slice(off,Math.min(off+step,size)));
  })();
})(${JSONObject.quote(url)},${JSONObject.quote(name)});
"""

/**
 * Receives one downloaded recording from the watch page and writes it to the
 * app's cache folder until the user chooses where to keep it.
 */
private class WatchDownloadBridge(
    private val context: Context,
    private val onDone: (File) -> Unit,
    private val onFail: () -> Unit,
) {
    companion object {
        const val NAME = "WitnessWatch"
        private const val MAX_BYTES = 4L * 1024 * 1024 * 1024
    }

    private val dir get() = File(context.cacheDir, "realtime-downloads")
    private var out: FileOutputStream? = null
    private var file: File? = null
    private var written = 0L

    @JavascriptInterface
    @Synchronized
    fun begin(name: String): Boolean = runCatching {
        abort()
        dir.mkdirs()
        val f = File(dir, name.take(80).replace(Regex("[^A-Za-z0-9._-]"), "_"))
        out = FileOutputStream(f)
        file = f
        written = 0
        true
    }.getOrElse { abort(); onFail(); false }

    @JavascriptInterface
    @Synchronized
    fun chunk(base64: String): Boolean = runCatching {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        written += bytes.size
        if (written > MAX_BYTES) error("too large")
        out!!.write(bytes)
        true
    }.getOrElse { abort(); onFail(); false }

    @JavascriptInterface
    @Synchronized
    fun end() {
        val f = file
        runCatching { out?.close() }
        out = null
        file = null
        if (f != null && f.length() > 0) onDone(f) else onFail()
    }

    @JavascriptInterface
    @Synchronized
    fun fail() {
        abort()
        onFail()
    }

    @Synchronized
    fun cleanUp() {
        abort()
        dir.deleteRecursively()
    }

    private fun abort() {
        runCatching { out?.close() }
        out = null
        file?.delete()
        file = null
    }
}

private fun saveToMovies(context: Context, file: File): Boolean = runCatching {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Witness")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
    resolver.openOutputStream(uri)?.use { sink -> file.inputStream().use { it.copyTo(sink) } }
        ?: return@runCatching false
    values.clear()
    values.put(MediaStore.Video.Media.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    true
}.getOrDefault(false)

private fun share(context: Context, file: File) {
    runCatching {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
