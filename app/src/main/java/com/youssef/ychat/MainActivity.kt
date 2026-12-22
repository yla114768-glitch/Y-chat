package com.youssef.ychat

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAction = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readIntent(intent)

        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val need = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (need.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, need.toTypedArray(), 1)
        }

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            allowContentAccess = true
        }

        webView.addJavascriptInterface(Bridge(), "AndroidApp")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { request.grant(request.resources) }
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                startActivityForResult(params.createIntent(), 2)
                return true
            }
        }
        webView.webViewClient = WebViewClient()
        webView.loadUrl("file:///android_asset/index.html")

        val prefs = getSharedPreferences("ychat", Context.MODE_PRIVATE)
        if ((prefs.getString("name", "") ?: "").isNotEmpty()) {
            startNotify()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
    }

    private fun readIntent(intent: Intent?) {
        val action = intent?.getStringExtra("action") ?: return
        pendingAction = if (action == "open_chat") {
            "open_chat:" + (intent.getStringExtra("chatKey") ?: "")
        } else action
    }

    private fun startNotify() {
        val i = Intent(this, NotifyService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    inner class Bridge {
        @JavascriptInterface
        fun startCall() {
            val i = Intent(this@MainActivity, CallService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        }

        @JavascriptInterface
        fun stopCall() {
            stopService(Intent(this@MainActivity, CallService::class.java))
        }

        @JavascriptInterface
        fun saveLogin(name: String, pin: String) {
            getSharedPreferences("ychat", Context.MODE_PRIVATE).edit()
                .putString("name", name).putString("pin", pin).apply()
            runOnUiThread { startNotify() }
        }

        @JavascriptInterface
        fun getLogin(): String {
            val p = getSharedPreferences("ychat", Context.MODE_PRIVATE)
            val n = p.getString("name", "") ?: ""
            val pin = p.getString("pin", "") ?: ""
            return if (n.isEmpty()) "" else n + "\n" + pin
        }

        @JavascriptInterface
        fun clearLogin() {
            getSharedPreferences("ychat", Context.MODE_PRIVATE).edit().clear().apply()
            stopService(Intent(this@MainActivity, NotifyService::class.java))
        }

        @JavascriptInterface
        fun getPendingAction(): String {
            val a = pendingAction
            pendingAction = ""
            return a
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2) {
            val result = if (resultCode == Activity.RESULT_OK && data != null) {
                WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            } else null
            fileCallback?.onReceiveValue(result)
            fileCallback = null
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
