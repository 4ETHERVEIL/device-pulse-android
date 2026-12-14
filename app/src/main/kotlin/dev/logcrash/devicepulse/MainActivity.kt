package dev.logcrash.devicepulse

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Ink = Color(0xFF171717)
private val Paper = Color(0xFFF6F1E7)
private val Blue = Color(0xFF638BFF)
private val Yellow = Color(0xFFFFD84D)
private val Mint = Color(0xFF9FE4CF)
private val Coral = Color(0xFFFF8D78)

private enum class Tab(val label: String) {
    LIVE("LIVE"),
    SUHU("SUHU"),
    THERMAL("THERMAL"),
    PERANGKAT("PERANGKAT"),
}

private data class TempSample(
    val timeMillis: Long,
    val cpu: Float?,
    val gpu: Float?,
    val battery: Float?,
)

private const val MAX_TEMP_SAMPLES = 90 // 90 sampel x 2 detik = 3 menit

// Rata-rata bergerak supaya grafik tidak meloncat tiap bacaan sensor berubah.
private fun ema(next: Float?, previous: Float?): Float? = when {
    next == null -> null
    previous == null -> next
    else -> previous + 0.35f * (next - previous)
}

class MainActivity : ComponentActivity() {
    private val shizukuStatus = mutableStateOf("Memeriksa Shizuku…")
    private val shizukuConnected = mutableStateOf(false)
    private lateinit var thermalBridge: ShizukuThermalBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        thermalBridge = ShizukuThermalBridge(this) { message, connected ->
            runOnUiThread {
                shizukuStatus.value = message
                shizukuConnected.value = connected
            }
        }
        thermalBridge.start()
        setContent {
            MaterialTheme {
                Surface(color = Paper) {
                    DevicePulseApp(
                        shizukuStatus = shizukuStatus.value,
                        shizukuConnected = shizukuConnected.value,
                        connectShizuku = thermalBridge::connect,
                        readPrivilegedThermalInfo = thermalBridge::readTemperatures,
                        readPrivilegedCpuInfo = thermalBridge::readCpuInfo,
                        setThermalControl = thermalBridge::setThermalControl,
                        setOemPerformance = thermalBridge::setOemPerformance,
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        if (::thermalBridge.isInitialized) thermalBridge.close()
        super.onDestroy()
    }
}

@Composable
private fun DevicePulseApp(
    shizukuStatus: String,
    shizukuConnected: Boolean,
    connectShizuku: () -> Unit,
    readPrivilegedThermalInfo: () -> String?,
    readPrivilegedCpuInfo: () -> String?,
    setThermalControl: (Boolean) -> ThermalActionResult,
    setOemPerformance: (Boolean) -> OemPerfResult,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var snapshot by remember { mutableStateOf<DeviceSnapshot?>(null) }
    var selectedTab by remember { mutableStateOf(Tab.LIVE) }
    val history = remember { mutableStateListOf<TempSample>() }
    var thermalDisabled by remember { mutableStateOf(false) }
    var thermalMessage by remember { mutableStateOf("") }
    var oemPerfEnabled by remember { mutableStateOf(false) }
    var oemPerfMessage by remember { mutableStateOf("") }
    val selectedApps = remember { mutableStateListOf<String>() }

    LaunchedEffect(Unit) {
        while (true) {
            val value = withContext(Dispatchers.IO) {
                DeviceSnapshot.read(context, readPrivilegedThermalInfo(), readPrivilegedCpuInfo())
            }
            snapshot = value
            val previous = history.lastOrNull()
            history.add(
                TempSample(
                    timeMillis = System.currentTimeMillis(),
                    cpu = ema(value.cpuCelsius, previous?.cpu),
                    gpu = ema(value.gpuCelsius, previous?.gpu),
                    battery = ema(value.batteryCelsius, previous?.battery),
                ),
            )
            while (history.size > MAX_TEMP_SAMPLES) history.removeAt(0)
            delay(2_000)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Paper).statusBarsPadding()) {
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                (fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMedium)) +
                    slideInHorizontally(initialOffsetX = { it / 10 })) togetherWith
                    (fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMedium)) +
                        slideOutHorizontally(targetOffsetX = { -it / 10 }))
            },
            label = "tabContent",
        ) { tab ->
            when (tab) {
                Tab.LIVE -> LiveScreen(snapshot, shizukuStatus, shizukuConnected, connectShizuku)
                Tab.SUHU -> SuhuScreen(snapshot, history)
                Tab.THERMAL -> ThermalScreen(
                    snapshot = snapshot,
                    disabled = thermalDisabled,
                    message = thermalMessage,
                    selectedApps = selectedApps,
                    onToggle = { disable ->
                        val result = setThermalControl(disable)
                        if (result.success) thermalDisabled = disable
                        thermalMessage = result.message
                    },
                    onToggleApp = { pkg ->
                        if (selectedApps.contains(pkg)) selectedApps.remove(pkg) else selectedApps.add(pkg)
                    },
                    oemPerfEnabled = oemPerfEnabled,
                    oemPerfMessage = oemPerfMessage,
                    onOemPerf = { enable ->
                        val result = setOemPerformance(enable)
                        if (result.accepted.isNotEmpty()) oemPerfEnabled = enable
                        oemPerfMessage = result.message
                    },
                )
                Tab.PERANGKAT -> PerangkatScreen(snapshot)
            }
        }
        FloatingBottomNav(
            current = selectedTab,
            onSelect = { selectedTab = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }
}

