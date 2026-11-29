package ru.sberbigtrades

import android.os.Bundle
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val SBER_LOT_SIZE = 10L

private const val WS_URL =
    "wss://invest-public-api.tbank.ru/ws/tinkoff.public.invest.api.contract.v1.MarketDataStreamService/MarketDataServerSideStream"

private val wsClient = OkHttpClient.Builder()
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .build()

private val mainHandler = Handler(Looper.getMainLooper())

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var showSplash by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                delay(1200)
                showSplash = false
            }
            if (showSplash) SplashScreen() else Screen(this)
        }
    }
}

@Composable
private fun SplashScreen() {
    val dark = Color(0xFF101720)
    val green = Color(0xFF35D07F)
    Column(
        modifier = Modifier.fillMaxSize().background(dark).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(104.dp).background(Color(0xFF183D30), MaterialTheme.shapes.large),
            contentAlignment = Alignment.Center
        ) {
            Text("B", color = green, fontSize = 58.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(20.dp))
        Text("SBER BigTrades", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Профессиональный анализ рыночных сделок", color = Color.LightGray, fontSize = 13.sp)
        Spacer(Modifier.height(56.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(0.58f),
            color = green,
            trackColor = Color(0xFF293541)
        )
    }
}

data class Trade(
    val id: String,
    val time: String,
    val direction: String,
    val price: Double,
    val qty: Long,
    val amount: Double,
    val source: String
) {
    val signedAmount: Double
        get() = when (direction) {
            "BUY" -> amount
            "SELL" -> -amount
            else -> 0.0
        }

    val signedQty: Long
        get() = when (direction) {
            "BUY" -> qty
            "SELL" -> -qty
            else -> 0L
        }
}

fun formatLocalTime(time: String): String {
    return try {
        Instant.parse(time)
            .atZone(ZoneId.systemDefault())
            .format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            )
    } catch (e: Exception) {
        time.replace("T", " ").take(19)
    }
}

fun priceFromJson(price: JSONObject): Double {
    return price.optDouble("units", 0.0) +
        price.optDouble("nano", 0.0) / 1_000_000_000.0
}

@Composable
fun Screen(context: Context) {

    val prefs = context.getSharedPreferences(
        "prefs",
        Context.MODE_PRIVATE
    )

    var authenticated by remember { mutableStateOf(false) }
    var tokenVisible by remember { mutableStateOf(false) }

    var token by remember {
        mutableStateOf(
            prefs.getString("token", "") ?: ""
        )
    }

    var instrument by remember {
        mutableStateOf(
            prefs.getString("instrument", "BBG004730N88")
                ?: "BBG004730N88"
        )
    }

    var thresholdText by remember {
        mutableStateOf(
            prefs.getString("threshold", "500000") ?: "500000"
        )
    }

    var threshold by remember {
        mutableDoubleStateOf(
            thresholdText.toDoubleOrNull() ?: 500000.0
        )
    }

    var trades by remember {
        mutableStateOf(listOf<Trade>())
    }

    var status by remember {
        mutableStateOf(
            "Введите API-ключ и нажмите Подключить"
        )
    }
	var debugMessage by remember {
    mutableStateOf("Ожидание сообщений сервера...")
}

    var messageLog by remember { mutableStateOf(listOf<String>()) }

    var running by remember {
        mutableStateOf(false)
    }

    var cvd by remember {
        mutableLongStateOf(0L)
    }

    var deltaRub by remember {
        mutableDoubleStateOf(0.0)
    }

    var buyTurnover by remember { mutableDoubleStateOf(0.0) }
    var sellTurnover by remember { mutableDoubleStateOf(0.0) }

    var tradeFilter by remember {
        mutableStateOf("Все сделки")
    }

    var analysisSource by remember {
        mutableStateOf("TRADE_SOURCE_EXCHANGE")
    }

    val dark = Color(0xFF10151C)
    val panel = Color(0xFF1B2430)
    val green = Color(0xFF35D07F)
    val red = Color(0xFFFF647C)

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            background = dark,
            surface = panel
        )
    ) {

        Column(
            Modifier
                .fillMaxSize()
                .background(dark)
                .padding(16.dp)
        ) {

            if (!authenticated) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier.size(76.dp).background(Color(0xFF183D30), MaterialTheme.shapes.large),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("B", color = green, fontSize = 42.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("SBER BigTrades", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Авторизация через T-Invest API", color = Color.LightGray)
                    Spacer(Modifier.height(24.dp))
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("API-ключ T-Invest") },
                        singleLine = true,
                        visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { tokenVisible = !tokenVisible }) {
                        Text(if (tokenVisible) "Скрыть ключ" else "Показать ключ")
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            if (token.isBlank()) {
                                status = "Введите API-ключ T-Invest"
                            } else if (instrument.isBlank()) {
                                status = "Не указан инструмент"
                            } else {
                                prefs.edit()
                                    .putString("token", token.trim())
                                    .putString("instrument", instrument.trim())
                                    .putString("threshold", thresholdText)
                                    .apply()
                                trades = emptyList()
                                cvd = 0L
                                deltaRub = 0.0
                                buyTurnover = 0.0
                                sellTurnover = 0.0
                                running = true
                                status = "Подключение к T-Invest..."
                            }
                        },
                        enabled = !running,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("ВОЙТИ", fontWeight = FontWeight.Bold)
                    }
                    Text(status, color = Color.LightGray, modifier = Modifier.padding(top = 12.dp))
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "SBER BIG TRADES",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(onClick = {
                        running = false
                        (context as? ComponentActivity)?.finishAffinity()
                    }) {
                        Text("ВЫХОД", color = red, fontWeight = FontWeight.Bold)
                    }
                }

            Text(
                "Поток сделок · Delta · CVD",
                color = Color.LightGray
            )

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = instrument,
                onValueChange = { instrument = it },
                label = { Text("FIGI / instrumentId") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = thresholdText,
                onValueChange = {
                    thresholdText = it
                    threshold = it.toDoubleOrNull() ?: 1.0
                },
                label = { Text("Порог сделки, ₽") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {

                Button(
                    onClick = {
                        if (token.isBlank()) {
                            status = "Введите API-ключ T-Invest"
                        } else if (instrument.isBlank()) {
                            status = "Введите FIGI инструмента"
                        } else {
                            prefs.edit()
                                .putString("token", token)
                                .putString("instrument", instrument)
                                .putString("threshold", thresholdText)
                                .apply()

                            trades = emptyList()
                            cvd = 0L
                            deltaRub = 0.0
                            buyTurnover = 0.0
                            sellTurnover = 0.0

                            running = true
                            status = "Подключение WebSocket..."
                        }
                    },
                    enabled = !running
                ) {
                    Text("Подключить")
                }

                OutlinedButton(
                    onClick = {
                        running = false
                        status = "Остановка соединения..."
                    }
                ) {
                    Text("Остановить")
                }
            }

            Text(
                status,
                color = Color.LightGray,
                modifier = Modifier.padding(vertical = 8.dp)
            )
			Text("ЖУРНАЛ WebSocket (${messageLog.size})", color = Color(0xFFFFD166), fontWeight = FontWeight.Bold)

Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Журнал WebSocket SBER", messageLog.joinToString("\n\n---\n\n")))
        Toast.makeText(context, "Журнал скопирован", Toast.LENGTH_SHORT).show()
    }) { Text("Копировать журнал") }

    OutlinedButton(onClick = {
        messageLog = emptyList()
        debugMessage = "Журнал очищен"
    }) { Text("Очистить") }
}

