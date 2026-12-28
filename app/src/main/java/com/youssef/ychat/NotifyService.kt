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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val FB = "https://kish-y-default-rtdb.firebaseio.com/youssefchat/y2"

fun userKey(name: String): String {
    val b = Base64.encodeToString(name.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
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
            if (name.isNotEmpty()) Thread { fbDelete("/calls/" + userKey(name)) }.start()
            context.getSystemService(NotificationManager::class.java).cancel(3)
        }
    }
}

class NotifyService : Service() {

    @Volatile private var running = true
    private var lastCallTime = 0L
    private val listeningThreads = HashSet<String>()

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
        Thread { listenCalls() }.start()
        Thread { listenFriends() }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("bg", "الخلفية", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(
            NotificationChannel("msgs", "الرسايل", NotificationManager.IMPORTANCE_HIGH))
        val callCh = NotificationChannel(
            "incoming", "المكالمات الواردة", NotificationManager.IMPORTANCE_HIGH)
        callCh.setSound(
            android.media.RingtoneManager.getDefaultUri(
                android.media.RingtoneManager.TYPE_RINGTONE), null)
        callCh.enableVibration(true)
        nm.createNotificationChannel(callCh)
    }

    private fun myKey(): String {
        val name = getSharedPreferences("ychat", Context.MODE_PRIVATE)
            .getString("name", "") ?: ""
        return if (name.isEmpty()) "" else userKey(name)
    }

    /* اتصال ساكت على مسار واحد، بينده onData بس لما حاجة تتغير */
    private fun stream(path: String, query: String?, onData: (JSONObject) -> Unit) {
        var retry = 2000L
        while (running) {
            val k = myKey()
            if (k.isEmpty()) {
                try { Thread.sleep(5000) } catch (e: Exception) {}
                continue
            }
            try {
                val url = FB + path.replace("{me}", k) + ".json" +
                    if (query != null) "?" + query else ""
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "text/event-stream")
                conn.connectTimeout = 10000
                conn.readTimeout = 0
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                retry = 2000L
                var event = ""
                var node = JSONObject()
                while (running) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("event:")) event = line.substring(6).trim()
                    if (!line.startsWith("data:")) continue
                    val data = line.substring(5).trim()
                    if (data == "null") continue
                    val obj = try { JSONObject(data) } catch (e: Exception) { continue }
                    val p = obj.optString("path", "/")
                    val parts = p.split("/").filter { it.isNotEmpty() }
                    if (event == "put") {
                        if (parts.isEmpty()) {
                            node = obj.optJSONObject("data") ?: JSONObject()
                        } else {
                            var o = node
                            for (i in 0 until parts.size - 1) {
                                if (o.optJSONObject(parts[i]) == null) {
                                    o.put(parts[i], JSONObject())
                                }
                                o = o.getJSONObject(parts[i])
                            }
                            val v = obj.opt("data")
                            if (v == null || v == JSONObject.NULL) o.remove(parts.last())
                            else o.put(parts.last(), v)
                        }
                        onData(node)
                    } else if (event == "patch") {
                        var o = node
                        for (part in parts) {
                            if (o.optJSONObject(part) == null) o.put(part, JSONObject())
                            o = o.getJSONObject(part)
                        }
                        val patch = obj.optJSONObject("data") ?: continue
                        val pk = patch.keys()
                        while (pk.hasNext()) {
                            val key = pk.next()
                            val v = patch.opt(key)
                            if (v == null || v == JSONObject.NULL) o.remove(key)
                            else o.put(key, v)
                        }
                        onData(node)
                    }
                }
                conn.disconnect()
            } catch (e: Exception) {
                try { Thread.sleep(retry) } catch (e2: Exception) {}
                retry = minOf(retry * 2, 60000L)
            }
        }
    }

    private fun listenCalls() {
        stream("/calls/{me}", null) { c ->
            if (c.optString("status") != "ringing") return@stream
            val time = c.optLong("time")
            if (System.currentTimeMillis() - time > 60000) return@stream
            if (time == lastCallTime) return@stream
            lastCallTime = time
            showIncoming(c.optString("fromName", "حد"), c.optBoolean("video"))
        }
    }

    private fun listenFriends() {
        stream("/friends/{me}", null) { friends ->
            val me = myKey()
            val keys = friends.keys()
            while (keys.hasNext()) {
                val fk = keys.next()
                val thread = listOf(me, fk).sorted().joinToString("_")
                val isNew = synchronized(listeningThreads) {
                    listeningThreads.add(thread)
                }
                if (!isNew) continue
                Thread { listenThread(me, fk, thread) }.start()
            }
        }
    }

    private fun listenThread(me: String, friendKey: String, thread: String) {
        val prefs = getSharedPreferences("ychat", Context.MODE_PRIVATE)
        val prefKey = "last_$thread"
        var last = prefs.getLong(prefKey, -1L)
        if (last < 0) {
            last = System.currentTimeMillis()
            prefs.edit().putLong(prefKey, last).apply()
        }
        val query = "orderBy=" + URLEncoder.encode("\"time\"", "UTF-8") +
            "&startAt=" + (last + 1)
        stream("/dms/$thread", query) { msgs ->
            var newest = prefs.getLong(prefKey, last)
            var notifyText: String? = null
            var count = 0
            val mk = msgs.keys()
            while (mk.hasNext()) {
                val m = msgs.optJSONObject(mk.next()) ?: continue
                val t = m.optLong("time")
                if (t > newest) {
                    if (m.optString("from") != me && m.optString("type") != "call") {
                        count++
                        notifyText = when {
                            m.has("img") -> "📷 صورة"
                            m.has("vid") -> "🎥 فيديو"
                            m.has("aud") -> "🎤 ريكورد"
                            m.has("file") -> "📎 " + m.optString("fileName", "ملف")
                            else -> m.optString("text")
                        }
                    }
                    newest = t
                }
            }
            if (newest > prefs.getLong(prefKey, last)) {
                prefs.edit().putLong(prefKey, newest).apply()
            }
            val text = notifyText
            if (count > 0 && text != null) {
                val rawName = fbGet("/users/$friendKey/name")
                val sender = rawName?.trim('"')?.takeIf { it.isNotEmpty() }
                    ?: "رسالة جديدة"
                notifyMessage(friendKey, sender, text, count)
            }
        }
    }

    private fun showIncoming(fromName: String, video: Boolean) {
        val acceptIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("action", "accept_call")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val accept = PendingIntent.getActivity(
            this, 10, acceptIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val reject = PendingIntent.getBroadcast(
            this, 11,
            Intent(this, CallActionReceiver::class.java).setAction("REJECT_CALL"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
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

    private fun notifyMessage(friendKey: String, sender: String, text: String, count: Int) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("action", "open_chat")
            putExtra("chatKey", friendKey)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val open = PendingIntent.getActivity(
            this, friendKey.hashCode(), openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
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