@Composable
private fun ScreenColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Paper)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(top = 14.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun LiveScreen(
    snapshot: DeviceSnapshot?,
    shizukuStatus: String,
    shizukuConnected: Boolean,
    connectShizuku: () -> Unit,
) {
    ScreenColumn {
        Header(snapshot)
        TemperatureCard(snapshot)
        ShizukuAccessCard(shizukuStatus, shizukuConnected, connectShizuku)
        BackgroundAppsCard(snapshot)
        MemoryCard(
            title = "RAM",
            usedBytes = snapshot?.let { (it.totalRamBytes - it.availableRamBytes).coerceAtLeast(0) } ?: 0,
            totalBytes = snapshot?.totalRamBytes ?: 0,
            availableBytes = snapshot?.availableRamBytes ?: 0,
            color = Blue,
        )
        MemoryCard(
            title = "PENYIMPANAN INTERNAL",
            usedBytes = snapshot?.let { (it.totalStorageBytes - it.availableStorageBytes).coerceAtLeast(0) } ?: 0,
            totalBytes = snapshot?.totalStorageBytes ?: 0,
            availableBytes = snapshot?.availableStorageBytes ?: 0,
            color = Mint,
        )
        Text(
            text = "Shizuku mencoba membaca sensor lewat akses ADB/root. Tetap tergantung pada sensor dan dukungan firmware perangkat.",
            color = Ink.copy(alpha = 0.65f),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SuhuScreen(snapshot: DeviceSnapshot?, history: List<TempSample>) {
    ScreenColumn {
        TrafficCard(history)
        SensorListCard(snapshot)
        CpuAppsCard(snapshot)
        Text(
            text = "Grafik dibuat dari pembacaan tiap 2 detik dan menyimpan maksimal 3 menit di memori. Garis berhenti saat sensor tidak terbaca.",
            color = Ink.copy(alpha = 0.65f),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ThermalScreen(
    snapshot: DeviceSnapshot?,
    disabled: Boolean,
    message: String,
    selectedApps: List<String>,
    onToggle: (Boolean) -> Unit,
    onToggleApp: (String) -> Unit,
    oemPerfEnabled: Boolean,
    oemPerfMessage: String,
    onOemPerf: (Boolean) -> Unit,
) {
    ScreenColumn {
        Header(snapshot, "Disable Thermal")
        BrutalCard(color = Color.White, contentPadding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "KONTROL TERMAL",
                    color = Ink,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.3.sp,
                )
                Text(
                    text = if (disabled) "STATUS: DINONAKTIFKAN" else "STATUS: AKTIF",
                    color = if (disabled) Color(0xFF2F9E6B) else Ink.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                )
                Button(onClick = { onToggle(!disabled) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (disabled) "Aktifkan kembali thermal" else "Nonaktifkan thermal")
                }
                if (message.isNotBlank()) {
                    Text(message, color = Ink.copy(alpha = 0.78f), fontSize = 11.sp, lineHeight = 15.sp)
                }
                Text(
                    "Perubahan ditulis ke thermal_zone seluruh perangkat, bukan per aplikasi. Daftar aplikasi hanya dipakai sebagai catatan. Mode ADB (UID 2000) umumnya ditolak sistem; perlu Shizuku root/Sui agar berhasil.",
                    color = Ink.copy(alpha = 0.6f),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                )
                Button(
                    onClick = { onOemPerf(!oemPerfEnabled) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (oemPerfEnabled) "Matikan mode performa OEM" else "Coba mode performa OEM")
                }
                if (oemPerfMessage.isNotBlank()) {
                    Text(oemPerfMessage, color = Ink.copy(alpha = 0.75f), fontSize = 10.sp, lineHeight = 14.sp)
                }
                Text(
                    "Mode performa OEM mencoba beberapa kunci settings global tanpa root. Efeknya sangat tergantung firmware; tidak menjamin throttling hilang.",
                    color = Ink.copy(alpha = 0.6f),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                )
            }
        }
        BrutalCard(color = Color(0xFFFFE8E1), contentPadding = 16.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "PILIH APLIKASI (${selectedApps.size})",
                    color = Ink,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.3.sp,
                )
                val apps = snapshot?.installedApps.orEmpty()
                if (apps.isEmpty()) {
                    Text("Membaca daftar aplikasi…", color = Ink.copy(alpha = 0.65f), fontSize = 11.sp)
                } else {
                    apps.forEach { app ->
                        val checked = selectedApps.contains(app.packageName)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onToggleApp(app.packageName) }
                                .background(if (checked) Mint else Color.White)
                                .border(1.dp, Ink.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (checked) Ink else Color.White)
                                    .border(1.dp, Ink, RoundedCornerShape(4.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked) {
                                    Text("✓", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                app.label,
                                color = Ink,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PerangkatScreen(snapshot: DeviceSnapshot?) {
    ScreenColumn {
        Header(snapshot, "Informasi phone")
        DeviceCard(snapshot)
        FullSpecCard(snapshot)
        MemoryCard(
            title = "RAM",
            usedBytes = snapshot?.let { (it.totalRamBytes - it.availableRamBytes).coerceAtLeast(0) } ?: 0,
            totalBytes = snapshot?.totalRamBytes ?: 0,
            availableBytes = snapshot?.availableRamBytes ?: 0,
            color = Blue,
        )
        MemoryCard(
            title = "PENYIMPANAN INTERNAL",
            usedBytes = snapshot?.let { (it.totalStorageBytes - it.availableStorageBytes).coerceAtLeast(0) } ?: 0,
            totalBytes = snapshot?.totalStorageBytes ?: 0,
            availableBytes = snapshot?.availableStorageBytes ?: 0,
            color = Mint,
        )
        CrashLogsCard()
    }
}

@Composable
private fun TrafficCard(history: List<TempSample>) {
    BrutalCard(color = Color.White, contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "TRAFIK SUHU / LIVE",
                color = Ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.3.sp,
            )
            Text(
                text = if (history.size >= 2) "${history.size} sampel · update tiap 2 detik" else "Mengumpulkan sampel…",
                color = Ink.copy(alpha = 0.6f),
                fontSize = 10.sp,
            )
            val chartShape = RoundedCornerShape(14.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(chartShape)
                    .background(Paper)
                    .border(1.dp, Ink.copy(alpha = 0.3f), chartShape),
                contentAlignment = Alignment.Center,
            ) {
                if (history.size < 2) {
                    Text("Menunggu data…", color = Ink.copy(alpha = 0.55f), fontSize = 11.sp)
                } else {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val values = history.flatMap { listOfNotNull(it.cpu, it.gpu, it.battery) }
                        val low = (values.minOrNull() ?: 30f) - 4f
                        val high = (values.maxOrNull() ?: 60f) + 4f
                        // Sumbu Y dikuantisasi kelipatan 10 derajat supaya tidak bergeser tiap sampel.
                        val minTemp = floor(low / 10f) * 10f
                        val maxTemp = ceil(high / 10f) * 10f
                        val gridColor = Ink.copy(alpha = 0.12f)
                        for (i in 1..3) {
                            val y = size.height * i / 4f
                            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                        }
                        drawTemperatureSeries(history, { it.cpu }, Blue, minTemp, maxTemp)
                        drawTemperatureSeries(history, { it.gpu }, Mint, minTemp, maxTemp)
                        drawTemperatureSeries(history, { it.battery }, Yellow, minTemp, maxTemp)
                    }
                }
            }
            TrafficLegend(history.lastOrNull())
        }
    }
}

private fun DrawScope.drawTemperatureSeries(
    history: List<TempSample>,
    valueOf: (TempSample) -> Float?,
    color: Color,
    minTemp: Float,
    maxTemp: Float,
) {
    val span = (maxTemp - minTemp).coerceAtLeast(1f)
    // Posisi tetap per sampel: data baru masuk di kanan, lama bergeser ke kiri.
    val stepX = size.width / (MAX_TEMP_SAMPLES - 1)
    val lastIndex = history.size - 1
    val segments = mutableListOf<List<Offset>>()
    var current = mutableListOf<Offset>()

    history.forEachIndexed { index, sample ->
        val value = valueOf(sample)
        if (value == null) {
            if (current.isNotEmpty()) {
                segments.add(current)
                current = mutableListOf()
            }
            return@forEachIndexed
        }
        val y = (size.height - ((value - minTemp) / span) * size.height).coerceIn(0f, size.height)
        current.add(Offset(size.width - (lastIndex - index) * stepX, y))
    }
    if (current.isNotEmpty()) segments.add(current)

    val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    segments.forEach { points ->
        if (points.size == 1) {
            drawCircle(color, radius = 2.dp.toPx(), center = points[0])
            return@forEach
        }
        val path = Path()
        path.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) {
            val previous = points[i - 1]
            val point = points[i]
            val mid = Offset((previous.x + point.x) / 2f, (previous.y + point.y) / 2f)
            path.quadraticBezierTo(previous.x, previous.y, mid.x, mid.y)
        }
        path.lineTo(points.last().x, points.last().y)
        drawPath(path, color, style = stroke)
    }
}

@Composable
private fun TrafficLegend(latest: TempSample?) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        LegendItem("CPU", latest?.cpu, Blue, Modifier.weight(1f))
        LegendItem("GPU", latest?.gpu, Mint, Modifier.weight(1f))
        LegendItem("BATERAI", latest?.battery, Yellow, Modifier.weight(1f))
    }
}

@Composable
private fun LegendItem(label: String, value: Float?, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Paper)
            .border(1.dp, Ink.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Spacer(Modifier.width(5.dp))
        Column {
            Text(label, color = Ink.copy(alpha = 0.65f), fontSize = 8.sp, fontWeight = FontWeight.Bold)
            Text(
                text = value?.let { String.format(Locale.US, "%.1f°", it) } ?: "N/A",
                color = Ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
            )
        }
    }
}

@Composable
private fun SensorListCard(snapshot: DeviceSnapshot?) {
    BrutalCard(color = Color(0xFFE5F0FF), contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("SENSOR LAINNYA", color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.3.sp)
            val sensors = snapshot?.otherTemperatures.orEmpty().take(6)
            if (sensors.isEmpty()) {
                Text(
                    "Belum ada sensor tambahan yang terbaca. Aktifkan Shizuku/root untuk membuka sensor vendor.",
                    color = Ink.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            } else {
                sensors.forEach { sensor ->
                    InfoLine(sensor.label, String.format(Locale.US, "%.1f°C", sensor.celsius))
                }
            }
        }
    }
}

@Composable
private fun FloatingBottomNav(
    current: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enter.animateTo(
            1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow,
            ),
        )
    }
    val shell = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(shell)
            .shadow(8.dp, shell)
            .background(Color.White.copy(alpha = 0.62f))
            .border(1.5.dp, Ink.copy(alpha = 0.7f), shell)
            .graphicsLayer {
                scaleX = enter.value
                scaleY = enter.value
                alpha = enter.value
            },
        contentAlignment = Alignment.Center,
    ) {
        // Lapisan burem di dalam navbar supaya kesan frosted glass terlihat.
        Box(modifier = Modifier.fillMaxWidth().height(80.dp).blur(14.dp)) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(Blue.copy(alpha = 0.35f)),
            )
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(70.dp)
                    .clip(CircleShape)
                    .background(Yellow.copy(alpha = 0.35f)),
            )
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(Mint.copy(alpha = 0.45f)),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.values().forEach { tab ->
                val active = tab == current
                val tabColor by animateColorAsState(
                    targetValue = if (active) Mint.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.42f),
                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    label = "tabColor",
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (active) 1.1f else 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                    label = "iconScale",
                )
                val tabShape = RoundedCornerShape(16.dp)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(tabShape)
                        .clickable { onSelect(tab) }
                        .background(tabColor)
                        .border(1.5.dp, Ink.copy(alpha = 0.7f), tabShape)
                        .padding(vertical = 6.dp, horizontal = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(if (active) Color.White else Paper.copy(alpha = 0.85f))
                            .border(1.5.dp, Ink.copy(alpha = 0.7f), CircleShape)
                            .graphicsLayer { scaleX = iconScale; scaleY = iconScale },
                        contentAlignment = Alignment.Center,
                    ) {
                        TabIcon(tab)
                    }
                    Text(tab.label, color = Ink, fontSize = 8.sp, fontWeight = FontWeight.Black, letterSpacing = 0.4.sp)
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: Tab) {
    when (tab) {
        Tab.LIVE -> Box(Modifier.size(12.dp).clip(CircleShape).background(Ink))
        Tab.SUHU -> Row(
            modifier = Modifier.height(12.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(Modifier.size(width = 3.dp, height = 6.dp).background(Ink))
            Box(Modifier.size(width = 3.dp, height = 9.dp).background(Ink))
            Box(Modifier.size(width = 3.dp, height = 12.dp).background(Ink))
        }
        Tab.PERANGKAT -> Column(
            modifier = Modifier
                .size(width = 12.dp, height = 10.dp)
                .border(1.5.dp, Ink, RoundedCornerShape(2.dp)),
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink))
        }
        Tab.THERMAL -> Column(
            modifier = Modifier.size(width = 12.dp, height = 12.dp),
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
            Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
            Box(Modifier.fillMaxWidth().height(2.dp).background(Ink))
        }
    }
}

