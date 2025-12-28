package com.fquesada.cambio_moneda

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.fquesada.cambio_moneda.ui.theme.Cambio_monedaTheme
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        tts = TextToSpeech(this, this)
        setContent { Cambio_monedaTheme { MainScreen(tts) } }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.setLanguage(Locale.forLanguageTag("es-MX"))
            try {
                val voices = tts?.voices
                val bestVoice = voices?.find { it.locale.language == "es" && (it.name.contains("network") || it.quality >= 400) }
                if (bestVoice != null) { tts?.voice = bestVoice }
                tts?.setSpeechRate(0.95f)
                tts?.setPitch(1.0f)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

// Data Models
data class ExchangeRates(
    val originCode: String = "MXN",
    val targetCode: String = "CRC",
    val originRate: Double = 20.50, // Relative to 1 USD
    val targetRate: Double = 515.0, // Relative to 1 USD
    val lastUpdated: Long = 0L,
    val budgetAmount: Double = 0.0,
    val budgetCurrency: String = "MXN"
)

data class ConversionRecord(val amount: Double, val resultTarget: Double, val resultUSD: Double, val timestamp: Long = System.currentTimeMillis())
data class Expense(val label: String, val amountOrigin: Double, val amountTarget: Double, val amountUSD: Double, val codeOrigin: String, val codeTarget: String, val timestamp: Long = System.currentTimeMillis())

val CommonCurrencies = listOf("MXN", "CRC", "USD", "EUR", "GBP", "JPY", "CAD", "BRL", "COP", "CLP", "ARS", "PEN")

// Persistence
fun saveRates(context: Context, rates: ExchangeRates) {
    val prefs = context.getSharedPreferences("rates_prefs", Context.MODE_PRIVATE)
    with(prefs.edit()) {
        putString("origin_code", rates.originCode)
        putString("target_code", rates.targetCode)
        putFloat("origin_rate", rates.originRate.toFloat())
        putFloat("target_rate", rates.targetRate.toFloat())
        putLong("last_updated", rates.lastUpdated)
        putFloat("budget_amount", rates.budgetAmount.toFloat())
        putString("budget_currency", rates.budgetCurrency)
        apply()
    }
}

fun loadRates(context: Context): ExchangeRates {
    val prefs = context.getSharedPreferences("rates_prefs", Context.MODE_PRIVATE)
    return ExchangeRates(
        prefs.getString("origin_code", "MXN") ?: "MXN",
        prefs.getString("target_code", "CRC") ?: "CRC",
        prefs.getFloat("origin_rate", 20.50f).toDouble(),
        prefs.getFloat("target_rate", 515.0f).toDouble(),
        prefs.getLong("last_updated", 0L),
        prefs.getFloat("budget_amount", 0.0f).toDouble(),
        prefs.getString("budget_currency", "MXN") ?: "MXN"
    )
}

fun saveExpenses(context: Context, expenses: List<Expense>) {
    val prefs = context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
    val jsonArray = org.json.JSONArray()
    expenses.forEach {
        val obj = JSONObject().put("label", it.label).put("amtO", it.amountOrigin).put("amtT", it.amountTarget).put("amtU", it.amountUSD).put("codeO", it.codeOrigin).put("codeT", it.codeTarget).put("time", it.timestamp)
        jsonArray.put(obj)
    }
    prefs.edit().putString("list", jsonArray.toString()).apply()
}

fun loadExpenses(context: Context): List<Expense> {
    val prefs = context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
    val str = prefs.getString("list", "[]") ?: "[]"
    val list = mutableListOf<Expense>()
    try {
        val jsonArray = org.json.JSONArray(str)
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            list.add(Expense(obj.getString("label"), obj.getDouble("amtO"), obj.getDouble("amtT"), obj.optDouble("amtU", 0.0), obj.getString("codeO"), obj.getString("codeT"), obj.getLong("time")))
        }
    } catch (e: Exception) { }
    return list
}

fun calculateConversion(amount: Double, fromRate: Double, toRate: Double): Double {
    return (amount / fromRate) * toRate
}

fun getCurrencySymbol(code: String): String {
    return when(code) {
        "MXN", "USD", "CAD", "COP", "ARS", "CLP" -> "$"
        "CRC" -> "¢"
        "EUR" -> "€"
        "GBP" -> "£"
        "JPY" -> "¥"
        else -> code
    }
}

