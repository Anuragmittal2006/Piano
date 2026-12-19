package com.anurag.pianotiles

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import java.io.File
import java.io.FileInputStream

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var pending = ""
    private var rewarded: RewardedAd? = null
    private var loadingAd = false

    // Google ka test rewarded ad unit. Asli ads ke liye baad mein apni AdMob ID yahan daalni hai.
    private val adUnitId = "ca-app-pub-3940256099942544/5224354917"

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) receiveAudio(uri)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(0xFF0F1020.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.host != "app.local") return null
                return try {
                    val path = url.path ?: "/index.html"
                    if (path == "/audio") {
                        val f = File(cacheDir, "song.bin")
                        WebResourceResponse("audio/mpeg", null, 200, "OK", mapOf("Cache-Control" to "no-store"), FileInputStream(f))
                    } else {
                        val name = path.trimStart('/').ifEmpty { "index.html" }
                        val mime = when {
                            name.endsWith(".html") -> "text/html"
                            name.endsWith(".js") -> "text/javascript"
                            name.endsWith(".css") -> "text/css"
                            else -> "application/octet-stream"
                        }
                        WebResourceResponse(mime, "utf-8", assets.open(name))
                    }
                } catch (e: Exception) {
                    null
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("onBack()") { r -> if (r != "true") finish() }
            }
        })

        MobileAds.initialize(this) {}
        loadAd()

        handleIntent(intent)
        web.loadUrl("https://app.local/index.html")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onPause() {
        super.onPause()
        web.evaluateJavascript("onHide()", null)
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val uri: Uri? = when (i.action) {
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> i.data
            else -> null
        }
        if (uri != null) receiveAudio(uri)
    }

    private fun receiveAudio(uri: Uri) {
        Thread {
            try {
                var name = "Mera gaana"
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
                }
                contentResolver.openInputStream(uri)?.use { input ->
                    File(cacheDir, "song.bin").outputStream().use { out -> input.copyTo(out) }
                }
                val clean = name.replace("\\", "").replace("'", "").replace("\"", "")
                runOnUiThread {
                    pending = clean
                    web.evaluateJavascript("if(window.onNativeAudio)onNativeAudio('$clean')", null)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    web.evaluateJavascript("if(window.onNativeError)onNativeError()", null)
                }
            }
        }.start()
    }

    private fun openYoutube(q: String) {
        val u = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode("$q piano cover"))
        try {
            startActivity(Intent(Intent.ACTION_VIEW, u))
        } catch (e: ActivityNotFoundException) {
        }
    }

    private fun loadAd() {
        if (loadingAd || rewarded != null) return
        loadingAd = true
        RewardedAd.load(this, adUnitId, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                rewarded = ad
                loadingAd = false
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
                rewarded = null
                loadingAd = false
            }
        })
    }

    private fun showAd() {
        val ad = rewarded
        if (ad == null) {
            // Ad ready nahi hai (internet nahi ya fill nahi) to gaana chalne do
            loadAd()
            web.evaluateJavascript("onAdResult(true)", null)
            return
        }
        var earned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                rewarded = null
                loadAd()
                web.evaluateJavascript("onAdResult($earned)", null)
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                rewarded = null
                loadAd()
                web.evaluateJavascript("onAdResult(true)", null)
            }
        }
        ad.show(this) { earned = true }
    }

    inner class Bridge {
        @JavascriptInterface
        fun pickAudio() {
            runOnUiThread { picker.launch(arrayOf("audio/*")) }
        }

        @JavascriptInterface
        fun searchCovers(q: String) {
            runOnUiThread { openYoutube(q) }
        }

        @JavascriptInterface
        fun showAd() {
            runOnUiThread { this@MainActivity.showAd() }
        }

        @JavascriptInterface
        fun consumePending(): String {
            val p = pending
            pending = ""
            return p
        }
    }
}
