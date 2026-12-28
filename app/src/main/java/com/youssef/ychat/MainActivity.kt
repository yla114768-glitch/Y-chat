package com.youssef.ychat

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.DisplayMetrics
import android.webkit.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAction = ""

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var lastFrameTime = 0L

    private val endCallReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            stopScreenCapture()
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "try{if(typeof endCall==='function')endCall();" +
                    "else if(typeof hangUp==='function')hangUp();" +
                    "else if(typeof closeCall==='function')closeCall();}catch(e){}" +
                    "try{inCall=false;}catch(e){}" +
                    "document.querySelectorAll('video,audio').forEach(function(v){" +
                    "try{if(v.srcObject){v.srcObject.getTracks().forEach(function(t){t.stop();});v.srcObject=null;}}catch(e){}});" +
                    "var cs=document.getElementById('callScreen');" +
                    "if(cs){cs.classList.remove('on');cs.classList.remove('mini');}",
                    null
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readIntent(intent)

        val filter = IntentFilter("com.youssef.ychat.END_CALL")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(endCallReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(endCallReceiver, filter)
        }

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
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return handleUrl(request.url.toString())
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                return handleUrl(url)
            }
        }
        webView.loadUrl("file:///android_asset/index.html")

        val prefs = getSharedPreferences("ychat", Context.MODE_PRIVATE)
        if ((prefs.getString("name", "") ?: "").isNotEmpty()) {
            startNotify()
        }
    }

    private fun handleUrl(url: String): Boolean {
        if (url.startsWith("file://")) return false
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        } catch (e: Exception) {
            if (url.startsWith("whatsapp://")) {
                try {
                    val text = Uri.parse(url).getQueryParameter("text") ?: ""
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://wa.me/?text=" + Uri.encode(text))
                        )
                    )
                } catch (e2: Exception) {}
            }
            true
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(endCallReceiver) } catch (e: Exception) {}
        super.onDestroy()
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

        if (action == "open_call" && ::webView.isInitialized) {
            pendingAction = ""
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(typeof inCall!=='undefined'&&inCall){" +
                    "document.getElementById('callScreen').classList.remove('mini');" +
                    "document.getElementById('callScreen').classList.add('on');}",
                    null
                )
            }
        }
    }

    private fun startNotify() {
        val i = Intent(this, NotifyService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun startCallService() {
        val i = Intent(this, CallService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopScreenCapture()
            }
        }, Handler(mainLooper))

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = (metrics.widthPixels / 2) and -2
        val height = (metrics.heightPixels / 2) and -2
        val density = metrics.densityDpi

        captureThread = HandlerThread("screenCapture").apply { start() }
        val handler = Handler(captureThread!!.looper)

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameTime < 200) return@setOnImageAvailableListener
                lastFrameTime = now

                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width

                var bitmap = Bitmap.createBitmap(
                    width + rowPadding / pixelStride,
                    height,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)
                if (rowPadding != 0) {
                    val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
                    bitmap.recycle()
                    bitmap = cropped
                }

                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 45, out)
                bitmap.recycle()
                val base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.onScreenFrame && onScreenFrame('data:image/jpeg;base64,$base64')",
                        null
                    )
                }
            } catch (e: Exception) {
            } finally {
                image.close()
            }
        }, handler)

        virtualDisplay = projection?.createVirtualDisplay(
            "YchatScreen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
    }

    private fun stopScreenCapture() {
        try { virtualDisplay?.release() } catch (e: Exception) {}
        try { imageReader?.close() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        virtualDisplay = null
        imageReader = null
        projection = null
        captureThread?.quitSafely()
        captureThread = null
    }

    inner class Bridge {
        @JavascriptInterface
        fun startCall() {
            startCallService()
        }

        @JavascriptInterface
        fun stopCall() {
            runOnUiThread { stopScreenCapture() }
            stopService(Intent(this@MainActivity, CallService::class.java))
        }

        @JavascriptInterface
        fun startNativeCaller(myKey: String, myName: String, peerKey: String) {
            startCallService()
            NativeCall.startCaller(this@MainActivity, myKey, myName, peerKey)
        }

        @JavascriptInterface
        fun startNativeCallee(myKey: String) {
            startCallService()
            NativeCall.startCallee(this@MainActivity, myKey)
        }

        @JavascriptInterface
        fun toggleNativeMute() {
            NativeCall.toggleMute()
        }

        @JavascriptInterface
        fun endNativeCall() {
            NativeCall.end()
        }

        @JavascriptInterface
        fun isNativeCallActive(): Boolean {
            return NativeCall.active
        }

        @JavascriptInterface
        fun startScreenShare() {
            runOnUiThread {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(manager.createScreenCaptureIntent(), 3)
            }
        }

        @JavascriptInterface
        fun stopScreenShare() {
            runOnUiThread { stopScreenCapture() }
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
        } else if (requestCode == 3 && resultCode == Activity.RESULT_OK && data != null) {
            startScreenCapture(resultCode, data)
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
