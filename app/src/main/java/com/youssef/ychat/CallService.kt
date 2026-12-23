package com.youssef.ychat

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class CallService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // التطبيق اتمسح من الأخيرة، المكالمة تفضل شغالة
        super.onTaskRemoved(rootIntent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "calls"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                channelId, "المكالمات", NotificationManager.IMPORTANCE_DEFAULT
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("action", "open_call")
        }

        val openApp = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val reshowIntent = Intent(this, CallService::class.java)
        val reshow = PendingIntent.getService(
            this, 1, reshowIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Y chat")
            .setContentText("المكالمة شغالة، دوس عشان ترجع")
            .setSmallIcon(android.R.drawable.sym_call_outgoing)
            .setContentIntent(openApp)
            .setDeleteIntent(reshow)
            .setOngoing(true)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                1, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(1, notification)
        }

        when (intent?.getStringExtra("cmd")) {
            "native_caller" -> NativeCall.startCaller(
                this,
                intent.getStringExtra("myKey") ?: "",
                intent.getStringExtra("myName") ?: "",
                intent.getStringExtra("peerKey") ?: ""
            )
            "native_callee" -> NativeCall.startCallee(
                this,
                intent.getStringExtra("myKey") ?: ""
            )
            "native_mute" -> NativeCall.toggleMute()
            "native_end" -> NativeCall.end()
        }

        return START_STICKY
    }
}
