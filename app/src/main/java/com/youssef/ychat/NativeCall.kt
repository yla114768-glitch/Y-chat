package com.youssef.ychat

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object NativeCall {

    private const val BASE = "https://kish-y-default-rtdb.firebaseio.com/youssefchat/y2"

    var active = false
        private set

    private var appCtx: Context? = null
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    private var role = ""
    private var callPath = ""
    private var myKey = ""
    private var callId = ""
    private var answered = false
    private var remoteSet = false
    private var startedAt = 0L
    private val iceSeen = HashSet<String>()
    private val pendingIce = ArrayList<IceCandidate>()

    private val io = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    private val poller = object : Runnable {
        override fun run() {
            if (!active) return
            poll()
            main.postDelayed(this, 1500)
        }
    }

    private fun startPoller() {
        main.removeCallbacks(poller)
        main.postDelayed(poller, 1500)
    }

    private fun http(method: String, path: String, body: String? = null): String? {
        return try {
            val conn = URL(BASE + path + ".json").openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                OutputStreamWriter(conn.outputStream).use { it.write(body) }
            }
            val text = conn.inputStream.bufferedReader().readText()
            if (text == "null") null else text
        } catch (e: Exception) {
            null
        }
    }

    private fun ensureFactory(ctx: Context) {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(ctx)
                .createInitializationOptions()
        )
        val adm = JavaAudioDeviceModule.builder(ctx)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .createPeerConnectionFactory()
    }

    private fun iceServers(): List<PeerConnection.IceServer> {
        return listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer(),
            PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer(),
            PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer()
        )
    }

    private fun makePc(ctx: Context) {
        ensureFactory(ctx)
        val config = PeerConnection.RTCConfiguration(iceServers())
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        config.iceCandidatePoolSize = 4
        pc = factory!!.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
                if (s == PeerConnection.IceConnectionState.FAILED) {
                    try { pc?.restartIce() } catch (e: Exception) {}
                }
            }
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(c: IceCandidate) {
                val path = callPath + if (role == "caller") "/callerIce" else "/calleeIce"
                val body = JSONObject()
                    .put("candidate", c.sdp)
                    .put("sdpMid", c.sdpMid)
                    .put("sdpMLineIndex", c.sdpMLineIndex)
                    .put("callId", callId)
                    .toString()
                io.execute { http("POST", path, body) }
            }
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(d: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(r: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = r?.track()
                if (track is AudioTrack) track.setEnabled(true)
            }
        })
        audioSource = factory!!.createAudioSource(MediaConstraints())
        audioTrack = factory!!.createAudioTrack("audio0", audioSource)
        audioTrack?.setEnabled(true)
        pc?.addTrack(audioTrack, listOf("stream0"))
    }

    private fun audioMode(ctx: Context, on: Boolean) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (on) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            } else {
                am.mode = AudioManager.MODE_NORMAL
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
        } catch (e: Exception) {}
    }

    private fun sdpObserver(
        onSet: () -> Unit = {},
        onCreated: (SessionDescription) -> Unit = {}
    ): SdpObserver {
        return object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) { onCreated(sdp) }
            override fun onSetSuccess() { onSet() }
            override fun onCreateFailure(e: String?) {}
            override fun onSetFailure(e: String?) {}
        }
    }

    private fun begin(ctx: Context) {
        if (active) endInternal(deleteNode = false, stopService = false)
        appCtx = ctx.applicationContext
        active = true
        answered = false
        remoteSet = false
        startedAt = System.currentTimeMillis()
        iceSeen.clear()
        pendingIce.clear()
        audioMode(ctx, true)
        makePc(ctx)
        // الـ poller مش بيشتغل هنا، بيشتغل بعد ما الـ offer أو الـ answer يتبعت
    }

    fun startCaller(ctx: Context, my: String, myName: String, peerKey: String) {
        role = "caller"
        myKey = my
        callPath = "/calls/" + peerKey
        callId = System.currentTimeMillis().toString() + "_" + (1000..9999).random()
        val myCallId = callId
        main.post {
            begin(ctx)
            pc?.createOffer(sdpObserver(onCreated = { offer ->
                pc?.setLocalDescription(sdpObserver(), offer)
                val body = JSONObject()
                    .put("from", my)
                    .put("fromName", myName)
                    .put("video", false)
                    .put("callId", myCallId)
                    .put("offer", JSONObject().put("type", "offer").put("sdp", offer.description))
                    .put("status", "ringing")
                    .put("time", System.currentTimeMillis())
                    .toString()
                io.execute {
                    http("PUT", callPath, body)
                    // دلوقتي بس ابدأ اسمع الرد، عشان متقراش مكالمة قديمة
                    if (active && callId == myCallId) main.post { startPoller() }
                }
            }), MediaConstraints())
        }
    }

    fun startCallee(ctx: Context, my: String) {
        role = "callee"
        myKey = my
        callPath = "/calls/" + my
        io.execute {
            val text = http("GET", callPath) ?: return@execute
            val node = JSONObject(text)
            val offerJson = node.optJSONObject("offer") ?: return@execute
            callId = node.optString("callId")
            val myCallId = callId
            val offer = SessionDescription(
                SessionDescription.Type.OFFER, offerJson.optString("sdp")
            )
            main.post {
                begin(ctx)
                pc?.setRemoteDescription(sdpObserver(onSet = {
                    remoteSet = true
                    flushIce()
                    pc?.createAnswer(sdpObserver(onCreated = { answer ->
                        pc?.setLocalDescription(sdpObserver(), answer)
                        val body = JSONObject()
                            .put("answer", JSONObject()
                                .put("type", "answer").put("sdp", answer.description))
                            .put("callId", myCallId)
                            .put("status", "accepted")
                            .toString()
                        io.execute {
                            http("PATCH", callPath, body)
                            if (active && callId == myCallId) main.post { startPoller() }
                        }
                    }), MediaConstraints())
                }), offer)
            }
        }
    }

    private fun flushIce() {
        for (c in pendingIce) {
            try { pc?.addIceCandidate(c) } catch (e: Exception) {}
        }
        pendingIce.clear()
    }

    private fun poll() {
        if (!active) return
        val path = callPath
        val myRole = role
        val myCallId = callId
        io.execute {
            val text = http("GET", path)
            if (!active || path != callPath || myCallId != callId) return@execute
            if (text == null) {
                if (System.currentTimeMillis() - startedAt > 10000) {
                    main.post { endInternal(deleteNode = false, stopService = true) }
                }
                return@execute
            }
            try {
                val node = JSONObject(text)
                // دي مكالمة تانية غير بتاعتنا، متلمسهاش
                if (myCallId.isNotEmpty() && node.optString("callId") != myCallId) {
                    return@execute
                }
                if (myRole == "caller" && !answered) {
                    val ans = node.optJSONObject("answer")
                    if (ans != null) {
                        answered = true
                        val desc = SessionDescription(
                            SessionDescription.Type.ANSWER, ans.optString("sdp")
                        )
                        main.post {
                            if (callId == myCallId) {
                                pc?.setRemoteDescription(sdpObserver(onSet = {
                                    remoteSet = true
                                    flushIce()
                                }), desc)
                            }
                        }
                    }
                }
            } catch (e: Exception) {}

            val icePath = path + if (myRole == "caller") "/calleeIce" else "/callerIce"
            val iceText = http("GET", icePath) ?: return@execute
            try {
                val iceObj = JSONObject(iceText)
                val keys = iceObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (iceSeen.contains(k)) continue
                    iceSeen.add(k)
                    val v = iceObj.optJSONObject(k) ?: continue
                    // ICE بتاع مكالمة قديمة، ارميه
                    val cid = v.optString("callId")
                    if (cid.isNotEmpty() && myCallId.isNotEmpty() && cid != myCallId) continue
                    val cand = IceCandidate(
                        v.optString("sdpMid"),
                        v.optInt("sdpMLineIndex"),
                        v.optString("candidate")
                    )
                    main.post {
                        if (callId != myCallId) return@post
                        if (remoteSet) {
                            try { pc?.addIceCandidate(cand) } catch (e: Exception) {}
                        } else {
                            pendingIce.add(cand)
                        }
                    }
                }
            } catch (e: Exception) {}
        }
    }

    fun toggleMute(): Boolean {
        val t = audioTrack ?: return true
        t.setEnabled(!t.enabled())
        return t.enabled()
    }

    fun end() {
        main.post { endInternal(deleteNode = true, stopService = true) }
    }

    private fun endInternal(deleteNode: Boolean, stopService: Boolean) {
        if (!active && pc == null) return
        active = false
        main.removeCallbacks(poller)
        val path = callPath
        val myCallId = callId
        if (deleteNode && path.isNotEmpty()) {
            io.execute {
                // امسح بس لو النود لسه بتاعة مكالمتنا، مش مكالمة جديدة
                val text = http("GET", path)
                if (text != null) {
                    try {
                        val node = JSONObject(text)
                        if (myCallId.isEmpty() || node.optString("callId") == myCallId) {
                            http("DELETE", path)
                        }
                    } catch (e: Exception) {
                        http("DELETE", path)
                    }
                }
            }
        }
        try { pc?.close() } catch (e: Exception) {}
        try { audioTrack?.dispose() } catch (e: Exception) {}
        try { audioSource?.dispose() } catch (e: Exception) {}
        pc = null
        audioTrack = null
        audioSource = null
        appCtx?.let { audioMode(it, false) }
        if (stopService) {
            appCtx?.stopService(Intent(appCtx, CallService::class.java))
        }
    }
}
