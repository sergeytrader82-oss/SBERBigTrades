package ru.sberbigtrades

import android.os.Bundle
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import android.os.Build
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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


private data class InstrumentOption(
    val id: String,
    val figi: String,
    val ticker: String,
    val name: String,
    val kind: String,
    val classCode: String,
    val exchange: String,
    val realExchange: String,
    val otcFlag: Boolean
) {
    val displayName: String
        get() = "$ticker — $name"

    val exchangeGroup: String
        get() {
            val real = realExchange.uppercase(Locale.ROOT)
            val venue = exchange.uppercase(Locale.ROOT)
            val section = classCode.uppercase(Locale.ROOT)
            return when {
                real.contains("MOEX") -> "MOEX"
                real.contains("RTS") -> "SPBE"
                real.contains("OTC") -> "OTHER"
                venue.contains("MOEX") || venue.contains("FORTS") -> "MOEX"
                venue.contains("SPB") || venue.contains("SPBE") -> "SPBE"
                otcFlag -> "OTHER"
                section == "SPBRU" -> "SPBE"
                section.startsWith("TQ") || section == "CETS" ||
                    section == "SPBFUT" || section == "SPBOPT" -> "MOEX"
                else -> "OTHER"
            }
        }

    val sectionName: String
        get() = when (kind.lowercase(Locale.ROOT)) {
            "акция" -> "Акции"
            "фьючерс" -> "Фьючерсы"
            "облигация" -> "Облигации"
            "фонд etf" -> "Фонды"
            "валюта" -> "Валюты"
            "опцион" -> "Опционы"
            else -> "Прочее"
        }
}

private fun normalizeApiToken(value: String): String =
    value.filterNot { it.isWhitespace() }

private suspend fun loadAvailableInstruments(token: String): List<InstrumentOption> =
    withContext(Dispatchers.IO) {
        val safeToken = normalizeApiToken(token)
        val httpClient = OkHttpClient.Builder()
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        // Получаем все категории инструментов, доступные для торговли через API.
        // INSTRUMENT_STATUS_BASE возвращает базовый список доступных для API бумаг.
        val endpoints = listOf(
            "Shares" to "Акция",
            "Futures" to "Фьючерс",
            "Bonds" to "Облигация",
            "Etfs" to "Фонд ETF",
            "Currencies" to "Валюта",
            // T-Invest marks the Options list endpoint as deprecated,
            // but it remains available in the public API.
            "Options" to "Опцион"
        )
        val found = mutableListOf<InstrumentOption>()
        var successfulRequests = 0

        endpoints.forEach { (method, kind) ->
            val body = JSONObject()
                .put("instrumentStatus", "INSTRUMENT_STATUS_BASE")
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url("https://invest-public-api.tbank.ru/rest/tinkoff.public.invest.api.contract.v1.InstrumentsService/$method")
                .addHeader("Authorization", "Bearer $safeToken")
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("$method: HTTP ${response.code}")
                    }
                    successfulRequests++
                    val json = JSONObject(response.body?.string().orEmpty())
                    val array = json.optJSONArray("instruments") ?: org.json.JSONArray()
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        val uid = item.optString("uid").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        val figi = item.optString("figi").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        val id = uid.ifBlank { figi }
                        if (id.isBlank()) continue
                        found.add(
                            InstrumentOption(
                                id = id,
                                figi = figi,
                                ticker = item.optString("ticker").ifBlank { item.optString("classCode") },
                                name = item.optString("name").ifBlank { item.optString("ticker") },
                                kind = kind,
                                classCode = item.optString("classCode").takeIf { it != "null" }.orEmpty(),
                                exchange = item.optString("exchange").takeIf { it != "null" }.orEmpty(),
                                realExchange = item.optString("realExchange").takeIf { it != "null" }.orEmpty(),
                                otcFlag = item.optBoolean("otcFlag", false)
                            )
                        )
                    }
                }
            } catch (error: Exception) {
                // The options-list endpoint is deprecated; its failure must not
                // prevent loading shares, futures, bonds, funds, and currencies.
                if (method != "Options") throw error
            }
        }

        if (successfulRequests == 0) throw IOException("Не удалось получить список инструментов")
        found.distinctBy { it.id }
            .sortedWith(compareBy<InstrumentOption> { it.kind }.thenBy { it.ticker })
    }


