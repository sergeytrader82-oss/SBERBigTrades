package ru.sberbigtrades

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MarketDataService : Service() {
    companion object {
        const val ACTION_START = "ru.sberbigtrades.action.START"
        const val ACTION_RESTART = "ru.sberbigtrades.action.RESTART"
        const val ACTION_STOP = "ru.sberbigtrades.action.STOP"
        const val ACTION_SHOW_OVERLAY = "ru.sberbigtrades.action.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "ru.sberbigtrades.action.HIDE_OVERLAY"
        const val ACTION_RESET_ANALYSIS = "ru.sberbigtrades.action.RESET_ANALYSIS"
        const val ACTION_UPDATE = "ru.sberbigtrades.action.UPDATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_AUTHENTICATED = "authenticated"
        const val EXTRA_DIRECTION = "direction"
        const val EXTRA_PRICE = "price"
        const val EXTRA_QTY = "qty"
        const val EXTRA_AMOUNT = "amount"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_TIME = "time"
        const val EXTRA_LOG = "log"
        const val EXTRA_DELTA = "delta"
        const val EXTRA_CVD = "cvd"
        const val EXTRA_TRADE = "trade"
        private const val CHANNEL_ID = "market_data_service"
        private const val NOTIFICATION_ID = 8201
        private const val WS_URL = "wss://invest-public-api.tbank.ru/ws/tinkoff.public.invest.api.contract.v1.MarketDataStreamService/MarketDataServerSideStream"
        private val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
        private const val LOT_SIZE = 10L
    }

    private var socket: WebSocket? = null
    private var windowManager: WindowManager? = null
    private var overlay: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var delta = 0.0
    private var cvd = 0L
    private var latestDirection = "—"
    private var latestPrice = 0.0
    private var latestAmount = 0.0
    private var latestSource = "—"

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopStream()
                removeOverlay()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_OVERLAY -> {
                startForeground(NOTIFICATION_ID, buildNotification("Запуск плавающего окна"))
                if (socket == null) connect()
                showOverlay()
            }
            ACTION_RESTART -> {
                stopStream()
                delta = 0.0
                cvd = 0L
                startForeground(NOTIFICATION_ID, buildNotification("Переключение инструмента…"))
                connect()
            }
            ACTION_HIDE_OVERLAY -> removeOverlay()
            ACTION_RESET_ANALYSIS -> {
                delta = 0.0
                cvd = 0L
                updateOverlay()
                publishStatus("Расчёты Delta / CVD сброшены")
            }
            ACTION_START, null -> {
                startForeground(NOTIFICATION_ID, buildNotification("Подключение к T-Invest…"))
                if (socket == null) connect()
            }
        }
        return START_STICKY
    }

    private fun connect() {
        val prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val token = prefs.getString("token", "").orEmpty()
        val instrument = prefs.getString("instrument", "BBG004730N88").orEmpty()
        if (token.isBlank() || instrument.isBlank()) {
            publishStatus("Не указан API-ключ или инструмент")
            stopSelf()
            return
        }
        val request = Request.Builder().url(WS_URL)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Web-Socket-Protocol", "json").build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val subscribe = JSONObject()
                    .put("subscribeTradesRequest", JSONObject()
                        .put("subscriptionAction", "SUBSCRIPTION_ACTION_SUBSCRIBE")
                        .put("instruments", org.json.JSONArray().put(JSONObject().put("instrumentId", instrument.trim())))
                        .put("tradeSource", "TRADE_SOURCE_ALL")
                        .put("withOpenInterest", false))
                    .put("pingSettings", JSONObject().put("pingDelayMs", 30000))
                webSocket.send(subscribe.toString())
                publishStatus("Соединение установлено · подписка отправлена")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    sendBroadcast(Intent(ACTION_UPDATE).setPackage(packageName).putExtra(EXTRA_LOG, text))
                    val root = JSONObject(text)
                    val subscription = root.optJSONObject("subscribeTradesResponse")
                        ?: root.optJSONObject("result")?.optJSONObject("subscribeTradesResponse")
                    if (subscription != null) {
                        val status = subscription.optJSONArray("tradeSubscriptions")
                            ?.optJSONObject(0)?.optString("subscriptionStatus") ?: "Статус не указан"
                        val success = status == "SUBSCRIPTION_STATUS_SUCCESS"
                        if (success) getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putBoolean("authenticated", true).apply()
                        publishStatus("Статус подписки: $status", success)
                    }
                    val error = root.optJSONObject("error")
                    if (error != null) publishStatus("Ошибка API: " + error.optString("message"))
                    val trade = root.optJSONObject("trade") ?: root.optJSONObject("result")?.optJSONObject("trade")
                    if (trade != null) handleTrade(trade)
                } catch (e: Exception) {
                    publishStatus("Ошибка обработки данных: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socket = null
                publishStatus("Ошибка WebSocket: ${t.message ?: "нет соединения"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socket = null
                publishStatus("Соединение закрыто: $reason")
            }
        })
    }

    private fun handleTrade(trade: JSONObject) {
        val priceObject = trade.optJSONObject("price") ?: JSONObject()
        val price = priceObject.optDouble("units", 0.0) + priceObject.optDouble("nano", 0.0) / 1_000_000_000.0
        val lots = trade.optLong("quantity", 0L)
        val qty = lots * LOT_SIZE
        val direction = when (trade.optString("direction")) {
            "BUY", "TRADE_DIRECTION_BUY" -> "BUY"
            "SELL", "TRADE_DIRECTION_SELL" -> "SELL"
            else -> "?"
        }
        if (price <= 0 || lots <= 0 || (direction != "BUY" && direction != "SELL")) return
        val source = trade.optString("tradeSource", "TRADE_SOURCE_UNKNOWN")
        val time = trade.optString("time", "")
        val amount = price * qty
        val prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val threshold = prefs.getString("threshold", "500000")?.toDoubleOrNull() ?: 500000.0
        val selectedSource = prefs.getString("analysisSource", "TRADE_SOURCE_EXCHANGE")
        if (source == selectedSource) {
            delta += if (direction == "BUY") amount else -amount
            cvd += if (direction == "BUY") qty else -qty
        }
        // В плавающем окне сохраняем именно последнюю крупную сделку,
        // порог берём из тех же настроек, что и в основном экране.
        if (amount >= threshold) {
            latestDirection = direction
            latestPrice = price
            latestAmount = amount
            latestSource = source
        }
        updateOverlay()
        val data = Intent(ACTION_UPDATE).setPackage(packageName)
            .putExtra(EXTRA_TRADE, JSONObject()
                .put("id", "$time-$price-$lots-$direction")
                .put("time", time).put("direction", direction).put("price", price)
                .put("qty", qty).put("amount", amount).put("source", source).toString())
            .putExtra(EXTRA_DELTA, delta).putExtra(EXTRA_CVD, cvd)
            .putExtra(EXTRA_DIRECTION, direction).putExtra(EXTRA_PRICE, price)
            .putExtra(EXTRA_QTY, qty).putExtra(EXTRA_AMOUNT, amount)
            .putExtra(EXTRA_SOURCE, source).putExtra(EXTRA_TIME, time)
        sendBroadcast(data)
        updateNotification("LIVE · Последняя сделка $direction")
    }

    private fun publishStatus(message: String, authenticated: Boolean = false) {
        sendBroadcast(Intent(ACTION_UPDATE).setPackage(packageName)
            .putExtra(EXTRA_STATUS, message)
            .putExtra(EXTRA_AUTHENTICATED, authenticated)
            .putExtra(EXTRA_DELTA, delta).putExtra(EXTRA_CVD, cvd))
        updateNotification(message)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "SBER BigTrades", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Фоновое получение рыночных сделок"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val openIntent = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("SBER BigTrades")
            .setContentText(message)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            publishStatus("Разрешите отображение поверх других приложений")
            return
        }
        if (overlay != null) return
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(AndroidColor.rgb(24, 34, 45))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "SBER BigTrades · LIVE"
            setTextColor(AndroidColor.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        val expand = Button(this).apply {
            text = "↗"
            setOnClickListener {
                startActivity(Intent(this@MarketDataService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        val close = Button(this).apply {
            text = "×"
            setOnClickListener { removeOverlay() }
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(expand)
        header.addView(close)
        val metrics = TextView(this).apply {
            tag = "metrics"
            setTextColor(AndroidColor.WHITE)
            textSize = 15f
            setPadding(0, 10, 0, 8)
        }
        val last = TextView(this).apply {
            tag = "last"
            setTextColor(AndroidColor.rgb(53, 208, 127))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(header)
        root.addView(metrics)
        root.addView(last)
        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.88f).toInt().coerceAtMost(360),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 160
        }
        header.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x; startY = params.y
                        touchX = event.rawX; touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = startX + (event.rawX - touchX).toInt()
                        params.y = startY + (event.rawY - touchY).toInt()
                        windowManager?.updateViewLayout(root, params)
                        return true
                    }
                }
                return false
            }
        })
        overlay = root
        overlayParams = params
        try {
            windowManager?.addView(root, params)
            updateOverlay()
        } catch (e: Exception) {
            overlay = null
            overlayParams = null
            publishStatus("Не удалось открыть плавающее окно: ${e.message}")
        }
    }

    private fun updateOverlay() {
        val root = overlay as? LinearLayout ?: return
        val metrics = root.findViewWithTag<TextView>("metrics") ?: return
        val last = root.findViewWithTag<TextView>("last") ?: return
        metrics.text = "Delta  ${String.format("%+,.0f", delta)} ₽     CVD  ${String.format("%+,d", cvd)} акций"
        last.text = "Последняя: $latestDirection · ${String.format("%,.0f", latestAmount)} ₽\nЦена ${String.format("%.2f", latestPrice)} ₽ · ${latestSource.removePrefix("TRADE_SOURCE_")}"
        last.setTextColor(if (latestDirection == "BUY") AndroidColor.rgb(53, 208, 127) else AndroidColor.rgb(255, 100, 124))
    }

    private fun removeOverlay() {
        overlay?.let { view ->
            try { windowManager?.removeView(view) } catch (_: Exception) {}
        }
        overlay = null
        overlayParams = null
    }

    private fun stopStream() {
        socket?.close(1000, "Остановлено пользователем")
        socket = null
    }

    override fun onDestroy() {
        stopStream()
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
