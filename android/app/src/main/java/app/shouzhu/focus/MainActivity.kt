package app.shouzhu.focus

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

/**
 * 一个壳：WebView 跑 Web 端的界面，原生只补三件 Web 做不到的事
 *   1. 读取系统“使用情况访问”（今天的手机前台时长）
 *   2. 每晚到点发系统通知
 *   3. 前台计时（锁屏也计时，结束自动打勾）
 *
 * 调试：可以在 SharedPreferences 里设置 webUrl 指向局域网服务器，
 *      这样改 Web 端不用每次重装 APK。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var pendingDone = false

    private val doneReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == FocusService.ACTION_DONE) {
                pendingDone = true
                runOnUiThread {
                    web.evaluateJavascript("window.onNativeFocusDone && window.onNativeFocusDone()", null)
                    Toast.makeText(this@MainActivity, "这一块完成了", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回到前台时重新读一次（用户可能刚去开了权限）
        if (this::web.isInitialized) {
            web.postDelayed({ web.evaluateJavascript("window.onNativeRefresh && window.onNativeRefresh()", null) }, 600)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        setupWebView()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        val filter = IntentFilter(FocusService.ACTION_DONE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(doneReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(doneReceiver, filter)
        }

        // 恢复上次设置的提醒
        val sp = getSharedPreferences("shouzhu", Context.MODE_PRIVATE)
        val hour = sp.getInt("reminderHour", 21)
        if (hour > 0) ReminderReceiver.schedule(this, hour)

        val url = sp.getString("webUrl", null)
        if (url != null) web.loadUrl(url) else web.loadUrl("file:///android_asset/www/index.html")

        // 从“对账提醒”通知点进来时，直接落在今天
        if (intent?.getStringExtra("scroll") == "today") {
            web.postDelayed({ web.evaluateJavascript("App.switchView(\"today\")", null) }, 800)
        }
    }

    private fun setupWebView() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            textZoom = 100
        }
        web.webChromeClient = WebChromeClient()
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(this), "NativeBridge")
    }

    override fun onDestroy() {
        try { unregisterReceiver(doneReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    /** 供桥调用：在主线程执行 JS */
    fun evalJs(js: String) {
        runOnUiThread { web.evaluateJavascript(js, null) }
    }

    class Bridge(activity: MainActivity) {
        private val ref = WeakReference(activity)
        private val ctx: Context? get() = ref.get()

        @JavascriptInterface
        fun readPhoneHours(): Float {
            val c = ctx ?: return -1f
            return UsageStatsReader.foregroundHoursToday(c) ?: -1f
        }

        @JavascriptInterface
        fun readAppUsage(): String {
            val c = ctx ?: return "[]"
            return UsageStatsReader.topAppsToday(c)
        }

        @JavascriptInterface
        fun readPhoneHoursForDate(date: String): Float {
            val c = ctx ?: return -1f
            return UsageStatsReader.hoursForDate(c, date)
        }

        @JavascriptInterface
        fun openUsageAccess() {
            ctx?.let { UsageStatsReader.openSettings(it) }
        }

        @JavascriptInterface
        fun scheduleReminder(hour: Int, minute: Int): String {
            val c = ctx ?: return "error"
            c.getSharedPreferences("shouzhu", Context.MODE_PRIVATE).edit()
                .putInt("reminderHour", hour).putInt("reminderMinute", minute).apply()
            if (hour <= 0) { ReminderReceiver.schedule(c, 0, 0); return "off" }
            ReminderReceiver.schedule(c, hour, minute)
            val am = c.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            val exact = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                am.canScheduleExactAlarms() else true
            return if (exact) "exact" else "inexact"
        }


        /** 网页把今天/昨天的摘要推过来，通知就显示这段文字 */
        @JavascriptInterface
        fun setReminderText(title: String, text: String) {
            val c = ctx ?: return
            c.getSharedPreferences("shouzhu", Context.MODE_PRIVATE).edit()
                .putString("reminderTitle", title)
                .putString("reminderText", text)
                .apply()
        }

        /** 立刻发一条，用来验证通知权限 */
        @JavascriptInterface
        fun testNotify() {
            val a = ref.get() ?: return
            val intent = android.content.Intent(a, ReminderReceiver::class.java)
            a.sendBroadcast(intent)
        }

        /** 抓取网页/Feed 内容（绕开浏览器跨域），结果通过 window.__onHttpGet 回传 */
        @JavascriptInterface
        fun httpGet(reqId: String, url: String) {
            val a = ref.get() ?: return
            Thread {
                var body = ""
                try {
                    val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 12000
                    conn.readTimeout = 20000
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) ShouZhu/1.0")
                    conn.setRequestProperty("Accept", "*/*")
                    val code = conn.responseCode
                    if (code in 200..299) {
                        body = conn.inputStream.bufferedReader().use { it.readText() }.take(400_000)
                    } else {
                        body = "ERR HTTP " + code
                    }
                } catch (e: Exception) {
                    body = "ERR " + (e.message ?: "network")
                }
                val quoted = org.json.JSONObject.quote(body)
                a.runOnUiThread { a.evalJs("window.__onHttpGet && window.__onHttpGet($reqId, $quoted)") }
            }.start()
        }


        /** 把 canvas 导出的 PNG 存进系统相册（Pictures/守住） */
        @JavascriptInterface
        fun saveImage(dataUrl: String): String {
            val a = ref.get() ?: return ""
            return try {
                val b64 = dataUrl.substringAfter("base64,", "")
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                val name = "shouzhu-" + System.currentTimeMillis() + ".png"
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/守住")
                    }
                    val uri = a.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return ""
                    a.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    "Pictures/守住/" + name
                } else {
                    val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES), "守住")
                    dir.mkdirs()
                    val f = java.io.File(dir, name)
                    f.writeBytes(bytes)
                    android.media.MediaScannerConnection.scanFile(a, arrayOf(f.absolutePath), null, null)
                    "Pictures/守住/" + f.name
                }
            } catch (e: Exception) {
                ""
            }
        }
        /** 打开外部链接 */
        @JavascriptInterface
        fun openUrl(url: String) {
            val a = ref.get() ?: return
            try {
                val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                a.startActivity(i)
            } catch (e: Exception) {}
        }

        /** 立刻弹一条通知 */
        @JavascriptInterface
        fun notifyNow(title: String, body: String) {
            val a = ref.get() ?: return
            val nm = a.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel("proactive", "主动提醒", android.app.NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val open = android.content.Intent(a, MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            val pi = android.app.PendingIntent.getActivity(a, 7, open, android.app.PendingIntent.FLAG_IMMUTABLE)
            val notif = androidx.core.app.NotificationCompat.Builder(a, "proactive")
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(3001, notif)
        }

        /** 原生直接调 DeepSeek，绕开浏览器跨域限制。结果通过 window.__onAiResult 回传。 */
        @JavascriptInterface
        fun aiChat(reqId: String, apiKey: String, payload: String) {
            val a = ref.get() ?: return
            Thread {
                var text = ""
                try {
                    val conn = java.net.URL("https://api.deepseek.com/chat/completions").openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 20000
                    conn.readTimeout = 90000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.setRequestProperty("Authorization", "Bearer $apiKey")
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                    text = if (code in 200..299) body else "{\"error\":\"HTTP $code\"}"
                } catch (e: Exception) {
                    val msg = (e.message ?: "网络错误").replace("\"", "'")
                    text = "{\"error\":\"$msg\"}"
                }
                val quoted = org.json.JSONObject.quote(text)
                a.evalJs("window.__onAiResult && window.__onAiResult($reqId, $quoted)")
            }.start()
        }

        @JavascriptInterface
        fun startFocus(minutes: Int) {
            val c = ctx ?: return
            FocusService.start(c, minutes, "守住 · 专注")
        }

        @JavascriptInterface
        fun stopFocus() {
            ctx?.let { FocusService.stop(it) }
        }
    }
}