fun parseAmount(text: String): Double? {
    var cleaned = text.replace(Regex("[^0-9,.]"), "").trim()
    if (cleaned.contains(",") && cleaned.contains(".")) cleaned = cleaned.replace(",", "")
    else if (cleaned.contains(",") && cleaned.substringAfterLast(",").length == 3) cleaned = cleaned.replace(",", "")
    else if (cleaned.contains(".") && cleaned.substringAfterLast(".").length == 3) cleaned = cleaned.replace(".", "")
    else if (cleaned.contains(",") && cleaned.substringAfterLast(",").length <= 2) cleaned = cleaned.replace(",", ".")
    return cleaned.toDoubleOrNull()
}

// Iconos Personalizados (Para evitar errores de Unresolved Reference)
val MicVector = ImageVector.Builder(name = "Mic", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(12f, 14f); curveTo(13.66f, 14f, 15f, 12.66f, 15f, 11f); verticalLineTo(5f); curveTo(15f, 3.34f, 13.66f, 2f, 12f, 2f); curveTo(10.34f, 2f, 9f, 3.34f, 9f, 5f); verticalLineTo(11f); curveTo(9f, 12.66f, 10.34f, 14f, 12f, 14f); close()
        moveTo(17f, 11f); curveTo(17f, 13.76f, 14.76f, 16f, 12f, 16f); curveTo(9.24f, 16f, 7f, 13.76f, 7f, 11f); horizontalLineTo(5f); curveTo(5f, 14.53f, 7.61f, 17.43f, 11f, 17.92f); verticalLineTo(21f); horizontalLineTo(13f); verticalLineTo(17.92f); curveTo(16.39f, 17.43f, 19f, 14.53f, 19f, 11f); horizontalLineTo(17f); close()
    }
}.build()

val CameraVector = ImageVector.Builder(name = "Camera", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(9f, 2f); lineTo(7.17f, 4f); horizontalLineTo(4f); curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f); verticalLineTo(18f); curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f); horizontalLineTo(20f); curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f); verticalLineTo(6f); curveTo(22f, 4.9f, 21.1f, 4f, 20f, 4f); horizontalLineTo(16.83f); lineTo(15f, 2f); horizontalLineTo(9f); close()
        moveTo(12f, 17f); curveTo(9.24f, 17f, 7f, 14.76f, 7f, 12f); curveTo(7f, 9.24f, 9.24f, 7f, 12f, 7f); curveTo(14.76f, 7f, 17f, 9.24f, 17f, 12f); curveTo(17f, 14.76f, 14.76f, 17f, 12f, 17f); close()
    }
}.build()