@Composable
private fun ShizukuAccessCard(status: String, connected: Boolean, connect: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .border(2.dp, Ink, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("AKSES SENSOR LANJUTAN", color = Ink, fontWeight = FontWeight.Black, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            ShizukuConnectionBadge(connected)
        }
        Text(status, color = Ink.copy(alpha = 0.72f), fontSize = 12.sp)
        if (!connected) {
            Button(onClick = connect, modifier = Modifier.fillMaxWidth()) {
                Text("Sambungkan Shizuku")
            }
        }
        Text(
            text = if (connected) {
                "Shizuku aktif. Pembacaan sensor lanjutan berjalan otomatis. Mode root/Sui bisa membuka sensor tambahan."
            } else {
                "Shizuku tersambung otomatis saat aplikasi dibuka. Izin hanya perlu disetujui sekali saat pertama kali. Tombol di atas dipakai untuk menyambung ulang jika Shizuku baru dijalankan. Mode root/Sui bisa membuka sensor tambahan."
            },
            color = Ink.copy(alpha = 0.58f),
            fontSize = 10.sp,
            lineHeight = 14.sp,
        )
    }
}

@Composable
private fun ShizukuConnectionBadge(connected: Boolean) {
    val badgeColor = if (connected) Mint else Color(0xFFE8E3DA)
    val dotColor = if (connected) Color(0xFF2F9E6B) else Ink.copy(alpha = 0.4f)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(badgeColor)
            .border(1.dp, Ink, RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(dotColor, CircleShape))
        Spacer(Modifier.width(5.dp))
        Text(
            text = if (connected) "SHIZUKU ON" else "SHIZUKU OFF",
            color = Ink,
            fontSize = 9.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.5.sp,
        )
    }
}