LazyColumn(
    modifier = Modifier.fillMaxWidth().height(150.dp).background(panel).padding(8.dp)
) {
    items(messageLog.reversed()) { entry ->
        Text(entry.take(600) + if (entry.length > 600) "… (показ сокращён)" else "",
            color = Color(0xFFFFD166), fontSize = 10.sp)
        Divider(color = Color.DarkGray, modifier = Modifier.padding(vertical = 4.dp))
    }
}

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(panel)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {

                Column {
                    Text(
                        "Delta (сессия)",
                        color = Color.LightGray
                    )

                    Text(
                        String.format(
                            Locale.US,
                            "%+.0f ₽",
                            deltaRub
                        ),
                        color = if (deltaRub >= 0) green else red,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column {
                    Text(
                        "CVD (накоплено)",
                        color = Color.LightGray
                    )

                    Text(
                        String.format(
                            Locale.US,
                            "%+d шт",
                            cvd
                        ),
                        color = if (cvd >= 0) green else red,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                Modifier.fillMaxWidth().background(panel).padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Покупки EXCHANGE", color = Color.LightGray, fontSize = 12.sp)
                    Text(String.format(Locale.US, "%,.0f ₽", buyTurnover), color = green, fontWeight = FontWeight.Bold)
                }
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    Text("Продажи EXCHANGE", color = Color.LightGray, fontSize = 12.sp)
                    Text(String.format(Locale.US, "%,.0f ₽", sellTurnover), color = red, fontWeight = FontWeight.Bold)
                }
            }

            Text("Источник для анализа Delta / CVD / оборота", color = Color.White, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        analysisSource = "TRADE_SOURCE_EXCHANGE"
                        deltaRub = 0.0
                        cvd = 0L
                        buyTurnover = 0.0
                        sellTurnover = 0.0
                    },
                    enabled = analysisSource != "TRADE_SOURCE_EXCHANGE"
                ) { Text("EXCHANGE") }
                OutlinedButton(
                    onClick = {
                        analysisSource = "TRADE_SOURCE_DEALER"
                        deltaRub = 0.0
                        cvd = 0L
                        buyTurnover = 0.0
                        sellTurnover = 0.0
                    },
                    enabled = analysisSource != "TRADE_SOURCE_DEALER"
                ) { Text("DEALER") }
            }
            Text("Показатели накапливаются только по выбранному источнику. При смене источника расчёты обнуляются.", color = Color.LightGray, fontSize = 11.sp)

            Spacer(Modifier.height(10.dp))

            Text(
                "Крупные сделки от ${
                    String.format(Locale.US, "%.0f", threshold)
                } ₽",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { tradeFilter = "Все сделки" },
                    enabled = tradeFilter != "Все сделки"
                ) { Text("Все сделки") }
                OutlinedButton(
                    onClick = { tradeFilter = "Только биржевые" },
                    enabled = tradeFilter != "Только биржевые"
                ) { Text("Только биржевые") }
            }

            LazyColumn(
                Modifier.fillMaxSize()
            ) {

                items(
                    items = trades
                        .filter { it.amount >= threshold }
                        .filter { tradeFilter == "Все сделки" || it.source == analysisSource }
                        .sortedByDescending { it.time },
                    key = { it.id }
                ) { t ->

                    val multiplier =
                        if (threshold > 0) {
                            t.amount / threshold
                        } else {
                            0.0
                        }

                    val tradeBackground = when {
                        multiplier >= 5 -> Color(0xFF3A2525)
                        multiplier >= 2 -> Color(0xFF302C20)
                        else -> panel
                    }

                    val directionColor = when (t.direction) {
                        "BUY" -> green
                        "SELL" -> red
                        else -> Color.LightGray
                    }

                    val amountColor = when {
                        multiplier >= 5 -> Color(0xFFFF7979)
                        multiplier >= 2 -> Color(0xFFFFD166)
                        t.direction == "BUY" -> green
                        t.direction == "SELL" -> red
                        else -> Color.White
                    }

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .background(tradeBackground)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {

                        Column(
                            Modifier.weight(1f)
                        ) {

                            Text(
                                t.direction,
                                color = directionColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )

                            Text(
                                formatLocalTime(t.time),
                                color = Color.LightGray,
                                fontSize = 12.sp
                            )

                            Text(
                                t.source.removePrefix("TRADE_SOURCE_"),
                                color = if (t.source == "TRADE_SOURCE_EXCHANGE") green else Color(0xFFFFD166),
                                fontSize = 10.sp
                            )
                        }

                        Column(
                            horizontalAlignment =
                                androidx.compose.ui.Alignment.End
                        ) {

                            Text(
                                String.format(
                                    Locale.US,
                                    "%.2f ₽",
                                    t.price
                                ),
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )

                            Text(
                                String.format(
                                    Locale.US,
                                    "%,d акций",
                                    t.qty
                                ),
                                color = Color.LightGray
                            )

                            Text(
                                String.format(
                                    Locale.US,
                                    "%,.0f ₽",
                                    t.amount
                                ),
                                color = amountColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = when {
                                    multiplier >= 5 -> 18.sp
                                    multiplier >= 2 -> 16.sp
                                    else -> 14.sp
                                }
                            )
                        }
                    }
                }
            }
            }
        }
    }

    DisposableEffect(running, token, instrument) {

        var socket: WebSocket? = null

        if (running && token.isNotBlank() && instrument.isNotBlank()) {

            val seen = LinkedHashSet<String>()

            val request = Request.Builder()
                .url(WS_URL)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Web-Socket-Protocol", "json")
                .build()

            val listener = object : WebSocketListener() {

                override fun onOpen(
                    webSocket: WebSocket,
                    response: Response
                ) {

                    val subscribeRequest = JSONObject()
                        .put(
                            "subscribeTradesRequest",
                            JSONObject()
                                .put(
                                    "subscriptionAction",
                                    "SUBSCRIPTION_ACTION_SUBSCRIBE"
                                )
                                .put(
                                    "instruments",
                                    org.json.JSONArray()
                                        .put(
                                            JSONObject()
                                                .put(
                                                    "instrumentId",
                                                    instrument.trim()
                                                )
                                        )
                                )
                                .put(
                                    "tradeSource",
                                    "TRADE_SOURCE_ALL"
                                )
                                .put("withOpenInterest", false)
                        )
                        .put(
                            "pingSettings",
                            JSONObject().put("pingDelayMs", 30000)
                        )

                    webSocket.send(subscribeRequest.toString())

                    mainHandler.post {
                        status = "Соединение установлено · подписка отправлена"
                    }
                }

                override fun onMessage(
    webSocket: WebSocket,
    text: String
) {
    mainHandler.post {
        debugMessage = "Получено сообщение: $text"
        messageLog = (messageLog + text).takeLast(50)
    }

    try {

                        val root = JSONObject(text)

                        val tradeObject =
                            root.optJSONObject("trade")
                                ?: root.optJSONObject("result")
                                    ?.optJSONObject("trade")

                        if (tradeObject != null) {

                            val priceObject =
                                tradeObject.optJSONObject("price")
                                    ?: JSONObject()

                            val price = priceFromJson(priceObject)

                            val quantityLots =
                                tradeObject.optLong("quantity", 0L)

                            val quantityShares =
                                quantityLots * SBER_LOT_SIZE

                            val direction = when (
                                tradeObject.optString("direction")
                            ) {
                                "BUY",
                                "TRADE_DIRECTION_BUY" -> "BUY"

                                "SELL",
                                "TRADE_DIRECTION_SELL" -> "SELL"

                                else -> "?"
                            }

                            val timestamp =
                                tradeObject.optString("time", "")

                            val source =
                                tradeObject.optString("tradeSource", "TRADE_SOURCE_UNKNOWN")

                            val id =
                                "$timestamp-${priceObject}-${quantityLots}-$direction"

                            if (
                                price > 0 &&
                                quantityLots > 0 &&
                                seen.add(id)
                            ) {

                                if (seen.size > 10000) {
                                    val oldest = seen.first()
                                    seen.remove(oldest)
                                }

                                val amount =
                                    price * quantityShares

                                val trade = Trade(
                                    id = id,
                                    time = timestamp,
                                    direction = direction,
                                    price = price,
                                    qty = quantityShares,
                                    amount = amount,
                                    source = source
                                )

                                mainHandler.post {

                                    trades = (
                                        listOf(trade) + trades
                                    ).take(50)

                                    if (source == analysisSource &&
                                        (direction == "BUY" || direction == "SELL")
                                    ) {
                                        deltaRub += trade.signedAmount
                                        if (direction == "BUY") buyTurnover += trade.amount
                                        if (direction == "SELL") sellTurnover += trade.amount
                                        cvd += trade.signedQty
                                    }

                                    status =
                                        "LIVE · Получена сделка $direction"
                                }
                            }
                        }

                        val subscription =
                            root.optJSONObject("subscribeTradesResponse")
                                ?: root.optJSONObject("result")
                                    ?.optJSONObject("subscribeTradesResponse")

                        if (subscription != null) {

                            val subscriptions =
                                subscription.optJSONArray("tradeSubscriptions")

                            val subscriptionStatus =
                                subscriptions
                                    ?.optJSONObject(0)
                                    ?.optString("subscriptionStatus")
                                    ?: "Статус не указан"

                            mainHandler.post {
                                status = "Статус подписки: $subscriptionStatus"
                                if (subscriptionStatus == "SUBSCRIPTION_STATUS_SUCCESS") {
                                    authenticated = true
                                }
                            }
                        }

                        val error = root.optJSONObject("error")

                        if (error != null) {
                            mainHandler.post {
                                status =
                                    "Ошибка API: ${
                                        error.optString("message")
                                    }"
                            }
                        }

                    } catch (e: Exception) {

                        mainHandler.post {
                            status =
                                "Ошибка обработки данных: ${e.message}"
                        }
                    }
                }

                override fun onClosing(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String
                ) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String
                ) {
                    mainHandler.post {
                        status = "Соединение закрыто: $reason"
                    }
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?
                ) {

                    mainHandler.post {
                        status =
                            "Ошибка WebSocket: ${t.message ?: "нет соединения"}"
                        running = false
                    }
                }
            }

            socket = wsClient.newWebSocket(request, listener)
        }

        onDispose {
            socket?.close(1000, "Остановлено пользователем")
        }
    }
}
