package com.example.vpnroulette

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingServerLabel: String = "Server"
    private var pendingServerUri: String = ""

    private val happPackageCandidates = listOf(
        "com.happproxy",
        "com.happ.vpn",
        "io.github.hiddify.com",
        "com.v2rayang"
    )

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                startVpnTunnel(pendingServerLabel, pendingServerUri)
            } else {
                notifyJsStatus("Разрешение на VPN не выдано", isError = true)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(), "AndroidApp")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)
    }

    private fun openHappOrFallback(label: String, uri: String, subUrl: String) {
        val cleanSub = subUrl.trim()
        val cleanUri = uri.trim()
        val targetForHapp = when {
            cleanSub.startsWith("http://") || cleanSub.startsWith("https://") -> cleanSub
            cleanUri.isNotBlank() -> cleanUri
            else -> cleanSub
        }

        val encodedTarget = try {
            URLEncoder.encode(targetForHapp, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            targetForHapp
        }

        val installedHappPkg = happPackageCandidates.firstOrNull { pkg ->
            packageManager.getLaunchIntentForPackage(pkg) != null
        }

        if (targetForHapp.isNotBlank()) {
            val deepLinkSchemes = listOf(
                "happ://add/$encodedTarget",
                "happ://import/$encodedTarget"
            )
            for (scheme in deepLinkSchemes) {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(scheme)).apply {
                        if (installedHappPkg != null) setPackage(installedHappPkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                    notifyJsStatus("Передано в Happ: $label", isError = false)
                    return
                } catch (_: Exception) {
                }
            }
        }

        if (installedHappPkg != null) {
            try {
                val launchIntent = packageManager.getLaunchIntentForPackage(installedHappPkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launchIntent != null) {
                    startActivity(launchIntent)
                    notifyJsStatus("Запущен Happ ($label)", isError = false)
                    return
                }
            } catch (_: Exception) {
            }
        }

        requestOrStartVpn(label, cleanUri)
    }

    private fun requestOrStartVpn(label: String, uri: String) {
        pendingServerLabel = label
        pendingServerUri = uri
        val intent = VpnService.prepare(this)
        if (intent != null) {
            vpnPermissionLauncher.launch(intent)
        } else {
            startVpnTunnel(label, uri)
        }
    }

    private fun startVpnTunnel(label: String, uri: String) {
        val serviceIntent = Intent(this, RouletteVpnService::class.java).apply {
            action = RouletteVpnService.ACTION_START
            putExtra(RouletteVpnService.EXTRA_SERVER_LABEL, label)
            putExtra(RouletteVpnService.EXTRA_SERVER_URI, uri)
        }
        startService(serviceIntent)
        notifyJsStatus("Happ не найден, поднят локальный VPN-туннель: $label", isError = false)
    }

    private fun stopVpnTunnel() {
        val serviceIntent = Intent(this, RouletteVpnService::class.java).apply {
            action = RouletteVpnService.ACTION_STOP
        }
        startService(serviceIntent)
    }

    private fun notifyJsStatus(message: String, isError: Boolean) {
        val escaped = message
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " ")
            .replace("\r", " ")
        runOnUiThread {
            webView.evaluateJavascript("window.onNativeStatus && window.onNativeStatus('$escaped', $isError);", null)
        }
    }

    private fun readStreamUtf8(stream: InputStream?): String {
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
    }

    private fun fetchUrlFollowingRedirects(initialUrl: String): Pair<Int, String> {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects < 5) {
            val url = URL(currentUrl)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10000
                readTimeout = 10000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Happ/2.0 Android")
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: break
                    currentUrl = URL(url, location).toString()
                    redirects++
                    continue
                }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                return code to readStreamUtf8(stream)
            } finally {
                conn.disconnect()
            }
        }
        return -1 to ""
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun onServerSelected(label: String, uri: String) {
            runOnUiThread {
                openHappOrFallback(label, uri, "")
            }
        }

        @JavascriptInterface
        fun onServerSelectedWithSub(label: String, uri: String, subUrl: String) {
            runOnUiThread {
                openHappOrFallback(label, uri, subUrl)
            }
        }

        @JavascriptInterface
        fun onSpinFailedOrCrashed(reason: String) {
            runOnUiThread {
                stopVpnTunnel()
                notifyJsStatus("Сброс туннеля: $reason", isError = true)
            }
        }

        @JavascriptInterface
        fun fetchSubscription(subUrl: String) {
            Thread {
                try {
                    val trimmed = subUrl.trim()
                    if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
                        notifyJsStatus("Нужна ссылка вида https://...", isError = true)
                        return@Thread
                    }
                    val (code, body) = fetchUrlFollowingRedirects(trimmed)
                    val cleanPreview = body
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .take(90)
                    val jsonSafe = org.json.JSONObject()
                        .put("code", code)
                        .put("raw", body)
                        .put("preview", cleanPreview)
                        .toString()
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "window.onNativeSubscriptionLoaded && window.onNativeSubscriptionLoaded($jsonSafe);",
                            null
                        )
                    }
                } catch (e: Exception) {
                    notifyJsStatus("Ошибка загрузки подписки: ${e.message ?: "сеть"}", isError = true)
                }
            }.start()
        }
    }
}
