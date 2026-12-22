package com.youssef.ychat

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

const val FB = "https://kish-y-default-rtdb.firebaseio.com/youssefchat/y2"

fun userKey(name: String): String {
    val b = Base64.encodeToString(
        name.toByteArray(Charsets.UTF_8),
        Base64.NO_WRAP
    )
    return b.replace("+", "-").replace("/", "_").replace("=", "")
}

fun fbGet(path: String): String? {
    return try {
        val c = URL(FB + path + ".json").openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null
    } catch (e: Exception) { null }
}

fun fbDelete(path: String) {
    try {
        val c = URL(FB + path + ".json").openConnection() as HttpURLConnection
        c.requestMethod = "DELETE"
        c.connectTimeout = 8000
        c.responseCode
    } catch (e: Exception) {}
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "REJECT_CALL") {
            val prefs = context.getSharedPreferences("ychat", Context.MODE_PRIVATE)
            val name = prefs.getString("name", "") ?: ""
            if (name.isNotEmpty()) {
                Thread { fbDelete("/calls/" + userKey(name)) }.start()
            }
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.cancel(3)
        }
    }
}

class NotifyService : Service() {

    @Volatile private var running = true
    private var lastCallTime = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, "bg")
            .setContentTitle("Y chat")
            .setContentText("جاهز يستلم رسايل ومكالمات")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(2, n)
        }
        Thread { loop() }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("bg", "الخلفية", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel("msgs", "الرسايل", NotificationManager.IMPORTANCE_HIGH)
        )
        val callCh = NotificationChannel(
            "incoming", "المكالمات الواردة", NotificationManager.IMPORTANCE_HIGH
        )
        callCh.setSound(
            android.media.RingtoneManager.getDefaultUri(
                android.media.RingtoneManager.TYPE_RINGTONE
            ), null
        )
        callCh.enableVibration(true)
        nm.createNotificationChannel(callCh)
    }

    private fun loop() {
        while (running) {
            try { check() } catch (e: Exception) {}
            try { Thread.sleep(4000) } catch (e: Exception) {}
        }
    }

    private fun check() {
        val prefs = getSharedPreferences("ychat", Context.MODE_PRIVATE)
        val name = prefs.getString("name", "") ?: ""
        if (name.isEmpty()) return
        val myKey = userKey(name)

        checkCall(myKey)
        checkMessages(myKey, prefs)
    }

    private fun checkCall(myKey: String) {
        val raw = fbGet("/calls/$myKey") ?: return
        if (raw == "null") return
        val c = JSONObject(raw)
        if (c.optString("status") != "ringing") return
        val time = c.optLong("time")
        if (System.currentTimeMillis() - time > 60000) return
        if (time == lastCallTime) return
        lastCallTime = time

        val fromName = c.optString("fromName", "حد")
        val video = c.optBoolean("video")

        val acceptIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("action", "accept_call")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val accept = PendingIntent.getActivity(
            this, 10, acceptIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val reject = PendingIntent.getBroadcast(
            this, 11,
            Intent(this, CallActionReceiver::class.java).setAction("REJECT_CALL"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val n = NotificationCompat.Builder(this, "incoming")
            .setContentTitle(fromName)
            .setContentText(if (video) "بيتصل فيديو 🎥" else "بيتصل صوت 📞")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(accept, true)
            .setContentIntent(accept)
            .setAutoCancel(true)
            .setTimeoutAfter(60000)
            .addAction(android.R.drawable.sym_call_outgoing, "رد ✅", accept)
            .addAction(android.R.drawable.sym_call_missed, "رفض ❌", reject)
            .build()

        getSystemService(NotificationManager::class.java).notify(3, n)
    }

    private fun checkMessages(myKey: String, prefs: android.content.SharedPreferences) {
        val friendsRaw = fbGet("/friends/$myKey") ?: return
        if (friendsRaw == "null") return
        val friends = JSONObject(friendsRaw)
        val usersRaw = fbGet("/users") ?: return
        val users = if (usersRaw == "null") JSONObject() else JSONObject(usersRaw)

        val keys = friends.keys()
        while (keys.hasNext()) {
            val fk = keys.next()
            val thread = listOf(myKey, fk).sorted().joinToString("_")
            val raw = fbGet("/dms/$thread") ?: continue
            if (raw == "null") continue
            val msgs = JSONObject(raw)

            val prefKey = "last_$thread"
            var last = prefs.getLong(prefKey, -1L)
            var newest = last
            var notifyText: String? = null
            var count = 0

            val mk = msgs.keys()
            while (mk.hasNext()) {
                val m = msgs.optJSONObject(mk.next()) ?: continue
                val t = m.optLong("time")
                if (t > newest) newest = t
                if (last >= 0 && t > last && m.optString("from") != myKey
                    && m.optString("type") != "call"
                ) {
                    count++
                    notifyText = when {
                        m.has("img") -> "📷 صورة"
                        m.has("vid") -> "🎥 فيديو"
                        m.has("file") -> "📎 " + m.optString("fileName", "ملف")
                        else -> m.optString("text")
                    }
                }
            }
            if (newest != last) {
                prefs.edit().putLong(prefKey, newest).apply()
            }
            if (count > 0 && notifyText != null) {
                val senderName = users.optJSONObject(fk)?.optString("name") ?: "رسالة جديدة"
                notifyMessage(fk, senderName, notifyText, count)
            }
        }
    }

    private fun notifyMessage(friendKey: String, sender: String, text: String, count: Int) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("action", "open_chat")
            putExtra("chatKey", friendKey)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val open = PendingIntent.getActivity(
            this, friendKey.hashCode(), openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = if (count > 1) "$count رسايل جديدة" else text
        val n = NotificationCompat.Builder(this, "msgs")
            .setContentTitle(sender)
            .setContentText(body)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(1000 + (friendKey.hashCode() and 0xFFFF), n)
    }
}