@Composable
private fun InstrumentPickerDialog(
    instruments: List<InstrumentOption>,
    loading: Boolean,
    error: String,
    selectedInstrumentId: String,
    onDismiss: () -> Unit,
    onSelect: (InstrumentOption) -> Unit
) {
    var selectedExchange by remember { mutableStateOf<String?>(null) }
    var selectedSection by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    val exchangeNames = mapOf(
        "MOEX" to "Московская биржа",
        "SPBE" to "Санкт-Петербургская биржа",
        "OTHER" to "Другие площадки и OTC"
    )
    val exchangeOrder = listOf("MOEX", "SPBE", "OTHER")
    val exchangeGroups = instruments.groupBy { it.exchangeGroup }
    // Показываем все три площадки даже тогда, когда в одной из них пока нет бумаг.
    val availableExchanges = exchangeOrder
    val sectionOrder = listOf("Акции", "Фьючерсы", "Облигации", "Фонды", "Валюты", "Опционы")
    val sections = selectedExchange?.let { exchange ->
        val grouped = instruments.filter { it.exchangeGroup == exchange }
            .groupBy { it.sectionName }
        sectionOrder.associateWith { grouped[it].orEmpty() }
    }.orEmpty()
    val visibleInstruments = instruments.filter { option ->
        option.exchangeGroup == selectedExchange &&
            option.sectionName == selectedSection &&
            (searchQuery.isBlank() ||
                option.ticker.contains(searchQuery.trim(), ignoreCase = true) ||
                option.name.contains(searchQuery.trim(), ignoreCase = true))
    }.sortedWith(compareBy<InstrumentOption> { it.ticker }.thenBy { it.name })

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            shape = MaterialTheme.shapes.large,
            color = Color(0xFF151E28)
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "ВЫБОР ИНСТРУМЕНТА",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            when {
                                selectedExchange == null -> "1. Выберите биржу"
                                selectedSection == null ->
                                    "2. ${exchangeNames[selectedExchange] ?: selectedExchange} · выберите категорию"
                                else ->
                                    "3. ${selectedExchange} / ${selectedSection}"
                            },
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("ЗАКРЫТЬ", color = Color(0xFF38BDF8), fontSize = 11.sp)
                    }
                }

                if (selectedExchange != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start
                    ) {
                        TextButton(
                            onClick = {
                                if (selectedSection != null) {
                                    selectedSection = null
                                    searchQuery = ""
                                } else {
                                    selectedExchange = null
                                }
                            }
                        ) {
                            Text("‹ НАЗАД", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                        }
                    }
                }

                when {
                    loading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Color(0xFF35D07F))
                        }
                    }
                    instruments.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                error.ifBlank { "Список инструментов пуст" },
                                color = Color.LightGray
                            )
                        }
                    }
                    selectedExchange == null -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(availableExchanges) { exchange ->
                                val count = exchangeGroups[exchange]?.size ?: 0
                                Card(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selectedExchange = exchange
                                    },
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202C39))
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(exchange, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                            Text(exchangeNames[exchange] ?: exchange, color = Color.LightGray, fontSize = 12.sp)
                                        }
                                        Text("$count инструментов  ›", color = Color(0xFF35D07F), fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                    selectedSection == null -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(sections.keys.toList()) { section ->
                                val count = sections[section]?.size ?: 0
                                Card(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selectedSection = section
                                        searchQuery = ""
                                    },
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202C39))
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(section, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                            Text("Категория инструмента", color = Color.LightGray, fontSize = 11.sp)
                                        }
                                        Text("$count  ›", color = Color(0xFF35D07F), fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Поиск по тикеру или названию") },
                            leadingIcon = { Text("⌕", color = Color.LightGray, fontSize = 20.sp) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    TextButton(onClick = { searchQuery = "" }) { Text("СБРОСИТЬ") }
                                }
                            }
                        )
                        Text(
                            "Найдено: ${visibleInstruments.size}",
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(visibleInstruments, key = { it.id }) { option ->
                                val isSelected = option.id == selectedInstrumentId
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelect(option) }
                                        .background(
                                            if (isSelected) Color(0xFF263D35) else Color(0xFF202C39),
                                            MaterialTheme.shapes.medium
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(option.displayName, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                        Text(
                                            option.kind + if (option.figi.isNotBlank()) " · ${option.figi}" else "",
                                            color = Color.LightGray,
                                            fontSize = 10.sp
                                        )
                                    }
                                    if (isSelected) {
                                        Text("ВЫБРАН", color = Color(0xFF35D07F), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            if (visibleInstruments.isEmpty()) {
                                item {
                                    Text(
                                        "В этой категории нет доступных инструментов или совпадений по запросу",
                                        color = Color.LightGray,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val SBER_LOT_SIZE = 10L

@Composable
private fun KeyRoundIcon(
    modifier: Modifier = Modifier,
    color: Color = Color(0xFFF5C451)
) {
    Canvas(modifier = modifier.size(28.dp)) {
        val strokeWidth = 3.2.dp.toPx()
        val head = Offset(size.width * 0.32f, size.height * 0.32f)
        val radius = size.minDimension * 0.20f
        drawCircle(color, radius, head, style = Stroke(width = strokeWidth))
        drawLine(
            color,
            Offset(head.x + radius * 0.72f, head.y + radius * 0.72f),
            Offset(size.width * 0.82f, size.height * 0.82f),
            strokeWidth,
            cap = StrokeCap.Round
        )
        drawLine(
            color,
            Offset(size.width * 0.66f, size.height * 0.66f),
            Offset(size.width * 0.57f, size.height * 0.76f),
            strokeWidth,
            cap = StrokeCap.Round
        )
        drawLine(
            color,
            Offset(size.width * 0.76f, size.height * 0.76f),
            Offset(size.width * 0.67f, size.height * 0.86f),
            strokeWidth,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun BigTradesIcon(
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF35D07F)
) {
    Canvas(modifier = modifier.size(28.dp)) {
        val w = 2.8.dp.toPx()
        val left = size.width * 0.16f
        val bottom = size.height * 0.82f
        drawLine(color, Offset(left, bottom), Offset(size.width * 0.86f, bottom), w, cap = StrokeCap.Round)
        drawLine(color, Offset(left, bottom), Offset(left, size.height * 0.16f), w, cap = StrokeCap.Round)
        val bars = listOf(0.30f to 0.55f, 0.49f to 0.38f, 0.68f to 0.22f)
        bars.forEach { (x, y) ->
            drawLine(color, Offset(size.width * x, bottom), Offset(size.width * x, size.height * y), w * 1.8f, cap = StrokeCap.Round)
        }
        drawLine(color, Offset(size.width * 0.25f, size.height * 0.48f), Offset(size.width * 0.48f, size.height * 0.34f), w, cap = StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.48f, size.height * 0.34f), Offset(size.width * 0.70f, size.height * 0.18f), w, cap = StrokeCap.Round)
    }
}

@Composable
private fun JournalIcon(
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF38BDF8)
) {
    Canvas(modifier = modifier.size(28.dp)) {
        val strokeWidth = 2.6.dp.toPx()
        val left = size.width * 0.20f
        val right = size.width * 0.80f
        val top = size.height * 0.16f
        val bottom = size.height * 0.84f
        drawRoundRect(
            color = color,
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(right - left, bottom - top),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
            style = Stroke(width = strokeWidth)
        )
        listOf(0.38f, 0.52f, 0.66f).forEach { y ->
            drawLine(
                color,
                Offset(size.width * 0.34f, size.height * y),
                Offset(size.width * 0.68f, size.height * y),
                strokeWidth,
                cap = StrokeCap.Round
            )
        }
    }
}

private const val WS_URL =
    "wss://invest-public-api.tbank.ru/ws/tinkoff.public.invest.api.contract.v1.MarketDataStreamService/MarketDataServerSideStream"

private val wsClient = OkHttpClient.Builder()
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .build()

private val mainHandler = Handler(Looper.getMainLooper())

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticLogger.install(this)
        DiagnosticLogger.log(this, "APP", "Activity onCreate; savedState=" + (savedInstanceState != null))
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
        Image(
            painter = painterResource(id = R.mipmap.ic_launcher_foreground),
            contentDescription = "Логотип BigTrades",
            modifier = Modifier.size(112.dp)
        )
        Spacer(Modifier.height(20.dp))
        Text("BigTrades", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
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

    var authenticated by remember { mutableStateOf(prefs.getBoolean("authenticated", false)) }
    var tokenVisible by remember { mutableStateOf(false) }

    var token by remember {
        mutableStateOf(normalizeApiToken(prefs.getString("token", "").orEmpty()))
    }

    var instrument by remember {
        mutableStateOf(
            prefs.getString("instrument", "BBG004730N88")
                ?: "BBG004730N88"
        )
    }

    var instrumentOptions by remember { mutableStateOf(listOf<InstrumentOption>()) }
    var instrumentsLoading by remember { mutableStateOf(false) }
    var instrumentMenuExpanded by remember { mutableStateOf(false) }
    var instrumentsError by remember { mutableStateOf("") }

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
            "Подключение управляется через окно входа"
        )
    }
	var debugMessage by remember {
    mutableStateOf("Ожидание сообщений сервера...")
}

    var messageLog by remember { mutableStateOf(listOf<String>()) }
    var showJournal by remember { mutableStateOf(false) }
    var showErrorLog by remember { mutableStateOf(false) }
    var showBigTrades by remember { mutableStateOf(false) }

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
        mutableStateOf(
            prefs.getString("analysisSource", "TRADE_SOURCE_EXCHANGE")
                ?: "TRADE_SOURCE_EXCHANGE"
        )
    }

    val dark = Color(0xFF10151C)
    val panel = Color(0xFF1B2430)
    val green = Color(0xFF35D07F)
    val red = Color(0xFFFF647C)

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                intent.getStringExtra(MarketDataService.EXTRA_STATUS)?.let {
                    status = it
                    if (it.startsWith("Ошибка") || it.startsWith("Соединение закрыто")) running = false
                    else if (it.startsWith("Повторное подключение") || it.startsWith("Соединение установлено")) running = true
                }
                intent.getStringExtra(MarketDataService.EXTRA_LOG)?.let { rawLog ->
                    messageLog = (messageLog + rawLog).takeLast(50)
                    debugMessage = "Получено сообщение: $rawLog"
                }
                if (intent.getBooleanExtra(MarketDataService.EXTRA_AUTHENTICATED, false)) {
                    authenticated = true
                    running = true
                }
                if (intent.hasExtra(MarketDataService.EXTRA_DELTA)) {
                    deltaRub = intent.getDoubleExtra(MarketDataService.EXTRA_DELTA, deltaRub)
                    cvd = intent.getLongExtra(MarketDataService.EXTRA_CVD, cvd)
                }
                intent.getStringExtra(MarketDataService.EXTRA_TRADE)?.let { raw ->
                    try {
                        val obj = JSONObject(raw)
                        val trade = Trade(
                            id = obj.optString("id"),
                            time = obj.optString("time"),
                            direction = obj.optString("direction"),
                            price = obj.optDouble("price"),
                            qty = obj.optLong("qty"),
                            amount = obj.optDouble("amount"),
                            source = obj.optString("source")
                        )
                        trades = (listOf(trade) + trades).take(50)
                        if (trade.source == analysisSource) {
                            if (trade.direction == "BUY") buyTurnover += trade.amount
                            if (trade.direction == "SELL") sellTurnover += trade.amount
                        }
                    } catch (_: Exception) { }
                }
            }
        }
        val filter = IntentFilter(MarketDataService.ACTION_UPDATE)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose { context.unregisterReceiver(receiver) }
    }

    // Восстанавливаем сохранённую сессию после перезапуска процесса приложения.
    // Секрет не выводится в журнал и не передаётся в диагностические сообщения.
    LaunchedEffect(Unit) {
        val savedToken = normalizeApiToken(prefs.getString("token", "").orEmpty())
        if (savedToken.isNotBlank()) {
            token = savedToken
            if (savedToken != prefs.getString("token", "").orEmpty()) {
                prefs.edit().putString("token", savedToken).apply()
            }
            running = true
            status = "Восстановление соединения с T-Invest…"
            val serviceIntent = Intent(context, MarketDataService::class.java)
                .setAction(MarketDataService.ACTION_START)
            ContextCompat.startForegroundService(context, serviceIntent)
        } else {
            authenticated = false
            running = false
        }
    }

    // Подстраховка перехода на главный экран: если успешный broadcast
    // от сервиса не дошёл до Activity, читаем сохранённый результат авторизации.
    LaunchedEffect(running, authenticated) {
        while (running && !authenticated) {
            if (prefs.getBoolean("authenticated", false)) {
                authenticated = true
                break
            }
            delay(300)
        }
    }

    LaunchedEffect(authenticated, token) {
        if (authenticated && token.isNotBlank()) {
            instrumentsLoading = true
            instrumentsError = ""
            try {
                instrumentOptions = loadAvailableInstruments(token)
                if (instrumentOptions.isEmpty()) {
                    instrumentsError = "По этому API-ключу акции и фьючерсы не найдены"
                }
            } catch (e: Exception) {
                instrumentsError = "Не удалось загрузить инструменты: ${e.message ?: "ошибка API"}"
            } finally {
                instrumentsLoading = false
            }
        }
    }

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

            if (!authenticated && !running) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                    Image(
                        painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                        contentDescription = "Логотип BigTrades",
                        modifier = Modifier.size(100.dp)
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("BigTrades", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Введите новый API-ключ T-Invest", color = Color.LightGray)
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
                            val cleanToken = normalizeApiToken(token)
                            if (cleanToken.isBlank()) {
                                status = "Введите API-ключ T-Invest"
                            } else if (instrument.isBlank()) {
                                status = "Не указан инструмент"
                            } else {
                                token = cleanToken
                                DiagnosticLogger.log(context, "AUTH", "Login attempt; token saved (redacted)")
                                prefs.edit()
                                    .putString("token", cleanToken)
                                    .putString("instrument", instrument.trim())
                                    .putString("threshold", thresholdText)
                                    .putBoolean("authenticated", false)
                                    .apply()
                                trades = emptyList()
                                cvd = 0L
                                deltaRub = 0.0
                                buyTurnover = 0.0
                                sellTurnover = 0.0
                                running = true
                                status = "Подключение к T-Invest..."
                                val serviceIntent = Intent(context, MarketDataService::class.java).setAction(MarketDataService.ACTION_START)
                                ContextCompat.startForegroundService(context, serviceIntent)
                            }
                        },
                        enabled = !running,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("ВОЙТИ", fontWeight = FontWeight.Bold)
                    }
                    Text(status, color = Color.LightGray, modifier = Modifier.padding(top = 12.dp))
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 126.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "by.Sergio",
                            color = Color.LightGray,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.height(18.dp))
                        Text(
                            "ver.1.0",
                            color = Color.Gray,
                            fontSize = 11.sp
                        )
                    }
                }
            } else if (!authenticated) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Image(
                        painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                        contentDescription = "Логотип BigTrades",
                        modifier = Modifier.size(100.dp)
                    )
                    Spacer(Modifier.height(18.dp))
                    Text("BigTrades", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(12.dp))
                    CircularProgressIndicator(color = Color(0xFF35D07F))
                    Spacer(Modifier.height(18.dp))
                    Text("ПОДКЛЮЧЕНИЕ К T-INVEST", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(status, color = Color.LightGray, modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(onClick = {
                        context.startService(Intent(context, MarketDataService::class.java).setAction(MarketDataService.ACTION_STOP))
                        running = false
                        authenticated = false
                        status = "Введите или проверьте API-ключ T-Invest"
                    }) {
                        Text("ИЗМЕНИТЬ API-КЛЮЧ")
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(panel)
                        .padding(vertical = 1.dp)
                ) {
                    Text(
                        "BIG TRADES",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall.copy(lineHeight = 24.sp),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center)
                    )
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                DiagnosticLogger.log(context, "AUTH", "User pressed key/logout icon; token cleared")
                                context.startService(
                                    Intent(context, MarketDataService::class.java)
                                        .setAction(MarketDataService.ACTION_STOP)
                                )
                                prefs.edit()
                                    .putBoolean("authenticated", false)
                                    .remove("token")
                                    .apply()
                                token = ""
                                tokenVisible = false
                                authenticated = false
                                running = false
                                status = "Введите новый API-ключ T-Invest"
                            }
                        ) {
                            KeyRoundIcon()
                        }
                        TextButton(onClick = {
                            running = false
                            context.startService(Intent(context, MarketDataService::class.java).setAction(MarketDataService.ACTION_STOP))
                            (context as? ComponentActivity)?.finishAffinity()
                        }) {
                            Text("ВЫХОД", color = red, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (showErrorLog) {
                    ErrorLogScreen(
                        logText = DiagnosticLogger.read(context),
                        onBack = { showErrorLog = false },
                        onCopy = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("BigTrades error log", DiagnosticLogger.read(context)))
                            Toast.makeText(context, "Журнал ошибок скопирован", Toast.LENGTH_SHORT).show()
                        },
                        onClear = { DiagnosticLogger.clear(context); Toast.makeText(context, "Файл журнала очищен", Toast.LENGTH_SHORT).show() },
                        onShare = {
                            try {
                                val file = DiagnosticLogger.file(context)
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".diagnostics", file)
                                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                context.startActivity(Intent.createChooser(share, "Отправить журнал ошибок"))
                            } catch (e: Exception) { DiagnosticLogger.log(context, "FILE", "Share failed: " + e.javaClass.simpleName + ": " + e.message) }
                        }
                    )
                } else if (showJournal) {
                    JournalScreen(
                        status = status,
                        running = running,
                        messageLog = messageLog,
                        panel = panel,
                        onBack = { showJournal = false },
                        onCopy = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(
                                    "Журнал WebSocket BigTrades",
                                    messageLog.joinToString("\n\n---\n\n")
                                )
                            )
                            Toast.makeText(context, "Журнал скопирован", Toast.LENGTH_SHORT).show()
                        },
                        onClear = {
                            messageLog = emptyList()
                            debugMessage = "Журнал очищен"
                        }
                    )
                } else if (showBigTrades) {
                    BigTradesScreen(
                        trades = trades,
                        threshold = threshold,
                        deltaRub = deltaRub,
                        cvd = cvd,
                        buyTurnover = buyTurnover,
                        sellTurnover = sellTurnover,
                        analysisSource = analysisSource,
                        onBack = { showBigTrades = false }
                    )
                } else {
            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(modifier = Modifier.weight(1.75f)) {
                    val selectedInstrument = instrumentOptions.firstOrNull {
                        it.id == instrument || it.figi == instrument
                    }
                    OutlinedTextField(
                        value = selectedInstrument?.displayName ?: instrument,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Инструмент", fontSize = 11.sp) },
                        trailingIcon = {
                            Text(
                                if (instrumentMenuExpanded) "▲" else "▼",
                                color = Color.LightGray,
                                fontSize = 11.sp
                            )
                        },
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp)
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clickable { instrumentMenuExpanded = true }
                    )
                }

                if (instrumentMenuExpanded) {
                    InstrumentPickerDialog(
                        instruments = instrumentOptions,
                        loading = instrumentsLoading,
                        error = instrumentsError,
                        selectedInstrumentId = instrument,
                        onDismiss = { instrumentMenuExpanded = false },
                        onSelect = { option ->
                            instrumentMenuExpanded = false
                            if (instrument != option.id) {
                                instrument = option.id
                                prefs.edit().putString("instrument", option.id).apply()
                                trades = emptyList()
                                cvd = 0L
                                deltaRub = 0.0
                                buyTurnover = 0.0
                                sellTurnover = 0.0
                                if (running) {
                                    status = "Переключение на ${option.ticker}…"
                                    context.startService(
                                        Intent(context, MarketDataService::class.java)
                                            .setAction(MarketDataService.ACTION_RESTART)
                                    )
                                } else {
                                    status = "Выбран инструмент ${option.ticker}"
                                }
                            }
                        }
                    )
                }

                OutlinedTextField(
                    value = thresholdText,
                    onValueChange = {
                        thresholdText = it
                        threshold = it.toDoubleOrNull() ?: 1.0
                    },
                    label = { Text("Порог, ₽", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(0.90f)
                        .height(58.dp)
                )
            }

            Spacer(Modifier.height(8.dp))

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
                        prefs.edit().putString("analysisSource", analysisSource).apply()
                        context.startService(Intent(context, MarketDataService::class.java).setAction(MarketDataService.ACTION_RESET_ANALYSIS))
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
                        prefs.edit().putString("analysisSource", analysisSource).apply()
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

            // Список формируется в порядке от новых сделок к старым.
            // При появлении новой верхней записи автоматически возвращаемся к началу.
            val visibleTrades = trades
                .filter { it.amount >= threshold }
                .filter { tradeFilter == "Все сделки" || it.source == analysisSource }
                .sortedByDescending { it.time }
            val tradesListState = rememberLazyListState()

            LaunchedEffect(visibleTrades.firstOrNull()?.id) {
                if (visibleTrades.isNotEmpty()) {
                    tradesListState.animateScrollToItem(0)
                }
            }

            LazyColumn(
                state = tradesListState,
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(
                    items = visibleTrades,
                    key = { index, trade -> "${trade.id}-$index" }
                ) { _, t ->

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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(panel)
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { showBigTrades = true }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BigTradesIcon()
                    Text(
                        "КРУПНЫЕ СДЕЛКИ LIVE",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column(
                    modifier = Modifier.weight(1f).clickable { showJournal = true }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    JournalIcon()
                    Text("ЖУРНАЛ WebSocket", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Column(
                    modifier = Modifier.weight(1f).clickable { showErrorLog = true }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("⚠", color = Color(0xFFFF647C), fontSize = 28.sp)
                    Text("ЖУРНАЛ ОШИБОК", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
                }
            }
        }
    }

@Composable
private fun BigTradesScreen(
    trades: List<Trade>,
    threshold: Double,
    deltaRub: Double,
    cvd: Long,
    buyTurnover: Double,
    sellTurnover: Double,
    analysisSource: String,
    onBack: () -> Unit
) {
    val green = Color(0xFF35D07F)
    val red = Color(0xFFFF647C)
    val panel = Color(0xFF1B2430)
    var filter by remember { mutableStateOf("Все сделки") }
    val visibleTrades = trades.filter { it.amount >= threshold }
        .filter { filter == "Все сделки" || it.source == analysisSource }
        .sortedByDescending { it.time }
    val listState = rememberLazyListState()
    LaunchedEffect(visibleTrades.firstOrNull()?.id) {
        if (visibleTrades.isNotEmpty()) listState.animateScrollToItem(0)
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("КРУПНЫЕ СДЕЛКИ · LIVE", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            TextButton(onClick = onBack) { Text("НАЗАД", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).background(panel).padding(12.dp)) {
                Text("DELTA", color = Color.LightGray, fontSize = 11.sp)
                Text(String.format(Locale.US, "%+,.0f ₽", deltaRub), color = if (deltaRub >= 0) green else red, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Column(Modifier.weight(1f).background(panel).padding(12.dp)) {
                Text("CVD", color = Color.LightGray, fontSize = 11.sp)
                Text(String.format(Locale.US, "%+,d шт", cvd), color = if (cvd >= 0) green else red, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        }
        Row(Modifier.fillMaxWidth().background(panel).padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("ПОКУПКИ", color = Color.LightGray, fontSize = 11.sp)
                Text(String.format(Locale.US, "%,.0f ₽", buyTurnover), color = green, fontWeight = FontWeight.Bold)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("ПРОДАЖИ", color = Color.LightGray, fontSize = 11.sp)
                Text(String.format(Locale.US, "%,.0f ₽", sellTurnover), color = red, fontWeight = FontWeight.Bold)
            }
        }
        Text("Последняя крупная сделка", color = Color.White, fontWeight = FontWeight.Bold)
        val latest = visibleTrades.firstOrNull()
        Column(Modifier.fillMaxWidth().background(panel).padding(12.dp)) {
            if (latest == null) {
                Text("Ожидание сделок от " + String.format(Locale.US, "%,.0f", threshold) + " ₽", color = Color.LightGray)
            } else {
                Text(latest.direction + " · " + String.format(Locale.US, "%,.0f ₽", latest.amount), color = if (latest.direction == "BUY") green else red, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(String.format(Locale.US, "%.2f ₽", latest.price) + " · " + String.format(Locale.US, "%,d акций", latest.qty), color = Color.White)
                Text(formatLocalTime(latest.time) + " · " + latest.source.removePrefix("TRADE_SOURCE_"), color = Color.LightGray, fontSize = 11.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("ЛЕНТА · " + visibleTrades.size + " ИЗ 50", color = Color(0xFFFFD166), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { filter = "Все сделки" }, enabled = filter != "Все сделки") { Text("ВСЕ") }
                TextButton(onClick = { filter = "Только биржевые" }, enabled = filter != "Только биржевые") { Text(analysisSource.removePrefix("TRADE_SOURCE_")) }
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0B1118)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (visibleTrades.isEmpty()) {
                item { Text("Крупных сделок пока нет. Новые сделки появятся здесь автоматически.", color = Color.Gray, fontSize = 13.sp) }
            }
            itemsIndexed(visibleTrades, key = { index, trade -> "${trade.id}-$index" }) { _, trade ->
                val isBuy = trade.direction == "BUY"
                Row(Modifier.fillMaxWidth().background(panel).padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(trade.direction, color = if (isBuy) green else red, fontWeight = FontWeight.Bold)
                        Text(formatLocalTime(trade.time), color = Color.LightGray, fontSize = 11.sp)
                        Text(trade.source.removePrefix("TRADE_SOURCE_"), color = Color.LightGray, fontSize = 10.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(String.format(Locale.US, "%.2f ₽", trade.price), color = Color.White)
                        Text(String.format(Locale.US, "%,d шт", trade.qty), color = Color.LightGray, fontSize = 12.sp)
                        Text(String.format(Locale.US, "%,.0f ₽", trade.amount), color = if (isBuy) green else red, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth().padding(bottom = 29.dp)) { Text("НАЗАД В ГЛАВНОЕ МЕНЮ", fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun JournalScreen(
    status: String,
    running: Boolean,
    messageLog: List<String>,
    panel: Color,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    val green = Color(0xFF35D07F)
    val red = Color(0xFFFF647C)
    val isError = status.startsWith("Ошибка") || status.startsWith("Соединение закрыто")
    val isSubscribed = status.contains("SUBSCRIPTION_STATUS_SUCCESS")
    val statusLabel = when {
        isError -> "ОШИБКА СОЕДИНЕНИЯ"
        isSubscribed && running -> "ПОДПИСКА АКТИВНА"
        running -> "ПОДКЛЮЧЕНИЕ / ОЖИДАНИЕ ПОДПИСКИ"
        else -> "НЕ ПОДКЛЮЧЕНО"
    }
    val statusColor = if (isError) red else if (isSubscribed && running) green else Color(0xFFFFD166)

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "ЖУРНАЛ WebSocket",
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Column(
            modifier = Modifier.fillMaxWidth().background(panel).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("СТАТУС ПОДПИСКИ", color = Color.LightGray, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(statusLabel, color = statusColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(status, color = Color.LightGray, fontSize = 12.sp)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = onCopy, modifier = Modifier.weight(1f)) {
                Text("КОПИРОВАТЬ ЖУРНАЛ", fontSize = 11.sp)
            }
            OutlinedButton(onClick = onClear, modifier = Modifier.weight(0.65f)) {
                Text("ОЧИСТИТЬ", fontSize = 11.sp)
            }
        }

        Text(
            "СООБЩЕНИЯ СЕРВЕРА · ${messageLog.size}",
            color = Color(0xFFFFD166),
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF0B1118))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (messageLog.isEmpty()) {
                item {
                    Text(
                        "Журнал пуст. Сообщения WebSocket появятся здесь после подключения.",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }
            }
            items(messageLog.indices.toList().reversed()) { index ->
                Text(
                    messageLog[index],
                    color = Color(0xFFFFD166),
                    fontSize = 11.sp
                )
                Divider(color = Color.DarkGray)
            }
        }

        Button(
            onClick = onBack,
            modifier = Modifier.fillMaxWidth().padding(bottom = 29.dp)
        ) {
            Text("НАЗАД В ГЛАВНОЕ МЕНЮ", fontWeight = FontWeight.Bold)
        }
    }
}


@Composable
private fun ErrorLogScreen(
    logText: String,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onShare: () -> Unit
) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("ЖУРНАЛ ОШИБОК", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onCopy, modifier = Modifier.weight(1f)) { Text("КОПИРОВАТЬ", fontSize = 10.sp) }
            OutlinedButton(onClick = onShare, modifier = Modifier.weight(1f)) { Text("ПОДЕЛИТЬСЯ", fontSize = 10.sp) }
            OutlinedButton(onClick = onClear, modifier = Modifier.weight(0.8f)) { Text("ОЧИСТИТЬ", fontSize = 10.sp) }
        }
        Text("Файл хранится внутри приложения. API-ключи в журнал не записываются.", color = Color.LightGray, fontSize = 11.sp)
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0B1118)).padding(10.dp)) {
            if (logText.isBlank()) Text("Журнал пока пуст. События диагностики будут записываться автоматически.", color = Color.Gray)
            else Text(logText, color = Color(0xFFFFD166), fontSize = 11.sp, modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()))
        }
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth().padding(bottom = 29.dp)) { Text("НАЗАД В ГЛАВНОЕ МЕНЮ", fontWeight = FontWeight.Bold) }
    }
}