@Composable
private fun Header(snapshot: DeviceSnapshot?, title: String = "Phone health") {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "DEVICE PULSE  /  LIVE",
                color = Ink.copy(alpha = 0.65f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = title,
                color = Ink,
                fontSize = 32.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-1.2).sp,
            )
            Text(
                text = snapshot?.model ?: "Membaca perangkat…",
                color = Ink.copy(alpha = 0.72f),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(56.dp)
                .shadow(4.dp, CircleShape)
                .clip(CircleShape)
                .background(Yellow)
                .border(2.dp, Ink, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("↗", color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun TemperatureCard(snapshot: DeviceSnapshot?) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(7.dp, shape)
            .clip(shape)
            .background(
                Brush.linearGradient(listOf(Color(0xFFB9D1FF), Color(0xFFE5F0FF), Color(0xFFBDEBDD))),
            )
            .border(2.dp, Ink, shape)
            .padding(18.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 2.dp)
                .size(104.dp)
                .blur(18.dp)
                .background(Color.White.copy(alpha = 0.72f), CircleShape),
        )
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column {
                    Text("THERMAL MONITOR", fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp, color = Ink)
                    Spacer(Modifier.height(4.dp))
                    Text(snapshot?.thermalStatus ?: "Mengambil status…", fontSize = 14.sp, color = Ink.copy(alpha = 0.75f))
                }
                Text(
                    text = snapshot?.batteryPercent?.let { "$it%" } ?: "--",
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.48f))
                        .border(1.dp, Ink.copy(alpha = 0.35f), RoundedCornerShape(50))
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    color = Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                TempTile("CPU", snapshot?.cpuCelsius, Blue, Modifier.weight(1f))
                TempTile("GPU", snapshot?.gpuCelsius, Mint, Modifier.weight(1f))
                TempTile("BATERAI", snapshot?.batteryCelsius, Yellow, Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(if (snapshot?.isCharging == true) Coral else Ink.copy(alpha = 0.55f), CircleShape))
                Spacer(Modifier.width(7.dp))
                Text(
                    text = if (snapshot?.isCharging == true) "Sedang mengisi daya" else "Tidak sedang mengisi daya",
                    fontSize = 12.sp,
                    color = Ink.copy(alpha = 0.75f),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = snapshot?.sampledAtMillis?.let { "${timeLabel(it)}" } ?: "--:--",
                    fontSize = 11.sp,
                    color = Ink.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun TempTile(label: String, value: Float?, tint: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.38f))
            .border(1.dp, Ink.copy(alpha = 0.28f), RoundedCornerShape(18.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        Box(Modifier.size(8.dp).background(tint, CircleShape).border(1.dp, Ink.copy(alpha = 0.3f), CircleShape))
        Spacer(Modifier.height(9.dp))
        Text(
            text = value?.let { String.format(Locale.US, "%.1f°", it) } ?: "N/A",
            color = Ink,
            fontSize = 21.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
        Text(label, color = Ink.copy(alpha = 0.67f), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        if (value == null) {
            Text("sensor dibatasi", color = Ink.copy(alpha = 0.55f), fontSize = 8.sp, maxLines = 1)
        }
    }
}

@Composable
private fun MemoryCard(
    title: String,
    usedBytes: Long,
    totalBytes: Long,
    availableBytes: Long,
    color: Color,
) {
    val progress = if (totalBytes > 0) (usedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    BrutalCard(color = Color.White, contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.3.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (totalBytes > 0) "${(progress * 100).toInt()}%" else "--",
                    color = Ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(13.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Ink)
                    .padding(2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .background(color),
                )
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "${formatSize(usedBytes)} / ${formatSize(totalBytes)}",
                    color = Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text("${formatSize(availableBytes)} bebas", color = Ink.copy(alpha = 0.65f), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun DeviceCard(snapshot: DeviceSnapshot?) {
    BrutalCard(color = Color(0xFFFFE8E1), contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("PERANGKAT", color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.3.sp)
            InfoLine("Model", snapshot?.model ?: "Membaca…")
            InfoLine("Android", snapshot?.let { "${it.androidVersion}  ·  API ${it.apiLevel}" } ?: "--")
            InfoLine("Kondisi termal", snapshot?.thermalStatus ?: "--")
            snapshot?.thermalHeadroom?.let { headroom ->
                InfoLine("Thermal headroom", String.format(Locale.US, "%.2f", headroom))
            }
            snapshot?.otherTemperatures?.take(3)?.forEach { sensor ->
                InfoLine(sensor.label, String.format(Locale.US, "%.1f°C", sensor.celsius))
            }
        }
    }
}

@Composable
private fun BackgroundAppsCard(snapshot: DeviceSnapshot?) {
    BrutalCard(color = Color(0xFFE8E3DA), contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "APLIKASI DI LATAR BELAKANG",
                color = Ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.3.sp,
            )
            val apps = snapshot?.backgroundApps.orEmpty()
            if (apps.isEmpty()) {
                Text(
                    "Tidak ada proses latar belakang yang terbaca.",
                    color = Ink.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                )
            } else {
                apps.forEach { app ->
                    InfoLine(
                        label = "${app.label}  ·  ${app.state}",
                        value = app.memoryMb?.let { String.format(Locale.US, "%.1f MB", it) }
                            ?: "PID ${app.pid}",
                    )
                }
            }
        }
    }
}

@Composable
private fun CpuAppsCard(snapshot: DeviceSnapshot?) {
    BrutalCard(color = Color(0xFFFFE8E1), contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "APLIKASI PENGGUNA CPU",
                color = Ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.3.sp,
            )
            Text(
                "Dari dumpsys cpuinfo lewat Shizuku. Android tidak mengekspos pemakaian GPU per aplikasi.",
                color = Ink.copy(alpha = 0.62f),
                fontSize = 10.sp,
                lineHeight = 14.sp,
            )
            val apps = snapshot?.cpuApps.orEmpty()
            if (apps.isEmpty()) {
                Text(
                    "Belum ada proses tercatat dari cpuinfo.",
                    color = Ink.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                )
            } else {
                apps.forEach { app ->
                    InfoLine(app.label, String.format(Locale.US, "%.1f%%", app.percent))
                }
            }
        }
    }
}

@Composable
private fun FullSpecCard(snapshot: DeviceSnapshot?) {
    BrutalCard(color = Color(0xFFE5F0FF), contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "SPESIFIKASI LENGKAP",
                color = Ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.3.sp,
            )
            val details = snapshot?.details.orEmpty()
            if (details.isEmpty()) {
                Text("Membaca informasi perangkat…", color = Ink.copy(alpha = 0.65f), fontSize = 11.sp)
            } else {
                details.forEach { detail -> InfoLine(detail.label, detail.value) }
            }
        }
    }
}

@Composable
private fun CrashLogsCard() {
    BrutalCard(color = Color(0xFFFFD84D), contentPadding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("CRASH LOGS  /  AUTO", color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.3.sp)
            Text(
                text = "File disimpan ke Download/Log Crash Dev saat aplikasi crash. Log ANR/native yang tersedia dari Android ikut dikumpulkan saat aplikasi dibuka lagi.",
                color = Ink.copy(alpha = 0.78f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
    }
}

@Composable
private fun BrutalCard(
    color: Color,
    contentPadding: androidx.compose.ui.unit.Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(5.dp, shape)
            .clip(shape)
            .background(color)
            .border(2.dp, Ink, shape)
            .padding(contentPadding),
        content = content,
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Ink.copy(alpha = 0.66f), fontSize = 12.sp)
        Spacer(Modifier.width(14.dp))
        Text(value, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun formatSize(bytes: Long): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (bytes > 0) DeviceSnapshot.formatBytes(context, bytes) else "--"
}

private fun timeLabel(timeMillis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timeMillis))
