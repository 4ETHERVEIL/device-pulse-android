package dev.logcrash.devicepulse

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                    Dashboard(
                        shizukuStatus = shizukuStatus.value,
                        shizukuConnected = shizukuConnected.value,
                        connectShizuku = thermalBridge::connect,
                        readPrivilegedThermalInfo = thermalBridge::readTemperatures,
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
private fun Dashboard(
    shizukuStatus: String,
    shizukuConnected: Boolean,
    connectShizuku: () -> Unit,
    readPrivilegedThermalInfo: () -> String?,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var snapshot by remember { mutableStateOf<DeviceSnapshot?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) {
                DeviceSnapshot.read(context, readPrivilegedThermalInfo())
            }
            delay(2_000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Paper)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(snapshot)
        TemperatureCard(snapshot)
        ShizukuAccessCard(shizukuStatus, shizukuConnected, connectShizuku)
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
        DeviceCard(snapshot)
        CrashLogsCard()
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
private fun Header(snapshot: DeviceSnapshot?) {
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
                text = "Phone health",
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
