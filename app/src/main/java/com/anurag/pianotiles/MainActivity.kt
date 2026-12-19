package com.anurag.pianotiles

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import java.io.File
import java.io.FileInputStream

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private lateinit var consentInfo: ConsentInformation

    private var incomingName = ""
    private var incomingReady = false
    private var rewarded: RewardedAd? = null
    private var loadingAd = false
    private var adsInit = false

    // Google's test rewarded ad unit. Replace with your own AdMob unit ID before going live.
    private val adUnitId = "ca-app-pub-3940256099942544/5224354917"

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) receiveAudio(uri)
    }

    private fun songsDir(): File = File(filesDir, "songs").apply { mkdirs() }
    private fun safe(id: String): String = id.filter { it.isLetterOrDigit() }
    private fun audioFile(id: String) = File(songsDir(), "a_" + safe(id) + ".bin")
    private fun anaFile(id: String) = File(songsDir(), "n_" + safe(id) + ".json")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestHighRefresh()

        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(0xFFF6F4FF.toInt())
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
                    if (path.startsWith("/audio/")) {
                        val key = path.removePrefix("/audio/")
                        val f = if (key == "incoming") File(cacheDir, "incoming.bin") else audioFile(key)
                        if (!f.exists()) {
                            WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
                        } else {
                            WebResourceResponse("audio/mpeg", null, 200, "OK", mapOf("Cache-Control" to "no-store"), FileInputStream(f))
                        }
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

        setupConsentAndAds()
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

    @Suppress("DEPRECATION")
    private fun requestHighRefresh() {
        try {
            val d = windowManager.defaultDisplay
            val cur = d.mode
            val best = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            val lp = window.attributes
            lp.preferredDisplayModeId = best.modeId
            window.attributes = lp
        } catch (e: Exception) {
        }
    }

    private fun setupConsentAndAds() {
        consentInfo = UserMessagingPlatform.getConsentInformation(this)
        val params = ConsentRequestParameters.Builder().build()
        consentInfo.requestConsentInfoUpdate(this, params, {
            UserMessagingPlatform.loadAndShowConsentFormIfRequired(this) { _ -> initAds() }
        }, { _ -> initAds() })
        initAds()
    }

    private fun initAds() {
        if (adsInit || !consentInfo.canRequestAds()) return
        adsInit = true
        MobileAds.initialize(this) {}
        loadAd()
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
                var name = "My song"
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
                }
                contentResolver.openInputStream(uri)?.use { input ->
                    File(cacheDir, "incoming.bin").outputStream().use { out -> input.copyTo(out) }
                }
                runOnUiThread {
                    incomingName = name
                    incomingReady = true
                    web.evaluateJavascript("if(window.onNativeAudio)onNativeAudio()", null)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    web.evaluateJavascript("if(window.onNativeError)onNativeError()", null)
                }
            }
        }.start()
    }

    private fun loadAd() {
        if (loadingAd || rewarded != null || !adsInit) return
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
            // No ad ready (offline or no fill): let the person play anyway.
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
        fun hasIncoming(): Boolean = incomingReady

        @JavascriptInterface
        fun incomingName(): String {
            incomingReady = false
            return incomingName
        }

        @JavascriptInterface
        fun commitSong(id: String): Boolean {
            return try {
                val src = File(cacheDir, "incoming.bin")
                src.copyTo(audioFile(id), overwrite = true)
                src.delete()
                true
            } catch (e: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun saveAnalysis(id: String, json: String) {
            try {
                anaFile(id).writeText(json)
            } catch (e: Exception) {
            }
        }

        @JavascriptInterface
        fun readAnalysis(id: String): String {
            return try {
                val f = anaFile(id)
                if (f.exists()) f.readText() else ""
            } catch (e: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun deleteSong(id: String) {
            try {
                audioFile(id).delete()
                anaFile(id).delete()
            } catch (e: Exception) {
            }
        }

        @JavascriptInterface
        fun clearAll() {
            try {
                songsDir().listFiles()?.forEach { it.delete() }
            } catch (e: Exception) {
            }
        }

        @JavascriptInterface
        fun showAd() {
            runOnUiThread { this@MainActivity.showAd() }
        }

        @JavascriptInterface
        fun vibrate(ms: Int) {
            try {
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(ms.toLong().coerceIn(1L, 100L), 90))
            } catch (e: Exception) {
            }
        }

        @JavascriptInterface
        fun setBars(color: String, dark: Boolean) {
            runOnUiThread {
                try {
                    val c = Color.parseColor(color)
                    window.statusBarColor = c
                    window.navigationBarColor = c
                    val ctl = WindowInsetsControllerCompat(window, window.decorView)
                    ctl.isAppearanceLightStatusBars = !dark
                    ctl.isAppearanceLightNavigationBars = !dark
                    web.setBackgroundColor(c)
                } catch (e: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun openPrivacyOptions() {
            runOnUiThread {
                if (consentInfo.privacyOptionsRequirementStatus ==
                    ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
                ) {
                    UserMessagingPlatform.showPrivacyOptionsForm(this@MainActivity) { }
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "No ad privacy choices are required in your region.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: ActivityNotFoundException) {
                }
            }
        }
    }
}
