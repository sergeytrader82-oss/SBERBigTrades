package ru.sberbigtrades

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

internal fun automaticAnalysisSource(): String {
    val day = LocalDate.now(ZoneId.of("Europe/Moscow")).dayOfWeek
    return if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) "TRADE_SOURCE_DEALER" else "TRADE_SOURCE_EXCHANGE"
}

class MarketDataService : Service() {
    companion object {
        const val ACTION_START = "ru.sberbigtrades.action.START"
        const val ACTION_RESTART = "ru.sberbigtrades.action.RESTART"
        const val ACTION_STOP = "ru.sberbigtrades.action.STOP"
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
    private var delta = 0.0
    private var cvd = 0L
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private var reconnectRunnable: Runnable? = null
    private var reconnectAttempts = 0
    @Volatile private var stoppedByUser = false

    override fun onCreate() {
        super.onCreate()
        DiagnosticLogger.log(this, "SERVICE", "MarketDataService created")
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DiagnosticLogger.log(this, "SERVICE", "onStartCommand action=" + intent?.action + " startId=" + startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stoppedByUser = true
                stopStream()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                stoppedByUser = false
                reconnectAttempts = 0
                stopStream()
                delta = 0.0
                cvd = 0L
                startForeground(NOTIFICATION_ID, buildNotification("Переключение инструмента…"))
                connect()
            }
            ACTION_RESET_ANALYSIS -> {
                delta = 0.0
                cvd = 0L
                publishStatus("Расчёты Delta / CVD сброшены")
            }
            ACTION_START, null -> {
                stoppedByUser = false
                startForeground(NOTIFICATION_ID, buildNotification("Подключение к T-Invest…"))
                if (socket == null && reconnectRunnable == null) connect()
            }
        }
        return START_STICKY
    }

    private fun connect() {
        val prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val rawToken = prefs.getString("token", "").orEmpty()
        val token = rawToken.filterNot { it.isWhitespace() }
        DiagnosticLogger.log(this, "AUTH", "Service loading token; present=" + token.isNotBlank())
        if (token != rawToken) prefs.edit().putString("token", token).apply()
        val instrument = prefs.getString("instrument", "BBG004730N88").orEmpty()
        if (token.isBlank() || instrument.isBlank()) {
            publishStatus("Не указан API-ключ или инструмент")
            stopSelf()
            return
        }
        try {
            val request = Request.Builder().url(WS_URL)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Web-Socket-Protocol", "json").build()
            socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socket !== webSocket) {
                    webSocket.cancel()
                    return
                }
                reconnectAttempts = 0
                DiagnosticLogger.log(this@MarketDataService, "WEBSOCKET", "Socket opened; HTTP=" + response.code)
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
                        getSharedPreferences("prefs", Context.MODE_PRIVATE).edit()
                            .putBoolean("authenticated", success)
                            .apply()
                        publishStatus(
                            if (success) "Статус подписки: $status" else "Ошибка подписки API: $status",
                            success
                        )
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
                DiagnosticLogger.log(this@MarketDataService, "WEBSOCKET", "Failure; HTTP=" + response?.code, t)
                if (socket !== webSocket) return
                socket = null
                if (response?.code == 401 || response?.code == 403) {
                    getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putBoolean("authenticated", false).apply()
                    publishStatus("Ошибка авторизации API: HTTP ${response.code}")
                    return
                }
                publishStatus("Соединение потеряно: ${t.message ?: "нет соединения"}")
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                DiagnosticLogger.log(this@MarketDataService, "WEBSOCKET", "Closed code=" + code + " reason=" + reason)
                if (socket !== webSocket) return
                socket = null
                if (code == 1000 && reason == "Остановлено пользователем") return
                publishStatus("Соединение закрыто: $reason")
                scheduleReconnect()
            }
            })
        } catch (e: Exception) {
            socket = null
            DiagnosticLogger.log(this, "WEBSOCKET", "Request creation failed: " + e.javaClass.simpleName, e)
            publishStatus("Не удалось создать запрос WebSocket: ${e.message ?: e.javaClass.simpleName}")
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (stoppedByUser || reconnectRunnable != null) return
        reconnectAttempts += 1
        val exponent = (reconnectAttempts - 1).coerceAtMost(5)
        val delayMs = minOf(1_000L shl exponent, 30_000L)
        publishStatus("Повторное подключение через ${delayMs / 1000} сек.")
        val task = Runnable {
            reconnectRunnable = null
            if (!stoppedByUser && socket == null) connect()
        }
        reconnectRunnable = task
        reconnectHandler.postDelayed(task, delayMs)
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let(reconnectHandler::removeCallbacks)
        reconnectRunnable = null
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
        val selectedSource = automaticAnalysisSource()
        val previousSource = prefs.getString("analysisSource", "")
        if (previousSource != selectedSource) {
            delta = 0.0
            cvd = 0L
            prefs.edit().putString("analysisSource", selectedSource).apply()
            DiagnosticLogger.log(this, "SERVICE", "Automatic analysis source switched to $selectedSource")
        }
        if (source == selectedSource) {
            delta += if (direction == "BUY") amount else -amount
            cvd += if (direction == "BUY") qty else -qty
        }
        val data = Intent(ACTION_UPDATE).setPackage(packageName)
            .putExtra(EXTRA_TRADE, JSONObject()
                .put("id", java.util.UUID.randomUUID().toString())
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

    private fun stopStream() {
        cancelReconnect()
        socket?.close(1000, "Остановлено пользователем")
        socket = null
    }

    override fun onDestroy() {
        stoppedByUser = true
        cancelReconnect()
        DiagnosticLogger.log(this, "SERVICE", "MarketDataService destroyed")
        stopStream()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
