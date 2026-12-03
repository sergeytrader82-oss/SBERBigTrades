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
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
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



private fun officialCompanyLogoUrl(ticker: String): String? {
    val domain = when (ticker.uppercase(Locale.ROOT)) {
        "SBER" -> "sberbank.ru"
        "LKOH" -> "lukoil.ru"
        "GAZP" -> "gazprom.ru"
        "YDEX" -> "yandex.ru"
        "GMKN" -> "nornickel.com"
        "TATN" -> "tatneft.ru"
        "NVTK" -> "novatek.ru"
        "OZON" -> "ozon.ru"
        "VTBR" -> "vtb.ru"
        "T" -> "tbank.ru"
        "X5" -> "x5.ru"
        "ROSN" -> "rosneft.ru"
        "PLZL" -> "polyus.com"
        "SNGS" -> "surgutneftegas.ru"
        "MOEX" -> "moex.com"
        else -> null
    } ?: return null

    return "https://www.google.com/s2/favicons?domain_url=https://$domain&sz=128"
}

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
    val favorites = listOf(
        "SBER" to "Сбер",
        "LKOH" to "Лукойл",
        "GAZP" to "Газпром",
        "YDEX" to "Яндекс",
        "GMKN" to "Норникель",
        "TATN" to "Татнефть",
        "NVTK" to "Новатэк",
        "OZON" to "Озон",
        "VTBR" to "ВТБ",
        "T" to "Т-Технологии",
        "X5" to "X5 Group",
        "ROSN" to "Роснефть",
        "PLZL" to "Полюс",
        "SNGS" to "Сургутнефтегаз",
        "MOEX" to "Московская биржа"
    )
    val favoriteOptions = favorites.map { (ticker, companyName) ->
        val option = instruments.firstOrNull {
            it.ticker.equals(ticker, ignoreCase = true) &&
                it.kind.equals("Акция", ignoreCase = true)
        } ?: instruments.firstOrNull {
            it.ticker.equals(ticker, ignoreCase = true)
        }
        Triple(ticker, companyName, option)
    }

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
                            "ИЗБРАННЫЕ АКЦИИ",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            "Выберите компанию — сделки загрузятся автоматически",
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("ЗАКРЫТЬ", color = Color(0xFF38BDF8), fontSize = 11.sp)
                    }
                }

                if (loading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF35D07F)
                    )
                }
                if (error.isNotBlank() && instruments.isEmpty() && !loading) {
                    Text(error, color = Color(0xFFFF8A80), fontSize = 12.sp)
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(favoriteOptions, key = { it.first }) { (ticker, companyName, option) ->
                        val isSelected = option?.id == selectedInstrumentId
                        val available = option != null
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (available) Modifier.clickable { onSelect(option!!) }
                                    else Modifier
                                ),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) Color(0xFF263D35) else Color(0xFF202C39)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        companyName,
                                        color = if (available) Color.White else Color.Gray,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        ticker,
                                        color = if (available) Color(0xFF35D07F) else Color.Gray,
                                        fontSize = 11.sp
                                    )
                                }
                                when {
                                    isSelected -> Text(
                                        "ВЫБРАН",
                                        color = Color(0xFF35D07F),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    !available -> Text(
                                        "НЕДОСТУПЕН",
                                        color = Color.Gray,
                                        fontSize = 10.sp
                                    )
                                    else -> Text("›", color = Color(0xFF38BDF8), fontSize = 22.sp)
                                }
                            }
                        }
                    }
                }
                Text(
                    "Нажмите на компанию, чтобы сразу переключить поток сделок",
                    color = Color.LightGray,
                    fontSize = 10.sp
                )
            }
        }
    }
}


private data class ExchangeScheduleStatus(
    val venueName: String,
    val state: String,
    val sessionName: String,
    val countdownLabel: String,
    val countdown: String
)

