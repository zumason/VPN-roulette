package com.example.vpnroulette

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingServerLabel: String = "Server"
    private var pendingServerUri: String = ""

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
        notifyJsStatus("VPN-туннель активен: $label", isError = false)
    }

    private fun stopVpnTunnel() {
        val serviceIntent = Intent(this, RouletteVpnService::class.java).apply {
            action = RouletteVpnService.ACTION_STOP
        }
        startService(serviceIntent)
    }

    private fun notifyJsStatus(message: String, isError: Boolean) {
        val escaped = message.replace("'", "\\'")
        runOnUiThread {
            webView.evaluateJavascript("window.onNativeStatus && window.onNativeStatus('$escaped', $isError);", null)
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun onServerSelected(label: String, uri: String) {
            runOnUiThread {
                requestOrStartVpn(label, uri)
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
                    val connection = URL(trimmed).openConnection().apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                        setRequestProperty("User-Agent", "Happ/2.0 Android")
                    }
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    val jsonSafe = org.json.JSONObject().put("raw", body).toString()
                    runOnUiThread {
                        webView.evaluateJavascript("window.onNativeSubscriptionLoaded && window.onNativeSubscriptionLoaded($jsonSafe);", null)
                    }
                } catch (e: Exception) {
                    notifyJsStatus("Ошибка загрузки подписки: ${e.message ?: "сеть"}", isError = true)
                }
            }.start()
        }
    }
}
