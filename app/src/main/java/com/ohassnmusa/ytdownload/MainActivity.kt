package com.ohassnmusa.ytdownload

import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val Background = Color(0xFF080C09)
private val SurfaceDark = Color(0xFF151E18)
private val Emerald = Color(0xFF00C781)
private val Muted = Color(0xFFA5B2AA)

private data class QualityChoice(
    val height: Int,
    val label: String,
    val formatSelector: String,
    val estimatedBytes: Long
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { YTDownloadScreen() }
    }
}

@Composable
private fun YTDownloadScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("ألصق رابط فيديو YouTube للبدء") }
    var video by remember { mutableStateOf<VideoInfo?>(null) }
    var choices by remember { mutableStateOf<List<QualityChoice>>(emptyList()) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressLine by remember { mutableStateOf("") }
    var engineReady by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            withContext(Dispatchers.IO) {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
            }
            engineReady = true
            status = "محرك التنزيل جاهز. ألصق رابط فيديو YouTube."
        } catch (e: Exception) {
            status = "تعذر تهيئة محرك التنزيل: ${friendlyError(e)}"
        }
    }

    fun inspectVideo() {
        val cleanUrl = url.trim()
        if (!engineReady) { status = "محرك التنزيل لا يزال قيد التهيئة أو تعذر تشغيله."; return }
        if (!(cleanUrl.contains("youtube.com") || cleanUrl.contains("youtu.be"))) {
            status = "يرجى إدخال رابط YouTube صحيح."
            return
        }
        busy = true
        video = null
        choices = emptyList()
        selected = null
        status = "جارٍ فحص الفيديو واستخراج التنسيقات..."
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().getInfo(cleanUrl)
                }
                val found = buildSmallestChoices(info)
                video = info
                choices = found
                selected = found.firstOrNull()?.height
                status = if (found.isEmpty()) {
                    "لم نعثر على دقات قابلة للتنزيل بحجم معروف."
                } else {
                    "تم العثور على ${found.size} دقة متاحة."
                }
            } catch (e: Exception) {
                status = "تعذر فحص الفيديو: ${friendlyError(e)}"
            } finally {
                busy = false
            }
        }
    }

    fun startDownload(choice: QualityChoice) {
        val info = video ?: return
        busy = true
        progress = 0f
        progressLine = "بدء التنزيل..."
        status = "جارٍ تنزيل ${choice.label}..."
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val folder = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "YT Download")
                    if (!folder.exists() && !folder.mkdirs()) error("تعذر إنشاء مجلد التنزيل")
                    val safeTitle = (info.title ?: "video").replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val request = YoutubeDLRequest(info.webpageUrl ?: url.trim())
                    request.addOption("-f", choice.formatSelector)
                    request.addOption("-o", File(folder, "$safeTitle.%(ext)s").absolutePath)
                    request.addOption("--no-mtime")
                    request.addOption("--newline")
                    request.addOption("--no-playlist")
                    YoutubeDL.getInstance().execute(request, "download-${choice.height}") { pct, _, line ->
                        progress = pct.coerceIn(0f, 100f)
                        progressLine = line.take(180)
                    }
                    folder.absolutePath
                }
                progress = 100f
                status = "اكتمل التنزيل. مكان الملف: $result"
            } catch (e: Exception) {
                status = "فشل التنزيل: ${friendlyError(e)}"
            } finally {
                busy = false
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Emerald, background = Background, surface = SurfaceDark)) {
        Surface(Modifier.fillMaxSize(), color = Background) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).background(Emerald, RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Download, null, tint = Background)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("YT DOWNLOAD", fontSize = 21.sp, fontWeight = FontWeight.Black, color = Color.White)
                        Text("تنزيل الفيديوهات بسهولة", color = Muted, fontSize = 12.sp)
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(22.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("رابط الفيديو", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        OutlinedTextField(
                            value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("https://youtube.com/watch?v=...") },
                            leadingIcon = { Icon(Icons.Default.Link, null, tint = Emerald) },
                            singleLine = true, shape = RoundedCornerShape(14.dp)
                        )
                        Button(
                            onClick = { inspectVideo() },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Emerald),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text(if (busy) "يرجى الانتظار..." else "فحص الرابط", color = Background, fontWeight = FontWeight.Bold) }
                        Text(status, color = Muted, fontSize = 13.sp)
                    }
                }
                video?.let { info ->
                    Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(info.title ?: "فيديو YouTube", color = Color.White, fontWeight = FontWeight.Bold)
                            Text("القناة: ${info.uploader ?: "غير معروفة"}", color = Muted, fontSize = 12.sp)
                            Text("المدة: ${formatDuration(info.duration)}", color = Muted, fontSize = 12.sp)
                        }
                    }
                }
                if (choices.isNotEmpty()) {
                    Text("الجودات المتاحة — أصغر حجم أصلي", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("يتم اختيار أقل حجم معروف لكل دقة. لا يعاد ضغط الفيديو؛ وقد يختلف الحجم النهائي قليلاً بعد دمج الصوت.", color = Muted, fontSize = 12.sp)
                    choices.forEach { choice ->
                        Row(
                            Modifier.fillMaxWidth()
                                .background(if (selected == choice.height) Color(0xFF183D2C) else SurfaceDark, RoundedCornerShape(14.dp))
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(choice.label, color = Color.White, fontWeight = FontWeight.Bold)
                                Text(formatSize(choice.estimatedBytes), color = Muted, fontSize = 12.sp)
                            }
                            RadioButton(selected == choice.height, onClick = { selected = choice.height }, colors = RadioButtonDefaults.colors(selectedColor = Emerald))
                            Button(
                                onClick = { startDownload(choice) },
                                enabled = !busy,
                                colors = ButtonDefaults.buttonColors(containerColor = Emerald)
                            ) { Text("تنزيل", color = Background) }
                        }
                    }
                }
                if (busy && progress > 0f) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth(), color = Emerald)
                    Text("${progress.toInt()}%  $progressLine", color = Muted, fontSize = 12.sp)
                }
                Text("YT Download • 1.1.0", color = Muted, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}