private fun formatCountdown(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val hours = safe / 3600
    val minutes = (safe % 3600) / 60
    val remainingSeconds = safe % 60
    return if (hours > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, remainingSeconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, remainingSeconds)
    }
}

private fun exchangeScheduleStatus(exchangeGroup: String, nowMillis: Long): ExchangeScheduleStatus {
    val venue = exchangeGroup.uppercase(Locale.ROOT)
    if (venue != "MOEX" && venue != "SPBE") {
        return ExchangeScheduleStatus(
            venueName = if (venue == "OTHER") "Другая площадка" else venue,
            state = "Расписание площадки не определено",
            sessionName = "",
            countdownLabel = "",
            countdown = ""
        )
    }

    val zone = ZoneId.of("Europe/Moscow")
    val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
    val localTime = now.toLocalTime()
    val weekday = now.dayOfWeek.value in 1..5
    val morningStart = if (venue == "MOEX") java.time.LocalTime.of(6, 50) else java.time.LocalTime.of(7, 0)
    val mainStart = java.time.LocalTime.of(9, 0)
    val eveningStart = java.time.LocalTime.of(19, 0)
    val eveningEnd = java.time.LocalTime.of(23, 50)

    fun nextWeekdayStart(from: java.time.ZonedDateTime): java.time.ZonedDateTime {
        var date = from.toLocalDate().plusDays(1)
        while (date.dayOfWeek.value !in 1..5) date = date.plusDays(1)
        return date.atTime(morningStart).atZone(zone)
    }

    val morningEnd = mainStart
    val mainEnd = eveningStart

    val currentSession = when {
        weekday && !localTime.isBefore(morningStart) && localTime.isBefore(morningEnd) ->
            Triple("Биржа открыта", "Утренняя дополнительная сессия", now.toLocalDate().atTime(morningEnd).atZone(zone))
        weekday && !localTime.isBefore(mainStart) && localTime.isBefore(mainEnd) ->
            Triple("Биржа открыта", "Основная сессия", now.toLocalDate().atTime(mainEnd).atZone(zone))
        weekday && !localTime.isBefore(eveningStart) && localTime.isBefore(eveningEnd) ->
            Triple("Биржа открыта", "Вечерняя сессия", now.toLocalDate().atTime(eveningEnd).atZone(zone))
        else -> null
    }

    return if (currentSession != null) {
        val (state, session, end) = currentSession
        ExchangeScheduleStatus(
            venueName = if (venue == "MOEX") "MOEX" else "СПБ Биржа",
            state = state,
            sessionName = session,
            countdownLabel = "До окончания",
            countdown = formatCountdown(java.time.Duration.between(now, end).seconds)
        )
    } else {
        var nextStart = now.toLocalDate().atTime(morningStart).atZone(zone)
        if (!weekday || !now.isBefore(nextStart)) {
            nextStart = nextWeekdayStart(now)
        }
        ExchangeScheduleStatus(
            venueName = if (venue == "MOEX") "MOEX" else "СПБ Биржа",
            state = "Биржа закрыта",
            sessionName = "",
            countdownLabel = "До открытия",
            countdown = formatCountdown(java.time.Duration.between(now, nextStart).seconds)
        )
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
    // История сделок для расчёта оборота в текущих календарных интервалах Москвы.
    var recentWindowTrades by remember { mutableStateOf(listOf<Trade>()) }
    var selectedTurnoverWindow by remember { mutableIntStateOf(1) }
    var turnoverClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var currentPrice by remember { mutableDoubleStateOf(0.0) }

    var analysisSource by remember {
        mutableStateOf(automaticAnalysisSource())
    }

    LaunchedEffect(Unit) {
        prefs.edit().putString("analysisSource", analysisSource).apply()
    }

    // Обновляем часы, чтобы сделки автоматически выпадали из скользящего окна даже без новых тиков.
    LaunchedEffect(Unit) {
        while (true) {
            turnoverClock = System.currentTimeMillis()
            delay(1000)
        }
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
                        val automaticSource = automaticAnalysisSource()
                        if (analysisSource != automaticSource) {
                            analysisSource = automaticSource
                            prefs.edit().putString("analysisSource", automaticSource).apply()
                            buyTurnover = 0.0
                            sellTurnover = 0.0
                        }
                        // В ленту попадают только сделки, прошедшие текущий порог.
                        // Маленькие сделки не должны вытеснять сохранённые крупные.
                        val currentLargeTradeThreshold = prefs
                            .getString("threshold", threshold.toString())
                            ?.toDoubleOrNull() ?: threshold
                        if (trade.amount >= currentLargeTradeThreshold) {
                            trades = (listOf(trade) + trades).take(20)
                        }
                        val fiveMinuteCutoff = System.currentTimeMillis() - 5 * 60 * 1000L
                        recentWindowTrades = (recentWindowTrades + trade).filter { item ->
                            val timestamp = runCatching { Instant.parse(item.time).toEpochMilli() }.getOrDefault(0L)
                            timestamp >= fiveMinuteCutoff
                        }
                        currentPrice = trade.price
                        if (trade.source == automaticSource) {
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
                .padding(horizontal = 1.dp)
                .padding(
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp,
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp
                )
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
                        .height(34.dp)
                        .background(panel)
                ) {
                    Text(
                        "BIG TRADES",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall.copy(lineHeight = 20.sp),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center)
                    )
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clickable {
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
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            KeyRoundIcon(modifier = Modifier.size(22.dp))
                        }
                        Text(
                            "ВЫХОД",
                            color = red,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clickable {
                                    running = false
                                    context.startService(Intent(context, MarketDataService::class.java).setAction(MarketDataService.ACTION_STOP))
                                    (context as? ComponentActivity)?.finishAffinity()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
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
                        onBack = { showBigTrades = false }
                    )
                } else {
            val scheduleInstrument = instrumentOptions.firstOrNull {
                it.id == instrument || it.figi == instrument
            }
            val scheduleStatus = exchangeScheduleStatus(
                scheduleInstrument?.exchangeGroup ?: "OTHER",
                turnoverClock
            )

            val scheduleLine = buildString {
                append("${scheduleStatus.venueName} · ${scheduleStatus.state}")
                if (scheduleStatus.sessionName.isNotBlank()) {
                    append(" · ${scheduleStatus.sessionName}")
                }
                if (scheduleStatus.countdown.isNotBlank()) {
                    append(" · ${scheduleStatus.countdownLabel}: ${scheduleStatus.countdown}")
                }
            }

            Column(
                Modifier.fillMaxWidth()
                    .background(Color(0xFFFFE08A), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 0.dp)
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val modeLine = if (analysisSource == "TRADE_SOURCE_DEALER") {
                        "Автоматический режим · OTC"
                    } else {
                        "Автоматический режим · Биржа"
                    }

                    // Две строки размещены вертикально в Column, а не друг поверх друга.
                    // Для каждой строки отдельно подбираем размер шрифта по её длине.
                    val scheduleFontSize = (maxWidth.value / (scheduleLine.length * 0.62f))
                        .coerceIn(6f, 10f).sp
                    val modeFontSize = (maxWidth.value / (modeLine.length * 0.62f))
                        .coerceIn(7f, 10f).sp

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        Text(
                            text = androidx.compose.ui.text.buildAnnotatedString {
                                pushStyle(
                                    androidx.compose.ui.text.SpanStyle(
                                        color = Color(0xFF493500),
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                append("${scheduleStatus.venueName} · ${scheduleStatus.state}")
                                pop()
                                if (scheduleStatus.sessionName.isNotBlank()) {
                                    pushStyle(
                                        androidx.compose.ui.text.SpanStyle(color = Color(0xFF604900))
                                    )
                                    append(" · ${scheduleStatus.sessionName}")
                                    pop()
                                }
                                if (scheduleStatus.countdown.isNotBlank()) {
                                    pushStyle(
                                        androidx.compose.ui.text.SpanStyle(
                                            color = Color(0xFF604900),
                                            fontWeight = FontWeight.Medium
                                        )
                                    )
                                    append(" · ${scheduleStatus.countdownLabel}: ${scheduleStatus.countdown}")
                                    pop()
                                }
                            },
                            fontSize = scheduleFontSize,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip
                        )
                        Text(
                            text = modeLine,
                            color = Color(0xFF493500),
                            fontSize = modeFontSize,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                val selectedInstrument = instrumentOptions.firstOrNull {
                    it.id == instrument || it.figi == instrument
                }
                Box(modifier = Modifier.weight(1.75f)) {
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

                val selectedTicker = selectedInstrument?.ticker ?: instrument
                val logoUrl = officialCompanyLogoUrl(selectedTicker)
                var logoLoadFailed by remember(logoUrl) {
                    mutableStateOf(logoUrl == null)
                }
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .background(panel, MaterialTheme.shapes.small)
                        .border(1.dp, Color(0xFF526170), MaterialTheme.shapes.small),
                    contentAlignment = Alignment.Center
                ) {
                    if (logoUrl != null && !logoLoadFailed) {
                        AsyncImage(
                            model = logoUrl,
                            contentDescription = "Официальный логотип ${selectedTicker}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(42.dp),
                            onError = { logoLoadFailed = true }
                        )
                    } else {
                        Text(
                            selectedTicker.take(5),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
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
                                recentWindowTrades = emptyList()
                                currentPrice = 0.0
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

            }

            Spacer(Modifier.height(8.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(panel)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        "ТЕКУЩАЯ ЦЕНА",
                        color = Color.LightGray,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Box(
                        modifier = Modifier
                            .border(
                                width = 1.dp,
                                color = Color(0xFF718096),
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(5.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            if (currentPrice > 0.0) {
                                String.format(Locale.US, "%,.6f", currentPrice).trimEnd('0').trimEnd('.') + " ₽"
                            } else "Ожидание первой сделки…",
                            color = if (currentPrice > 0.0) Color.White else Color.Gray,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        "Delta  " + String.format(Locale.US, "%+,.0f ₽", deltaRub),
                        color = if (deltaRub >= 0) green else red,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        "CVD  " + String.format(Locale.US, "%+,d шт", cvd),
                        color = if (cvd >= 0) green else red,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            val totalTurnover = buyTurnover + sellTurnover
            val totalImbalancePercent = if (totalTurnover > 0.0) {
                (buyTurnover - sellTurnover) / totalTurnover * 100.0
            } else {
                0.0
            }
            val totalImbalanceColor = when {
                totalImbalancePercent > 0.05 -> green
                totalImbalancePercent < -0.05 -> red
                else -> Color.LightGray
            }
            Row(
                Modifier.fillMaxWidth().background(panel).padding(horizontal = 12.dp, vertical = 0.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy((-2).dp)
                ) {
                    Text("Покупки", color = Color.LightGray, fontSize = 11.sp)
                    Text(
                        String.format(Locale.US, "%,.0f ₽", buyTurnover),
                        color = green,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy((-2).dp)
                ) {
                    Text("Перевес", color = Color.LightGray, fontSize = 11.sp)
                    Text(
                        String.format(Locale.US, "%+.1f%%", totalImbalancePercent),
                        color = totalImbalanceColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy((-2).dp)
                ) {
                    Text("Продажи", color = Color.LightGray, fontSize = 11.sp)
                    Text(
                        String.format(Locale.US, "%,.0f ₽", sellTurnover),
                        color = red,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            // Интервалы привязаны к московским часам: 1 минута — с начала текущей минуты,
            // 5 минут — с начала текущего пятиминутного блока (:00, :05, :10 и т.д.).
            val moscowNow = Instant.ofEpochMilli(turnoverClock).atZone(ZoneId.of("Europe/Moscow"))
            val currentMinuteStart = moscowNow.withSecond(0).withNano(0)
            val intervalStart = if (selectedTurnoverWindow == 1) {
                currentMinuteStart
            } else {
                currentMinuteStart.withMinute((currentMinuteStart.minute / 5) * 5)
            }
            val turnoverWindowStart = intervalStart.toInstant().toEpochMilli()
            val windowBuyTurnover = recentWindowTrades.asSequence()
                .filter { it.source == analysisSource && it.direction == "BUY" }
                .filter { runCatching { Instant.parse(it.time).toEpochMilli() }.getOrDefault(0L) >= turnoverWindowStart }
                .sumOf { it.amount }
            val windowSellTurnover = recentWindowTrades.asSequence()
                .filter { it.source == analysisSource && it.direction == "SELL" }
                .filter { runCatching { Instant.parse(it.time).toEpochMilli() }.getOrDefault(0L) >= turnoverWindowStart }
                .sumOf { it.amount }
            val windowTotalTurnover = windowBuyTurnover + windowSellTurnover
            // Положительное значение означает перевес покупок, отрицательное — продаж.
            val turnoverImbalancePercent = if (windowTotalTurnover > 0.0) {
                (windowBuyTurnover - windowSellTurnover) / windowTotalTurnover * 100.0
            } else {
                0.0
            }
            val imbalanceLabel = when {
                turnoverImbalancePercent > 0.05 -> "покупки"
                turnoverImbalancePercent < -0.05 -> "продажи"
                else -> "баланс"
            }
            val imbalanceColor = when {
                turnoverImbalancePercent > 0.05 -> green
                turnoverImbalancePercent < -0.05 -> red
                else -> Color.LightGray
            }

            Spacer(Modifier.height(4.dp))

            // Таймер синхронизирован с календарными минутными и пятиминутными
            // интервалами по московскому времени.
            val intervalEnd = if (selectedTurnoverWindow == 5) {
                currentMinuteStart.withMinute((currentMinuteStart.minute / 5) * 5).plusMinutes(5)
            } else {
                currentMinuteStart.plusMinutes(1)
            }
            val secondsToReset = (
                (java.time.Duration.between(moscowNow, intervalEnd).toMillis() + 999L) / 1000L
            ).coerceAtLeast(0L)

            Column(
                Modifier.fillMaxWidth().background(panel).padding(horizontal = 12.dp, vertical = 0.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("ОБОРОТ ЗА ПЕРИОД", color = Color.LightGray, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "СБРОС ЧЕРЕЗ ${formatCountdown(secondsToReset)}",
                        color = Color(0xFFFFD166),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(1, 5).forEach { minutes ->
                        val selected = selectedTurnoverWindow == minutes
                        TextButton(
                            onClick = { selectedTurnoverWindow = minutes },
                            modifier = Modifier.weight(1f).background(
                                if (selected) Color(0xFF263D35) else Color(0xFF26313D),
                                androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                            ),
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                        ) {
                            Text(
                                "${minutes}м",
                                color = if (selected) green else Color.LightGray,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Покупки", color = Color.LightGray, fontSize = 11.sp)
                        Text(
                            String.format(Locale.US, "%,.0f ₽", windowBuyTurnover),
                            color = green,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("Перевес", color = Color.LightGray, fontSize = 11.sp)
                        Text(
                            String.format(Locale.US, "%+.1f%%", turnoverImbalancePercent),
                            color = imbalanceColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Text(
                            imbalanceLabel,
                            color = imbalanceColor,
                            fontSize = 8.sp
                        )
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text("Продажи", color = Color.LightGray, fontSize = 11.sp)
                        Text(
                            String.format(Locale.US, "%,.0f ₽", windowSellTurnover),
                            color = red,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Крупные сделки",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = thresholdText,
                    onValueChange = {
                        thresholdText = it
                        it.toDoubleOrNull()?.let { newThreshold ->
                            threshold = newThreshold
                            prefs.edit().putString("threshold", it).apply()
                        }
                    },
                    label = { Text("Порог, ₽", fontSize = 10.sp) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(
                        fontSize = 12.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    ),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .width(132.dp)
                        .height(58.dp)
                )
            }

            // Список формируется в порядке от новых сделок к старым.
            // При появлении новой верхней записи автоматически возвращаемся к началу.
            val visibleTrades = trades
                .filter { it.amount >= threshold }
                                .sortedByDescending { it.time }
            val tradesListState = rememberLazyListState()

            LaunchedEffect(visibleTrades.firstOrNull()?.id) {
                if (visibleTrades.isNotEmpty()) {
                    tradesListState.animateScrollToItem(0)
                }
            }

            LazyColumn(
                state = tradesListState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                itemsIndexed(
                    items = visibleTrades,
                    key = { index, trade -> "${trade.id}-$index" }
                ) { _, t ->

                    val directionColor = when (t.direction) {
                        "BUY" -> green
                        "SELL" -> red
                        else -> Color.LightGray
                    }
                    val amountText = String.format(Locale.US, "%,.0f", t.amount).replace(',', ' ')
                    val priceText = String.format(Locale.US, "%.2f", t.price).replace('.', ',')

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 1.dp)
                            .background(panel)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            formatLocalTime(t.time),
                            modifier = Modifier.weight(0.38f),
                            color = Color.LightGray,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            amountText,
                            modifier = Modifier.weight(0.28f),
                            color = directionColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End
                        )
                        Text(
                            priceText,
                            modifier = Modifier.weight(0.16f),
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End
                        )
                        Text(
                            t.direction,
                            modifier = Modifier
                                .weight(0.18f)
                                .background(
                                    if (t.direction == "BUY") Color(0xFF123D2D) else Color(0xFF351820),
                                    androidx.compose.foundation.shape.RoundedCornerShape(5.dp)
                                )
                                .padding(horizontal = 3.dp, vertical = 2.dp),
                            color = directionColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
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
    onBack: () -> Unit
) {
    val green = Color(0xFF35D07F)
    val red = Color(0xFFFF647C)
    val panel = Color(0xFF1B2430)
    val visibleTrades = trades.filter { it.amount >= threshold }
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
        Text("ЛЕНТА · " + visibleTrades.size + " ИЗ 20", color = Color(0xFFFFD166), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0B1118)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (visibleTrades.isEmpty()) {
                item { Text("Крупных сделок пока нет. Новые сделки появятся здесь автоматически.", color = Color.Gray, fontSize = 13.sp) }
            }
            itemsIndexed(visibleTrades, key = { index, trade -> "${trade.id}-$index" }) { _, trade ->
                val isBuy = trade.direction == "BUY"
                val directionColor = if (isBuy) green else red
                val amountText = String.format(Locale.US, "%,.0f", trade.amount).replace(',', ' ')
                val priceText = String.format(Locale.US, "%.2f", trade.price).replace('.', ',')
                Row(
                    Modifier.fillMaxWidth().background(panel).padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(formatLocalTime(trade.time), modifier = Modifier.weight(0.23f), color = Color.LightGray, fontSize = 10.sp, maxLines = 1, softWrap = false)
                    Text(amountText, modifier = Modifier.weight(0.37f), color = directionColor, fontWeight = FontWeight.Bold, fontSize = 10.sp, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    Text(priceText, modifier = Modifier.weight(0.22f), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 10.sp, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    Text(trade.direction, modifier = Modifier.weight(0.18f).background(if (isBuy) Color(0xFF123D2D) else Color(0xFF351820), androidx.compose.foundation.shape.RoundedCornerShape(5.dp)).padding(horizontal = 3.dp, vertical = 2.dp), color = directionColor, fontWeight = FontWeight.Bold, fontSize = 10.sp, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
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