val HistoryVector = ImageVector.Builder(name = "History", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(13f, 3f); curveTo(8.03f, 3f, 4f, 7.03f, 4f, 12f); curveTo(4f, 12.03f, 4f, 12.07f, 4f, 12.1f); lineTo(1.74f, 9.84f); lineTo(0.32f, 11.26f); lineTo(5f, 15.94f); lineTo(9.68f, 11.26f); lineTo(8.26f, 9.84f); lineTo(6f, 12.1f); curveTo(6f, 12.07f, 6f, 12.03f, 6f, 12f); curveTo(6f, 8.13f, 9.13f, 5f, 13f, 5f); curveTo(16.87f, 5f, 20f, 8.13f, 20f, 12f); curveTo(20f, 15.87f, 16.87f, 19f, 13f, 19f); curveTo(11.07f, 19f, 9.32f, 18.21f, 8.06f, 16.94f); lineTo(6.64f, 18.36f); curveTo(8.27f, 19.99f, 10.51f, 21f, 13f, 21f); curveTo(17.97f, 21f, 22f, 16.97f, 22f, 12f); curveTo(22f, 7.03f, 17.97f, 3f, 13f, 3f); close()
        moveTo(12f, 7f); verticalLineTo(13f); lineTo(17f, 16f); lineTo(17.75f, 14.82f); lineTo(13.5f, 12.25f); verticalLineTo(7f); horizontalLineTo(12f); close()
    }
}.build()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(tts: TextToSpeech?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 4 })
    
    var rates by remember { mutableStateOf(loadRates(context)) }
    var history by remember { mutableStateOf(listOf<ConversionRecord>()) }
    var expenses by remember { mutableStateOf(loadExpenses(context)) }
    var statusText by remember { mutableStateOf("Listo") }
    var showSettings by remember { mutableStateOf(false) }

    fun updateRates() {
        statusText = "Actualizando tasas..."
        scope.launch(Dispatchers.IO) {
            try {
                val url = URL("https://open.er-api.com/v6/latest/USD")
                val jsonObj = JSONObject(url.readText())
                val ratesObj = jsonObj.getJSONObject("rates")
                val newRates = rates.copy(
                    originRate = ratesObj.getDouble(rates.originCode),
                    targetRate = ratesObj.getDouble(rates.targetCode),
                    lastUpdated = System.currentTimeMillis()
                )
                rates = newRates
                saveRates(context, newRates)
                withContext(Dispatchers.Main) { statusText = "Actualizado" }
            } catch (e: Exception) { withContext(Dispatchers.Main) { statusText = "Error de red" } }
        }
    }

    LaunchedEffect(Unit) { updateRates() }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("Viajero Universal", fontWeight = FontWeight.Bold) },
                actions = { IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "Config") } },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            )
        },
        bottomBar = {
            NavigationBar {
                val titles = listOf("Cambio", "Gastos", "Billetes", "Explorar")
                val icons = listOf(Icons.Default.Refresh, Icons.Default.ShoppingCart, Icons.Default.List, Icons.Default.Place)
                titles.forEachIndexed { index, title ->
                    NavigationBarItem(
                        selected = pagerState.currentPage == index,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                        label = { Text(title, fontSize = 10.sp) },
                        icon = { Icon(icons[index], contentDescription = null) }
                    )
                }
            }
        }
    ) { pad ->
        Column(modifier = Modifier.padding(pad).fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                val time = if (rates.lastUpdated == 0L) "Nunca" else SimpleDateFormat("HH:mm").format(Date(rates.lastUpdated))
                Text("${rates.originCode} (Casa) ➔ ${rates.targetCode} (Destino) | Act: $time", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(4.dp), textAlign = TextAlign.Center)
            }

            HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
                when (page) {
                    0 -> ConversionTab(tts, rates, history, onHistoryUpdate = { history = it }, onAddExpense = { amtOrig, amtTarget, amtUSD, cat ->
                        expenses = (expenses + Expense(cat, amtOrig, amtTarget, amtUSD, rates.originCode, rates.targetCode)).takeLast(100)
                        saveExpenses(context, expenses)
                    }, onUpdateRequested = { updateRates() })
                    1 -> ExpensesTab(expenses, rates, onClear = { expenses = emptyList(); saveExpenses(context, emptyList()) })
                    2 -> ReferenceTab(rates)
                    3 -> ExploreTab()
                }
            }
        }
    }

    if (showSettings) {
        ManualRateDialog(rates, onDismiss = { showSettings = false }, onResetTrip = { 
            history = emptyList(); expenses = emptyList(); rates = rates.copy(budgetAmount = 0.0); saveRates(context, rates); saveExpenses(context, emptyList())
        }) { newRates ->
            rates = newRates
            saveRates(context, rates)
            showSettings = false
            updateRates()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversionTab(tts: TextToSpeech?, rates: ExchangeRates, history: List<ConversionRecord>, onHistoryUpdate: (List<ConversionRecord>) -> Unit, onAddExpense: (Double, Double, Double, String) -> Unit, onUpdateRequested: () -> Unit) {
    var manualInput by remember { mutableStateOf("") }
    var conversionResult by remember { mutableStateOf("") }
    var currentAmountTarget by remember { mutableStateOf(0.0) }
    var resultAmountOrigin by remember { mutableStateOf(0.0) }
    var resultAmountUSD by remember { mutableStateOf(0.0) }
    var selectedCategory by remember { mutableStateOf("Otros") }
    val categories = listOf("Comida", "Transporte", "Súper", "Regalos", "Otros")
    val context = LocalContext.current

    fun handleConversion(amountInTarget: Double) {
        currentAmountTarget = amountInTarget
        // Destino -> Origen
        val resOrigin = calculateConversion(amountInTarget, rates.targetRate, rates.originRate)
        // Destino -> USD
        val resUSD = calculateConversion(amountInTarget, rates.targetRate, 1.0)
        
        resultAmountOrigin = resOrigin
        resultAmountUSD = resUSD
        
        onHistoryUpdate((listOf(ConversionRecord(amountInTarget, resOrigin, resUSD)) + history).take(10))
        
        val originSym = getCurrencySymbol(rates.originCode)
        var resultText = "${String.format("%,.0f", amountInTarget)} ${rates.targetCode}\n⬇\n$originSym${String.format("%,.0f", resOrigin)} ${rates.originCode}"
        
        // Agregar USD si la moneda no es ya USD
        if (rates.originCode != "USD" && rates.targetCode != "USD") {
            resultText += "\n$${String.format("%,.2f", resUSD)} USD"
        }
        
        conversionResult = resultText
        tts?.speak("${amountInTarget.toInt()} son ${resOrigin.toInt()} en tu moneda", TextToSpeech.QUEUE_FLUSH, null, null)
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) processImage(bitmap, rates) { _, amt -> if (amt != null) handleConversion(amt) }
    }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.get(0) ?: ""
            val matches = Regex("\\d+([.,]\\d+)?").findAll(text).toList()
            if (matches.isNotEmpty()) parseAmount(matches[0].value)?.let { handleConversion(it) }
        }
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Spacer(modifier = Modifier.height(16.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                FloatingActionButton(onClick = { cameraLauncher.launch() }) { Icon(CameraVector, "Cámara") }
                FloatingActionButton(onClick = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply { putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX") }
                    speechLauncher.launch(intent)
                }) { Icon(MicVector, "Voz") }
            }
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedTextField(
                value = manualInput, onValueChange = { manualInput = it }, label = { Text("Precio en ${rates.targetCode} (Destino)") },
                modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                keyboardActions = KeyboardActions(onDone = { parseAmount(manualInput)?.let { handleConversion(it) } }),
                trailingIcon = { IconButton(onClick = { parseAmount(manualInput)?.let { handleConversion(it) } }) { Icon(Icons.Default.Check, null) } }
            )
            if (conversionResult.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(conversionResult, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                        LazyRow(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            items(categories) { cat ->
                                FilterChip(selected = selectedCategory == cat, onClick = { selectedCategory = cat }, label = { Text(cat) }, modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                        Button(onClick = { onAddExpense(resultAmountOrigin, currentAmountTarget, resultAmountUSD, selectedCategory); Toast.makeText(context, "Guardado", Toast.LENGTH_SHORT).show() }, modifier = Modifier.fillMaxWidth()) {
                            Text("GUARDAR EN GASTOS")
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text("HISTORIAL", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        items(history) { record ->
            Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { handleConversion(record.amount) }) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(HistoryVector, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("${String.format("%,.0f", record.amount)} ${rates.targetCode}", modifier = Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${getCurrencySymbol(rates.originCode)}${String.format("%,.0f", record.resultTarget)}", fontWeight = FontWeight.Bold)
                        if (rates.originCode != "USD") Text("$${String.format("%,.2f", record.resultUSD)} USD", fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun ExpensesTab(expenses: List<Expense>, rates: ExchangeRates, onClear: () -> Unit) {
    val totalInOrigin = expenses.sumOf { it.amountOrigin }
    val totalInTarget = expenses.sumOf { it.amountTarget }
    val totalInUSD = expenses.sumOf { it.amountUSD }
    
    val budget = rates.budgetAmount
    val budgetInTarget = calculateConversion(budget, rates.originRate, rates.targetRate)
    val budgetInUSD = calculateConversion(budget, rates.originRate, 1.0)
    
    val balance = if(rates.budgetCurrency == rates.originCode) (budget - totalInOrigin) else (budgetInTarget - totalInTarget)

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
            Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("RESUMEN (${rates.budgetCurrency})", style = MaterialTheme.typography.labelLarge)
                Text("${getCurrencySymbol(rates.budgetCurrency)}${String.format("%,.0f", balance)} LIBRE", 
                    style = MaterialTheme.typography.headlineMedium, 
                    fontWeight = FontWeight.Bold,
                    color = if(balance >= 0) Color(0xFF2E7D32) else Color.Red
                )
                Text("Gastado: ${getCurrencySymbol(rates.originCode)}${String.format("%,.0f", totalInOrigin)} / $${String.format("%,.2f", totalInUSD)} USD", fontSize = 10.sp)
                Button(onClick = onClear, modifier = Modifier.padding(top = 8.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Borrar Viaje") }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(expenses.reversed()) { exp ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column { Text(exp.label, fontWeight = FontWeight.Bold); Text(SimpleDateFormat("dd/MM HH:mm").format(Date(exp.timestamp)), fontSize = 10.sp) }
                    Column(horizontalAlignment = Alignment.End) { 
                        Text("${getCurrencySymbol(exp.codeOrigin)}${String.format("%,.0f", exp.amountOrigin)}", fontWeight = FontWeight.Bold)
                        Text("$${String.format("%,.2f", exp.amountUSD)} USD", fontSize = 10.sp)
                    }
                }
                Divider()
            }
        }
    }
}

@Composable
fun ReferenceTab(rates: ExchangeRates) {
    val values = listOf(10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0)
    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        item { Text("GUÍA DE BILLETES (${rates.targetCode})", fontWeight = FontWeight.Bold); Spacer(modifier = Modifier.height(12.dp)) }
        items(values) { v ->
            val resOrig = calculateConversion(v, rates.targetRate, rates.originRate)
            val resUSD = calculateConversion(v, rates.targetRate, 1.0)
            Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(modifier = Modifier.padding(16.dp)) {
                    Text("${v.toInt()} ${rates.targetCode}", modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${getCurrencySymbol(rates.originCode)}${String.format("%,.0f", resOrig)}", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        if (rates.originCode != "USD") Text("$${String.format("%,.2f", resUSD)} USD", fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun ExploreTab() {
    val context = LocalContext.current
    val locations = listOf("Supermarkets", "Restaurants", "ATMs", "Currency Exchange", "Pharmacies")
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("SERVICIOS CERCANOS", fontWeight = FontWeight.Bold)
        locations.forEach { loc ->
            Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$loc")).setPackage("com.google.android.apps.maps"))
            }) {
                Row(modifier = Modifier.padding(16.dp)) { Icon(Icons.Default.Place, null); Spacer(modifier = Modifier.width(12.dp)); Text(loc) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualRateDialog(currentRates: ExchangeRates, onDismiss: () -> Unit, onResetTrip: () -> Unit, onConfirm: (ExchangeRates) -> Unit) {
    var origin by remember { mutableStateOf(currentRates.originCode) }
    var target by remember { mutableStateOf(currentRates.targetCode) }
    var budgetAmt by remember { mutableStateOf(currentRates.budgetAmount.toString()) }
    var budgetCurr by remember { mutableStateOf(currentRates.budgetCurrency) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Configuración de Viaje") },
        text = {
            Column {
                Text("Vengo de (Moneda Casa):", fontSize = 10.sp)
                LazyRow { items(CommonCurrencies) { c -> FilterChip(selected = origin == c, onClick = { origin = c }, label = { Text(c) }, modifier = Modifier.padding(2.dp)) } }
                Text("Viajo a (Moneda Destino):", fontSize = 10.sp)
                LazyRow { items(CommonCurrencies) { c -> FilterChip(selected = target == c, onClick = { target = c; budgetCurr = c }, label = { Text(c) }, modifier = Modifier.padding(2.dp)) } }
                
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(value = budgetAmt, onValueChange = { budgetAmt = it }, label = { Text("Monto Presupuesto") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Row {
                    RadioButton(selected = budgetCurr == origin, onClick = { budgetCurr = origin }); Text("Llevo $origin", modifier = Modifier.align(Alignment.CenterVertically))
                    RadioButton(selected = budgetCurr == target, onClick = { budgetCurr = target }); Text("Llevo $target", modifier = Modifier.align(Alignment.CenterVertically))
                }
                Button(onClick = onResetTrip, colors = ButtonDefaults.buttonColors(containerColor = Color.Red), modifier = Modifier.fillMaxWidth()) { Text("REINICIAR TODO") }
            }
        },
        confirmButton = { Button(onClick = { onConfirm(currentRates.copy(originCode = origin, targetCode = target, budgetAmount = budgetAmt.toDoubleOrNull() ?: 0.0, budgetCurrency = budgetCurr)) }) { Text("Aplicar") } }
    )
}

fun processImage(bitmap: Bitmap, rates: ExchangeRates, onResult: (String, Double?) -> Unit) {
    val image = InputImage.fromBitmap(bitmap, 0)
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image)
        .addOnSuccessListener { visionText ->
            val all = mutableListOf<Double>()
            for (block in visionText.textBlocks) {
                for (line in block.lines) {
                    Regex("[0-9]{1,3}(?:[0-9,.]*[0-9])?").findAll(line.text).forEach { m -> parseAmount(m.value)?.let { all.add(it) } }
                }
            }
            onResult("", all.maxOrNull())
        }
}