private fun buildSmallestChoices(info: VideoInfo): List<QualityChoice> {
    val formats = info.formats ?: return emptyList()
    val audioFormats = formats.filter {
        it.vcodec == "none" && it.acodec != null && it.acodec != "none" && formatSizeBytes(it) > 0
    }
    val smallestAudio = audioFormats.minByOrNull { formatSizeBytes(it) }
    val result = mutableListOf<QualityChoice>()
    for (height in listOf(1080, 720, 480, 360, 240, 144)) {
        val candidates = mutableListOf<QualityChoice>()
        formats.filter { it.height == height && it.vcodec != null && it.vcodec != "none" && !it.formatId.isNullOrBlank() }
            .forEach { format ->
                val videoSize = formatSizeBytes(format)
                if (videoSize <= 0) return@forEach
                val hasAudio = format.acodec != null && format.acodec != "none"
                if (hasAudio) {
                    candidates += QualityChoice(height, "${height}p", format.formatId!!, videoSize)
                } else if (smallestAudio != null) {
                    val audioSize = formatSizeBytes(smallestAudio)
                    candidates += QualityChoice(height, "${height}p", "${format.formatId}+${smallestAudio.formatId}", videoSize + audioSize)
                }
            }
        candidates.minByOrNull { it.estimatedBytes }?.let { result += it }
    }
    return result
}

private fun formatSizeBytes(format: VideoFormat): Long =
    format.fileSize.takeIf { it > 0 } ?: format.fileSizeApproximate.takeIf { it > 0 } ?: 0L

private fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "الحجم غير معروف"
    val mb = bytes / 1024.0 / 1024.0
    return if (mb >= 1024) String.format(Locale.US, "%.2f GB", mb / 1024) else String.format(Locale.US, "%.1f MB", mb)
}

private fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "غير معروفة"
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun friendlyError(error: Throwable): String =
    (error.message ?: error.javaClass.simpleName).lineSequence().firstOrNull()?.take(220) ?: "خطأ غير معروف"
