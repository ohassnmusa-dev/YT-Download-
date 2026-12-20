package com.ohassnmusa.ytdownload

import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.provider.MediaStore
import android.media.MediaPlayer
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaCodec
import android.media.MediaFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.VideoView
import android.widget.MediaController
import coil.compose.AsyncImage
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Close
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo as YtDlpVideoInfo
import com.ohassnmusa.ytdownload.engine.EngineVideoInfo
import com.ohassnmusa.ytdownload.engine.ReferenceYoutubeEngine
import com.ohassnmusa.ytdownload.engine.ReferenceDownloadEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

private val Background = Color(0xFF080C09)
private val SurfaceDark = Color(0xFF151E18)
private val Emerald = Color(0xFF00C781)
private val Muted = Color(0xFFA5B2AA)
private const val DOWNLOAD_PROCESS_ID = "yt-download-active"
private const val VIDEO_INFO_PROCESS_ID = "yt-video-info-active"
private const val VIDEO_SEARCH_PROCESS_ID = "yt-video-search-active"

private data class AppVideoFormat(
    val formatId: String,
    val height: Int,
    val vcodec: String?,
    val acodec: String?,
    val fileSize: Long,
    val fileSizeApproximate: Long,
    val tbr: Double,
    val abr: Double,
    val directUrl: String?,
    val extension: String,
    val audioOnly: Boolean
)

private data class AppVideoInfo(
    val title: String?,
    val webpageUrl: String?,
    val thumbnail: String?,
    val uploader: String?,
    val duration: Int,
    val formats: List<AppVideoFormat>?
)

private fun YtDlpVideoInfo.toAppVideoInfo(fallbackUrl: String) = AppVideoInfo(
    title = title,
    webpageUrl = webpageUrl?.takeIf { it.startsWith("http") } ?: fallbackUrl,
    thumbnail = thumbnail,
    uploader = uploader,
    duration = duration,
    formats = formats?.map { format ->
        AppVideoFormat(
            formatId = format.formatId.orEmpty(),
            height = format.height,
            vcodec = format.vcodec,
            acodec = format.acodec,
            fileSize = format.fileSize,
            fileSizeApproximate = format.fileSizeApproximate,
            tbr = format.tbr.toDouble(),
            abr = format.abr.toDouble(),
            directUrl = null,
            extension = "mp4",
            audioOnly = format.vcodec == "none"
        )
    }
)

private fun EngineVideoInfo.toAppVideoInfo() = AppVideoInfo(
    title = title,
    webpageUrl = webpageUrl,
    thumbnail = thumbnail,
    uploader = uploader,
    duration = durationSeconds,
    formats = formats.map { format ->
        val bitrateKbps = format.bitrateBitsPerSecond / 1000.0
        AppVideoFormat(
            formatId = format.formatId,
            height = format.height,
            vcodec = format.vcodec,
            acodec = format.acodec,
            fileSize = format.sizeBytes,
            fileSizeApproximate = 0L,
            tbr = if (format.audioOnly) 0.0 else bitrateKbps,
            abr = if (format.audioOnly) bitrateKbps else 0.0,
            directUrl = format.directUrl,
            extension = format.extension,
            audioOnly = format.audioOnly
        )
    }
)

private data class QualityChoice(
    val height: Int,
    val label: String,
    val formatSelector: String,
    val estimatedBytes: Long,
    val approximateSize: Boolean = false
)

private data class VideoSearchResult(
    val title: String,
    val url: String,
    val thumbnail: String?,
    val uploader: String,
    val duration: Int
)

private data class FormatSizeEstimate(val bytes: Long, val approximate: Boolean)

private data class DownloadedFile(val file: File, val uri: Uri = Uri.fromFile(file), val displayName: String = file.name, val sizeBytes: Long = file.length(), val mediaKind: String = "file")

private class DownloadTask(
    val id: String, val title: String, val thumbnail: String?, val sourceUrl: String,
    val formatSelector: String, val qualityLabel: String, val estimatedBytes: Long, val height: Int
) {
    var state by mutableStateOf("queued")
    var progress by mutableFloatStateOf(0f)
    var detail by mutableStateOf("في قائمة الانتظار")
    val pauseRequested = AtomicBoolean(false)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { YTDownloadScreen() }
    }
}

@Composable
private fun YTDownloadScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf("home") }
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("ألصق رابط فيديو YouTube للبدء") }
    var video by remember { mutableStateOf<AppVideoInfo?>(null) }
    var choices by remember { mutableStateOf<List<QualityChoice>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<VideoSearchResult>>(emptyList()) }
    val prefetchedVideoInfo = remember { mutableStateMapOf<String, Pair<AppVideoInfo, List<QualityChoice>>>() }
    val prefetchJobs = remember { mutableMapOf<String, Job>() }
    val prefetchSemaphore = remember { Semaphore(3) }
    var openFormatsAfterInspect by remember { mutableStateOf(false) }
    var inspectRequestId by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var showFormatsDialog by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressLine by remember { mutableStateOf("") }
    var engineReady by remember { mutableStateOf(false) }
    var referenceEngineReady by remember { mutableStateOf(false) }
    var ytDlpFallbackReady by remember { mutableStateOf(false) }
    val referenceDownloader = remember(context) { ReferenceDownloadEngine(context) }
    var engineVersion by remember { mutableStateOf("جارٍ التحقق...") }
    var files by remember { mutableStateOf<List<DownloadedFile>>(emptyList()) }
    val downloadTasks = remember { mutableStateListOf<DownloadTask>() }
    val downloadJobs = remember { mutableMapOf<String, Job>() }
    val downloadSemaphore = remember { Semaphore(2) }
    var fileSection by remember { mutableStateOf("video") }
    var fileSearch by remember { mutableStateOf("") }
    var fileSort by remember { mutableStateOf("newest") }
    var selectedMedia by remember { mutableStateOf<DownloadedFile?>(null) }
    var audioIsPlaying by remember { mutableStateOf(false) }
    var videoIsPlaying by remember { mutableStateOf(true) }
    var videoResumePosition by remember { mutableIntStateOf(0) }
    var videoPosition by remember { mutableIntStateOf(0) }
    var videoDuration by remember { mutableIntStateOf(0) }
    var showPlayerControls by remember { mutableStateOf(true) }
    var showBrightnessPanel by remember { mutableStateOf(false) }
    var playerLocked by remember { mutableStateOf(false) }
    var videoSpeed by remember { mutableFloatStateOf(1f) }
    var activeVideoPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }
    var conversionBusy by remember { mutableStateOf(false) }
    var conversionStatus by remember { mutableStateOf("") }
    var conversionInput by remember { mutableStateOf<Uri?>(null) }
    val conversionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { conversionInput = uri; conversionStatus = "تم اختيار الفيديو / Video selected" } }
    var activeAudioUri by remember { mutableStateOf<Uri?>(null) }
    var playerBrightness by remember { mutableFloatStateOf(0.75f) }
    var videoLandscape by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    val prefs = remember { context.getSharedPreferences("yt_download_preferences", android.content.Context.MODE_PRIVATE) }
    var selectedTheme by remember { mutableStateOf(prefs.getString("theme", "emerald") ?: "emerald") }
    var buttonColor by remember { mutableStateOf(prefs.getString("button_color", "green") ?: "green") }
    var language by remember { mutableStateOf(prefs.getString("language", "ar") ?: "ar") }
    fun tr(ar: String, en: String) = if (language == "ar") ar else en

    var cookieStatus by remember { mutableStateOf(if (CookieVault.hasCookies(prefs)) tr("ملف Cookies محفوظ ومشفّر", "Encrypted cookies saved") else tr("لم تتم إضافة Cookies", "No cookies imported")) }
    val cookieLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Cannot read file")
                    require(raw.contains("# Netscape HTTP Cookie File") || raw.contains("# HTTP Cookie File")) { "Invalid cookies.txt format" }
                    CookieVault.save(prefs, raw)
                }
                cookieStatus = tr("تم حفظ Cookies مشفّرة.", "Cookies encrypted and saved.")
            } catch (e: Exception) { cookieStatus = friendlyError(e) }
        }
    }
    val accent = when (selectedTheme) { "ocean" -> Color(0xFF269DFF); "purple" -> Color(0xFFB388FF); "light" -> Color(0xFF168A55); else -> Color(0xFF00C781) }
    val pageBackground = if (selectedTheme == "light") Color(0xFFF3F7F4) else when (selectedTheme) { "ocean" -> Color(0xFF071321); "purple" -> Color(0xFF130D1D); else -> Background }
    val panelColor = if (selectedTheme == "light") Color.White else when (selectedTheme) { "ocean" -> Color(0xFF10263D); "purple" -> Color(0xFF251936); else -> SurfaceDark }
    val foreground = if (selectedTheme == "light") Color(0xFF17231C) else Color.White
    val mutedText = if (selectedTheme == "light") Color(0xFF64736A) else Muted
    val buttonAccent = when (buttonColor) { "blue" -> Color(0xFF287BFF); "red" -> Color(0xFFE53945); else -> Color(0xFF13B86A) }
    fun saveAppearance() { prefs.edit().putString("theme", selectedTheme).putString("button_color", buttonColor).putString("language", language).apply() }

    fun downloadFolder(): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
        "YT Download"
    )

    fun saveCompletedHistory() {
        // Persist every task so paused/queued downloads survive process death and device restarts.
        val history = JSONArray()
        downloadTasks.forEach { task ->
            history.put(JSONObject().apply {
                put("id", task.id)
                put("title", task.title)
                put("thumbnail", task.thumbnail ?: "")
                put("sourceUrl", task.sourceUrl)
                put("formatSelector", task.formatSelector)
                put("qualityLabel", task.qualityLabel)
                put("estimatedBytes", task.estimatedBytes)
                put("height", task.height)
                put("detail", task.detail)
                put("state", task.state)
                put("progress", task.progress.toDouble())
            })
        }
        prefs.edit().putString("download_tasks_history", history.toString()).apply()
    }

    fun restoreCompletedHistory() {
        val storedTasks = prefs.getString("download_tasks_history", null)
        val raw = storedTasks ?: prefs.getString("completed_download_history", null) ?: return
        val legacyHistory = storedTasks == null
        runCatching {
            val history = JSONArray(raw)
            for (i in 0 until history.length()) {
                val item = history.getJSONObject(i)
                val id = item.getString("id")
                if (downloadTasks.any { it.id == id }) continue
                val task = DownloadTask(id, item.getString("title"),
                    item.optString("thumbnail").takeIf { it.isNotBlank() }, item.getString("sourceUrl"),
                    item.getString("formatSelector"), item.getString("qualityLabel"),
                    item.optLong("estimatedBytes"), item.optInt("height"))
                val savedState = item.optString("state", if (legacyHistory) "completed" else "paused")
                task.state = when (savedState) {
                    "completed" -> "completed"
                    "failed" -> "failed"
                    "cancelled" -> "cancelled"
                    else -> "paused"
                }
                task.progress = if (task.state == "completed") 100f else item.optDouble("progress", 0.0).toFloat().coerceIn(0f, 99f)
                task.detail = when (task.state) {
                    "completed" -> item.optString("detail", "اكتمل التنزيل")
                    "failed" -> item.optString("detail", "فشل التنزيل")
                    "cancelled" -> item.optString("detail", "تم إلغاء التنزيل")
                    else -> "تمت استعادة المهمة بعد إعادة التشغيل — اضغط استمرار"
                }
                downloadTasks.add(task)
            }
            if (legacyHistory) saveCompletedHistory()
        }
    }

    fun publishVideoToGallery(source: File, audioOnly: Boolean = false): Uri? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val extension = source.extension.lowercase(Locale.ROOT)
        val audio = audioOnly || extension in setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac")
        val mime = when (extension) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "mp3" -> "audio/mpeg"
            "opus" -> "audio/opus"
            "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            else -> if (audio) "audio/*" else "video/*"
        }
        val collection = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val relativePath = (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/YT Download"
        val values = android.content.ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: return null
        try {
            context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: error("تعذر فتح ملف الوجهة")
            val ready = android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, ready, null, null)
            source.delete()
            return uri
        } catch (e: Exception) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw e
        }
    }

    fun refreshFiles() {        val found = mutableListOf<DownloadedFile>()
        downloadFolder().listFiles()?.filter { it.isFile && it.length() > 0L }?.forEach { file -> val ext = file.extension.lowercase(Locale.ROOT); val kind = if (ext in setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac")) "audio" else if (ext in setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp")) "video" else "file"; found.add(DownloadedFile(file, mediaKind = kind)) }
        val videoPermission = context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val audioPermission = context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val legacyPermission = android.os.Build.VERSION.SDK_INT <= 32 && context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val collections = mutableListOf<Pair<Uri, String>>()
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            collections.add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "video")
            collections.add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "audio")
        } else if (videoPermission || audioPermission || legacyPermission) {
            if (videoPermission || legacyPermission) collections.add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "video")
            if (audioPermission || legacyPermission) collections.add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "audio")
        }
        if (collections.isNotEmpty()) {
            collections.forEach { (collection, kind) ->
                runCatching {
                    // Query the full device media collection, not only YT Download folders.
                    context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATA), null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                        val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                        val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                        while (cursor.moveToNext()) {
                            val mediaUri = android.content.ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                            val name = cursor.getString(nameCol) ?: "media"
                            val size = cursor.getLong(sizeCol)
                            val filePath = if (dataCol >= 0) cursor.getString(dataCol) else null
                            found.add(DownloadedFile(File(filePath ?: name), mediaUri, name, size, kind))
                        }
                    }
                }
            }
        }
        files = found.distinctBy { it.uri.toString() }.sortedByDescending { it.file.lastModified() }
    }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshFiles() }
    fun requestMediaAccess() {
        val permissions = if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO, android.Manifest.permission.READ_MEDIA_AUDIO) else arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        mediaPermissionLauncher.launch(permissions)
    }
    fun convertSelectedVideoToM4a() {
        val inputUri = conversionInput ?: return
        if (conversionBusy) return
        conversionBusy = true
        conversionStatus = tr("جارٍ استخراج الصوت...", "Extracting audio...")
        scope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    val folder = downloadFolder()
                    if (!folder.exists() && !folder.mkdirs()) error("Cannot create output folder")
                    val target = File(folder, "Audio-${System.currentTimeMillis()}.m4a")
                    val extractor = MediaExtractor()
                    var muxer: MediaMuxer? = null
                    try {
                        extractor.setDataSource(context, inputUri, null)
                        val audioTrack = (0 until extractor.trackCount).firstOrNull { index -> extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: error("No audio track found")
                        val format = extractor.getTrackFormat(audioTrack)
                        val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                        if (mime != MediaFormat.MIMETYPE_AUDIO_AAC) error("This version supports AAC audio tracks for M4A output")
                        muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        val outputTrack = muxer.addTrack(format)
                        extractor.selectTrack(audioTrack)
                        muxer.start()
                        val buffer = java.nio.ByteBuffer.allocate(1024 * 1024)
                        val info = MediaCodec.BufferInfo()
                        while (true) {
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) break
                            info.offset = 0
                            info.size = size
                            info.presentationTimeUs = extractor.sampleTime
                            info.flags = extractor.sampleFlags
                            muxer.writeSampleData(outputTrack, buffer, info)
                            extractor.advance()
                        }
                        target
                    } catch (e: Exception) { target.delete(); throw e }
                    finally { runCatching { muxer?.stop() }; runCatching { muxer?.release() }; extractor.release() }
                }
                conversionStatus = tr("تم حفظ الصوت: ", "Audio saved: ") + output.name
                refreshFiles()
            } catch (e: Exception) { conversionStatus = tr("تعذر التحويل: ", "Conversion failed: ") + friendlyError(e) }
            finally { conversionBusy = false }
        }
    }
    LaunchedEffect(Unit) {
        restoreCompletedHistory()

        val newPipeInit = runCatching {
            withContext(Dispatchers.IO) { ReferenceYoutubeEngine.initialize(prefs) }
        }
        referenceEngineReady = newPipeInit.isSuccess

        val ytDlpInit = runCatching {
            withContext(Dispatchers.IO) {
                YoutubeDL.getInstance().init(context.applicationContext)
            }
        }
        val ffmpegInit = runCatching {
            withContext(Dispatchers.IO) { FFmpeg.getInstance().init(context.applicationContext) }
        }
        ytDlpFallbackReady = ytDlpInit.isSuccess
        engineReady = referenceEngineReady || ytDlpFallbackReady

        val ytDlpVersion = if (ytDlpFallbackReady) {
            runCatching {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().versionName(context.applicationContext) ?: "available"
                }
            }.getOrDefault("available")
        } else {
            "fallback unavailable"
        }

        engineVersion = "NewPipe 0.27.1 • yt-dlp $ytDlpVersion • FFmpeg ${if (ffmpegInit.isSuccess) "ready" else "unavailable"}"
        status = if (engineReady) {
            "NewPipe جاهز للبحث والاستخراج، مع مسار yt-dlp احتياطي عند الحاجة."
        } else {
            val error = newPipeInit.exceptionOrNull() ?: ytDlpInit.exceptionOrNull()
            "تعذر تهيئة محركي الاستخراج: ${error?.let { friendlyError(it) } ?: "Unknown engine error"}"
        }
        refreshFiles()
    }

    suspend fun fetchVideoInfo(videoUrl: String, processId: String): Pair<AppVideoInfo, List<QualityChoice>> =
        withContext(Dispatchers.IO) {
            if (referenceEngineReady) {
                val nativeInfo = runCatching {
                    ReferenceYoutubeEngine.getVideoInfo(videoUrl, prefs).toAppVideoInfo()
                }.getOrNull()
                if (nativeInfo?.formats?.any { it.directUrl != null } == true) {
                    return@withContext nativeInfo to buildSmallestChoices(nativeInfo)
                }
            }

            if (!ytDlpFallbackReady) {
                error("تعذر استخراج بيانات الفيديو عبر NewPipe ولا يتوفر مسار احتياطي")
            }

            val cf = CookieVault.temporaryFile(context, prefs)
            try {
                val request = YoutubeDLRequest(videoUrl).apply {
                    addOption("--dump-single-json")
                    addOption("--no-playlist")
                    addOption("--skip-download")
                    addOption("--no-warnings")
                    addOption("--no-check-formats")
                    addOption("--socket-timeout", "15")
                    addOption("--extractor-retries", "1")
                    if (cf != null) addOption("--cookies", cf.absolutePath)
                }
                val response = YoutubeDL.getInstance().execute(request, processId)
                val rawInfo = YoutubeDL.objectMapper.readValue(response.out, YtDlpVideoInfo::class.java)
                val appInfo = rawInfo.toAppVideoInfo(videoUrl)
                appInfo to buildSmallestChoices(appInfo)
            } finally {
                cf?.delete()
            }
        }

    fun inspectVideo(input: String = url, showFormatsOnComplete: Boolean = false) {
        val queryOrUrl = input.trim()
        val host = runCatching { Uri.parse(queryOrUrl).host?.lowercase(Locale.ROOT) }.getOrNull()
        val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "www.youtube-nocookie.com")
        val isYoutubeLink = host in youtubeHosts
        val looksLikeWebUrl = queryOrUrl.contains("://") || queryOrUrl.startsWith("www.", ignoreCase = true)
        if (!engineReady) { status = "محرك التنزيل لا يزال قيد التهيئة أو تعذر تشغيله."; return }
        if (queryOrUrl.length < 2) { status = "اكتب اسم فيديو أو ألصق رابط YouTube."; return }
        if (looksLikeWebUrl && !isYoutubeLink) {
            status = "يدعم البحث والتحميل روابط YouTube فقط."
            return
        }

        inspectRequestId += 1
        val requestId = inspectRequestId
        openFormatsAfterInspect = showFormatsOnComplete
        busy = true
        video = null
        choices = emptyList()
        searchResults = emptyList()

        scope.launch {
            try {
                if (!isYoutubeLink) {
                    status = "جارٍ البحث في YouTube..."
                    val foundResults = withContext(Dispatchers.IO) {
                        val nativeResults = if (referenceEngineReady) {
                            runCatching { ReferenceYoutubeEngine.search(queryOrUrl, prefs) }
                                .getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }

                        if (nativeResults.isNotEmpty()) {
                            nativeResults.map { result ->
                                VideoSearchResult(
                                    title = result.title,
                                    url = result.url,
                                    thumbnail = result.thumbnail,
                                    uploader = result.uploader,
                                    duration = result.durationSeconds
                                )
                            }
                        } else {
                            if (!ytDlpFallbackReady) {
                                error("تعذر البحث عبر NewPipe ولا يتوفر مسار احتياطي")
                            }
                            val cf = CookieVault.temporaryFile(context, prefs)
                            try {
                                val request = YoutubeDLRequest("ytsearch12:$queryOrUrl").apply {
                                    addOption("--dump-single-json")
                                    addOption("--flat-playlist")
                                    addOption("--skip-download")
                                    addOption("--no-check-formats")
                                    addOption("--no-warnings")
                                    addOption("--ignore-errors")
                                    addOption("--playlist-end", "12")
                                    addOption("--socket-timeout", "12")
                                    addOption("--extractor-retries", "1")
                                    addOption("--retries", "1")
                                    if (cf != null) addOption("--cookies", cf.absolutePath)
                                }
                                val response = YoutubeDL.getInstance().execute(request, VIDEO_SEARCH_PROCESS_ID)
                                val root = JSONObject(response.out)
                                val entries = root.optJSONArray("entries") ?: JSONArray()
                                buildList {
                                    for (index in 0 until entries.length()) {
                                        val entry = entries.optJSONObject(index) ?: continue
                                        val id = entry.optString("id")
                                        val rawUrl = entry.optString("webpage_url").takeIf { it.startsWith("http") }
                                            ?: entry.optString("url").takeIf { it.startsWith("http") }
                                        val videoUrl = rawUrl ?: if (id.isNotBlank()) "https://www.youtube.com/watch?v=$id" else ""
                                        if (videoUrl.isBlank()) continue
                                        val thumbnail = entry.optString("thumbnail").takeIf { it.startsWith("http") }
                                            ?: entry.optJSONArray("thumbnails")?.let { thumbs ->
                                                (0 until thumbs.length()).mapNotNull {
                                                    thumbs.optJSONObject(it)?.optString("url")?.takeIf { value -> value.startsWith("http") }
                                                }.lastOrNull()
                                            }
                                        add(
                                            VideoSearchResult(
                                                title = entry.optString("title", "YouTube video"),
                                                url = videoUrl,
                                                thumbnail = thumbnail,
                                                uploader = entry.optString("uploader").ifBlank { entry.optString("channel") },
                                                duration = entry.optInt("duration")
                                            )
                                        )
                                    }
                                }
                            } finally {
                                cf?.delete()
                            }
                        }
                    }
                    if (requestId != inspectRequestId) return@launch
                    searchResults = foundResults
                    status = if (foundResults.isEmpty()) "لم نعثر على نتائج. جرّب كلمات بحث أخرى." else "تم العثور على ${foundResults.size} نتائج. جارٍ تجهيز بيانات أول نتيجتين..."                    // Prepare metadata for every visible result concurrently, with a small cap.
                    foundResults.forEach { result ->
                        if (prefetchedVideoInfo.containsKey(result.url) || prefetchJobs[result.url]?.isActive == true) return@forEach
                        val job = scope.launch {
                            prefetchSemaphore.withPermit {
                                runCatching {
                                    fetchVideoInfo(result.url, "yt-prefetch-${result.url.hashCode()}")
                                }.onSuccess { cached ->
                                    prefetchedVideoInfo[result.url] = cached
                                }
                            }
                        }
                        prefetchJobs[result.url] = job
                    }
                    if (foundResults.isNotEmpty()) status = "ظهرت النتائج. يتم تجهيز معلوماتها مسبقاً في الخلفية..."
                } else {
                    val cached = prefetchedVideoInfo[queryOrUrl]
                    val (info, found) = if (cached != null) {
                        cached
                    } else {
                        status = "جارٍ فحص الفيديو واستخراج التنسيقات..."
                        fetchVideoInfo(queryOrUrl, VIDEO_INFO_PROCESS_ID)
                    }
                    if (requestId != inspectRequestId) return@launch
                    video = info
                    choices = found
                    status = if (found.isEmpty()) {
                        "لم نعثر على تنسيقات ذات حجم معلوم أو قابل للتقدير لهذا الفيديو."
                    } else {
                        "تم العثور على خيارات من ${found.map { it.height }.distinct().size} دقات. اختر الجودة ثم اضغط تنزيل."
                    }
                    if (openFormatsAfterInspect && found.isNotEmpty()) showFormatsDialog = true
                    openFormatsAfterInspect = false
                }
            } catch (e: Exception) {
                if (requestId == inspectRequestId) {
                    status = "تعذر إكمال العملية: ${friendlyError(e)}"
                    openFormatsAfterInspect = false
                }
            } finally {
                if (requestId == inspectRequestId) busy = false
            }
        }
    }

    fun taskOutputBase(task: DownloadTask): File {
        val safeTitle = task.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
        val safeLabel = task.qualityLabel.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(32)
        return File(downloadFolder(), "$safeTitle-$safeLabel-${task.id}")
    }

    fun launchTask(task: DownloadTask) {
        if (task.state == "completed" || task.state == "cancelled" || downloadJobs[task.id]?.isActive == true) return
        task.pauseRequested.set(false)
        downloadJobs[task.id] = scope.launch {
            var completedOutput: File? = null
            downloadSemaphore.withPermit {
                if (task.pauseRequested.get() || task.state == "cancelled") return@withPermit
                task.state = "running"
                task.detail = "جارٍ التنزيل..."
                saveCompletedHistory()
                try {
                    withContext(Dispatchers.IO) {
                        val folder = downloadFolder()
                        if (!folder.exists() && !folder.mkdirs()) error("تعذر إنشاء مجلد التنزيل")
                        val safeTitle = task.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)

                        val nativeStream = task.formatSelector.startsWith("npv|") ||
                            task.formatSelector.startsWith("npa|")
                        if (nativeStream) {
                            val outputBase = taskOutputBase(task)
                            completedOutput = referenceDownloader.download(
                                task.sourceUrl,
                                task.formatSelector,
                                outputBase,
                                prefs
                            ) { downloaded, total ->
                                val effectiveTotal = if (total > 0L) total else task.estimatedBytes
                                task.progress = if (effectiveTotal > 0L) {
                                    (downloaded.toDouble() * 100.0 / effectiveTotal).toFloat().coerceIn(0f, 100f)
                                } else {
                                    0f
                                }
                                task.detail = if (total > 0L) {
                                    "تنزيل HTTP مجزأ • ${formatSize(downloaded)} / ${formatSize(total)}"
                                } else {
                                    "تنزيل HTTP • ${formatSize(downloaded)}"
                                }
                            }
                        } else {
                            if (!ytDlpFallbackReady) error("مسار yt-dlp الاحتياطي غير مهيأ")
                            val cf = CookieVault.temporaryFile(context, prefs)
                            try {
                                fun makeRequest(selector: String, outputSuffix: String): YoutubeDLRequest {
                                    return YoutubeDLRequest(task.sourceUrl).apply {
                                        addOption("-f", selector)
                                        addOption("-o", File(folder, "$safeTitle-${task.qualityLabel}$outputSuffix.%(ext)s").absolutePath)
                                        addOption("--no-mtime")
                                        addOption("--newline")
                                        addOption("--no-playlist")
                                        addOption("--windows-filenames")
                                        addOption("--continue")
                                        addOption("--concurrent-fragments", "4")
                                        if (cf != null) addOption("--cookies", cf.absolutePath)
                                    }
                                }
                                val progressCallback: (Float, Long, String) -> Unit = { pct, eta, line ->
                                    task.progress = pct.coerceIn(0f, 100f)
                                    task.detail = if (eta > 0) "${line.take(90)} • ${eta}s" else line.take(130)
                                }
                                try {
                                    YoutubeDL.getInstance().execute(makeRequest(task.formatSelector, ""), task.id, progressCallback)
                                } catch (first: Exception) {
                                    val message = first.message.orEmpty()
                                    if (!message.contains("Requested format is not available", ignoreCase = true)) throw first
                                    task.detail = "التنسيق المحدد لم يعد متاحاً؛ نجرب بديلاً للدقة نفسها..."
                                    task.progress = 0f
                                    val fallback = "bestvideo[height=${task.height}]+bestaudio/best[height=${task.height}]/best[height<=${task.height}]"
                                    YoutubeDL.getInstance().execute(makeRequest(fallback, "-fallback"), task.id, progressCallback)
                                }
                            } finally {
                                cf?.delete()
                            }
                            completedOutput = folder.listFiles()
                                ?.filter { it.isFile && it.length() > 0L && it.name.startsWith(safeTitle + "-") && !it.name.endsWith(".part") }
                                ?.maxByOrNull { it.lastModified() }
                        }
                    }

                    val stagedFile = completedOutput
                    if (stagedFile != null) {
                        val published = runCatching {
                            withContext(Dispatchers.IO) { publishVideoToGallery(stagedFile, audioOnly = task.height == 0) }
                        }.getOrNull()
                        task.detail = if (published != null) {
                            "اكتمل التنزيل • محفوظ في Movies/YT Download"
                        } else {
                            "اكتمل التنزيل، لكن تعذّر نقله إلى مجلد Movies/YT Download"
                        }
                    } else {
                        task.detail = "اكتمل التنزيل"
                    }
                    task.progress = 100f
                    task.state = "completed"
                    saveCompletedHistory()
                    refreshFiles()
                } catch (e: Exception) {
                    if (task.pauseRequested.get()) {
                        task.state = "paused"
                        task.detail = "متوقف مؤقتاً — يمكن الاستمرار"
                    } else if (task.state != "cancelled") {
                        task.state = "failed"
                        task.detail = friendlyError(e)
                    }
                    saveCompletedHistory()
                }
            }
        }
    }

    fun startDownload(choice: QualityChoice) {
        val info = video ?: return
        val task = DownloadTask("yt-${UUID.randomUUID()}", info.title ?: "YouTube video", info.thumbnail, info.webpageUrl ?: url.trim(), choice.formatSelector, choice.label, choice.estimatedBytes, choice.height)
        downloadTasks.add(0, task)
        saveCompletedHistory()
        page = "downloads"
        launchTask(task)
    }

    fun pauseTask(task: DownloadTask) {
        if (task.state != "running") return
        task.pauseRequested.set(true)
        task.state = "pausing"
        task.detail = "جارٍ إيقاف العملية لحفظ الجزء المنزّل..."
        saveCompletedHistory()
        if (task.formatSelector.startsWith("npv|") || task.formatSelector.startsWith("npa|")) {
            downloadJobs[task.id]?.cancel()
        } else {
            scope.launch(Dispatchers.IO) { runCatching { YoutubeDL.getInstance().destroyProcessById(task.id) } }
        }
    }

    fun resumeTask(task: DownloadTask) {
        if (task.state != "paused" && task.state != "failed" && task.state != "queued") return
        task.detail = "جارٍ استئناف التنزيل من الجزء المحفوظ..."
        launchTask(task)
    }

    fun cancelTask(task: DownloadTask) {
        task.pauseRequested.set(false)
        task.state = "cancelled"
        task.detail = "تم إلغاء التنزيل"
        saveCompletedHistory()
        if (task.formatSelector.startsWith("npv|") || task.formatSelector.startsWith("npa|")) {
            downloadJobs[task.id]?.cancel()
            referenceDownloader.cancel(taskOutputBase(task), deletePartialData = true)
        } else {
            scope.launch(Dispatchers.IO) { runCatching { YoutubeDL.getInstance().destroyProcessById(task.id) } }
        }
    }
    fun cancelDownload() {
        // Invalidate the request before stopping native processes so late results cannot repaint the screen.
        inspectRequestId += 1
        openFormatsAfterInspect = false
        busy = false
        progress = 0f
        progressLine = ""
        status = "تم إلغاء الفحص."
        video = null
        choices = emptyList()
        val pendingPrefetch = prefetchJobs.toMap()
        pendingPrefetch.forEach { (resultUrl, job) ->
            job.cancel()
            scope.launch(Dispatchers.IO) {
                runCatching { YoutubeDL.getInstance().destroyProcessById("yt-prefetch-${resultUrl.hashCode()}") }
            }
        }
        prefetchJobs.clear()
        scope.launch(Dispatchers.IO) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(VIDEO_INFO_PROCESS_ID) }
            runCatching { YoutubeDL.getInstance().destroyProcessById(VIDEO_SEARCH_PROCESS_ID) }
            runCatching { YoutubeDL.getInstance().destroyProcessById(DOWNLOAD_PROCESS_ID) }
        }
    }

    fun updateEngine() {
        if (!ytDlpFallbackReady || updating) return
        updating = true
        status = "جارٍ تحديث yt-dlp..."
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
                }
                engineVersion = withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().versionName(context.applicationContext) ?: "محدّث"
                }
                status = when (result) {
                    YoutubeDL.UpdateStatus.DONE -> "تم تحديث محرك yt-dlp."
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "المحرك محدث بالفعل."
                    else -> "انتهى فحص التحديث."
                }
            } catch (e: Exception) {
                status = "تعذر تحديث المحرك: ${friendlyError(e)}"
            } finally {
                updating = false
            }
        }
    }

    // Audio is owned by AudioPlaybackService, not by this Compose screen.
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: Intent?) {                if (intent?.action == AudioPlaybackService.ACTION_STATE) {
                    audioIsPlaying = intent.getBooleanExtra(AudioPlaybackService.EXTRA_IS_PLAYING, false)
                    activeAudioUri = intent.getStringExtra(AudioPlaybackService.EXTRA_CURRENT_URI)
                        ?.takeIf { it.isNotBlank() }?.let(Uri::parse)
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioPlaybackService.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    fun sendAudioCommand(action: String) {
        val intent = Intent(context, AudioPlaybackService::class.java).setAction(action)
        ContextCompat.startForegroundService(context, intent)
    }

    LaunchedEffect(page, videoLandscape) {
        (context as? android.app.Activity)?.let { activity ->
            val insets = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            if (page == "player" && videoLandscape) {
                insets.hide(WindowInsetsCompat.Type.systemBars())
                insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                insets.show(WindowInsetsCompat.Type.systemBars())
                if (page != "player") {
                    videoLandscape = false
                    activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    val params = activity.window.attributes
                    params.screenBrightness = -1f
                    activity.window.attributes = params
                }
            }
        }
    }

    MaterialTheme(colorScheme = if (selectedTheme == "light") lightColorScheme(primary = accent, background = pageBackground, surface = panelColor) else darkColorScheme(primary = accent, background = pageBackground, surface = panelColor)) {
        Surface(Modifier.fillMaxSize(), color = pageBackground) {
            Column(Modifier.fillMaxSize()) {
                if (!(page == "player" && videoLandscape)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(model = R.drawable.yt_download_icon, contentDescription = "YT Download", modifier = Modifier.size(46.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("YT DOWNLOAD", fontSize = 21.sp, fontWeight = FontWeight.Black, color = foreground)
                            Text(tr("تنزيل الفيديوهات", "Video downloader"), color = mutedText, fontSize = 12.sp)
                        }
                    }
                }

                when (page) {
                    "home" -> Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(tr("مرحباً بك في YT Download", "Welcome to YT Download"), color = foreground, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                            Text(tr("حمّل فيديوهاتك المفضلة بسهولة وبالجودة التي تختارها", "Download your favorite videos in the quality you choose"), color = mutedText, fontSize = 12.sp)
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(24.dp)) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(Modifier.size(42.dp).background(accent.copy(alpha = 0.16f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Link, contentDescription = null, tint = accent)
                                    }
                                    Column {
                                        Text(tr("ابدأ بتنزيل فيديو", "Start downloading"), fontWeight = FontWeight.Bold, fontSize = 18.sp, color = foreground)
                                        Text(tr("ألصق رابطاً أو اكتب اسم الفيديو للبحث في YouTube", "Paste a link or type a video name to search YouTube"), color = mutedText, fontSize = 11.sp)
                                    }
                                }
                                OutlinedTextField(
                                    value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text(tr("رابط YouTube أو اسم الفيديو...", "YouTube link or video title...")) },
                                    leadingIcon = { Icon(Icons.Default.Link, null, tint = accent) },
                                    singleLine = true, shape = RoundedCornerShape(16.dp)
                                )
                                Button(
                                    onClick = { inspectVideo() }, enabled = !busy && engineReady,
                                    modifier = Modifier.fillMaxWidth().height(54.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = buttonAccent),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (busy) tr("جارٍ البحث أو الفحص...", "Searching or checking...") else if (url.trim().contains("://") || url.trim().startsWith("www.", ignoreCase = true)) tr("فحص الرابط", "Check link") else tr("بحث في YouTube", "Search YouTube"), color = Color.White, fontWeight = FontWeight.Bold)
                                }
                                Text(status, color = mutedText, fontSize = 12.sp)
                            }
                        }
                        if (searchResults.isNotEmpty()) {
                            Text(tr("نتائج البحث", "Search results"), color = foreground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                searchResults.forEach { result ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            url = result.url
                                            val cached = prefetchedVideoInfo[result.url]
                                            if (cached != null) {                                                video = cached.first
                                                choices = cached.second
                                                openFormatsAfterInspect = false
                                                showFormatsDialog = cached.second.isNotEmpty()
                                                status = "تم تجهيز الفيديو مسبقاً. اختر الجودة."
                                            } else {
                                                busy = true
                                                status = "جارٍ إكمال تجهيز بيانات هذه النتيجة..."
                                                scope.launch {
                                                    prefetchJobs[result.url]?.join()
                                                    val prepared = prefetchedVideoInfo[result.url]
                                                    if (prepared != null) {
                                                        video = prepared.first
                                                        choices = prepared.second
                                                        showFormatsDialog = prepared.second.isNotEmpty()
                                                        status = "تم تجهيز الفيديو مسبقاً. اختر الجودة."
                                                        busy = false
                                                    } else {
                                                        inspectVideo(result.url, true)
                                                    }
                                                }
                                            }
                                        },
                                        colors = CardDefaults.cardColors(containerColor = panelColor),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                            if (!result.thumbnail.isNullOrBlank()) {
                                                AsyncImage(model = result.thumbnail, contentDescription = null, modifier = Modifier.size(112.dp, 72.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                            } else {
                                                Box(Modifier.size(112.dp, 72.dp).background(pageBackground), contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Default.VideoLibrary, null, tint = accent)
                                                }
                                            }
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(result.title, color = foreground, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                                if (result.uploader.isNotBlank()) Text(result.uploader, color = mutedText, fontSize = 11.sp, maxLines = 1)
                                                if (result.duration > 0) Text(formatDuration(result.duration), color = mutedText, fontSize = 10.sp)
                                                Text(tr("اختيار وتحميل", "Select & download"), color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (video == null && !busy && searchResults.isEmpty()) {
                            Box(Modifier.fillMaxWidth().height(190.dp).background(panelColor, RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(Modifier.size(76.dp).background(accent.copy(alpha = 0.14f), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = accent, modifier = Modifier.size(42.dp))
                                    }
                                    Text(tr("هنا تظهر تفاصيل الفيديو", "Video details will appear here"), color = mutedText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        video?.let { info ->
                            Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(18.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    AsyncImage(model = info.thumbnail, contentDescription = "Video thumbnail", modifier = Modifier.fillMaxWidth().height(190.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                    Text(info.title ?: "فيديو YouTube", color = Color.White, fontWeight = FontWeight.Bold)
                                    Text(tr("القناة", "Channel") + ": ${info.uploader ?: tr("غير معروفة", "Unknown")}", color = Muted, fontSize = 12.sp)
                                    Text(tr("المدة", "Duration") + ": ${formatDuration(info.duration)}", color = Muted, fontSize = 12.sp)
                                }
                            }
                        }
                        if (choices.isNotEmpty()) {
                            Button(onClick = { showFormatsDialog = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) {
                                Text(tr("اختيار الجودة والتنزيل", "Choose quality and download"), color = Color.White)
                            }
                        }
                        if (busy) {
                            AnimatedStripedProgressBar(
                                modifier = Modifier.fillMaxWidth().height(12.dp),
                                color = accent
                            )
                            if (progressLine.isNotBlank()) {
                                Text(progressLine, color = mutedText, fontSize = 11.sp, maxLines = 2)
                            }
                            OutlinedButton(onClick = { cancelDownload() }, modifier = Modifier.fillMaxWidth()) {
                                Text("إلغاء التنزيل", color = Color(0xFFFF7777))
                            }
                        }
                    }
                    "downloads" -> Column(Modifier.weight(1f).padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("التنزيلات", "Downloads"), color = foreground, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            IconButton(onClick = { refreshFiles() }) { Icon(Icons.Default.Refresh, "تحديث", tint = accent) }
                        }
                        if (downloadTasks.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text(tr("لا توجد عمليات تنزيل بعد", "No download tasks yet"), color = mutedText) }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
                                items(downloadTasks, key = { it.id }) { task ->
                                    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(16.dp)) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (!task.thumbnail.isNullOrBlank()) { AsyncImage(model = task.thumbnail, contentDescription = null, modifier = Modifier.size(104.dp, 68.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                                                else { Box(Modifier.size(104.dp, 68.dp).background(pageBackground), contentAlignment = Alignment.Center) { Icon(Icons.Default.Download, null, tint = accent) } }
                                                Spacer(Modifier.width(10.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(task.title, color = foreground, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                                    Text(task.qualityLabel + " • " + formatSize(task.estimatedBytes), color = mutedText, fontSize = 11.sp)
                                                    Text(when(task.state) { "queued" -> tr("في الانتظار", "Queued"); "running" -> tr("قيد التحميل", "Downloading"); "pausing" -> tr("جارٍ الإيقاف", "Pausing"); "paused" -> tr("متوقف مؤقتاً", "Paused"); "completed" -> tr("مكتمل", "Completed"); "cancelled" -> tr("ملغي", "Cancelled"); else -> tr("فشل", "Failed") }, color = when(task.state) { "completed" -> accent; "failed" -> Color(0xFFFF7777); else -> mutedText }, fontSize = 11.sp)
                                                }                                            }
                                            LinearProgressIndicator(progress = { task.progress / 100f }, modifier = Modifier.fillMaxWidth(), color = accent)
                                            Text("${task.progress.toInt()}% • ${task.detail}", color = mutedText, fontSize = 10.sp, maxLines = 2)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (task.state == "running") OutlinedButton(onClick = { pauseTask(task) }, modifier = Modifier.weight(1f)) { Text(tr("إيقاف مؤقت", "Pause")) }
                                                else if (task.state == "paused" || task.state == "failed") Button(onClick = { resumeTask(task) }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) { Text(tr("استمرار", "Resume")) }
                                                if (task.state != "completed" && task.state != "cancelled") OutlinedButton(onClick = { cancelTask(task) }, modifier = Modifier.weight(1f)) { Text(tr("إلغاء", "Cancel")) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "files" -> {
                        val videoFiles = files.filter { it.mediaKind == "video" || it.file.extension.lowercase(Locale.ROOT) in setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp") }
                        val audioFiles = files.filter { it.mediaKind == "audio" || it.file.extension.lowercase(Locale.ROOT) in setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac") }
                        val selectedFiles = if (fileSection == "video") videoFiles else audioFiles
                        val visibleFiles = selectedFiles.filter { it.displayName.contains(fileSearch, ignoreCase = true) }.let { list ->
                            when (fileSort) {
                                "name" -> list.sortedBy { it.displayName.lowercase(Locale.ROOT) }
                                "size" -> list.sortedByDescending { it.sizeBytes }
                                "oldest" -> list.sortedBy { it.file.lastModified() }
                                else -> list.sortedByDescending { it.file.lastModified() }
                            }
                        }
                        Column(Modifier.weight(1f).padding(16.dp)) {
                            val hasMediaPermission = if (android.os.Build.VERSION.SDK_INT >= 33) {
                                if (fileSection == "video") context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) == android.content.pm.PackageManager.PERMISSION_GRANTED else context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            } else context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            if (!hasMediaPermission) Button(onClick = { requestMediaAccess() }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) { Text(tr("السماح بعرض ملفات الهاتف", "Allow access to device media")) }
                            Text(tr("ملفاتي", "My files"), color = foreground, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("video" to tr("الفيديو", "Videos"), "audio" to tr("الصوت", "Audio")).forEach { (key, label) ->
                                    Button(onClick = { fileSection = key; refreshFiles() }, modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = if (fileSection == key) accent else panelColor)) { Text(label, color = foreground) }
                                }
                            }
                            OutlinedTextField(value = fileSearch, onValueChange = { fileSearch = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(tr("بحث في الملفات", "Search files")) })
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("newest" to tr("الأحدث", "Newest"), "oldest" to tr("الأقدم", "Oldest"), "name" to tr("الاسم", "Name"), "size" to tr("الحجم", "Size")).forEach { (key, label) ->
                                    TextButton(onClick = { fileSort = key }) { Text(label, color = if (fileSort == key) accent else mutedText, fontSize = 11.sp) }
                                }
                            }
                            if (fileSection == "audio" && activeAudioUri != null) {
                                val currentTrack = files.firstOrNull { it.uri == activeAudioUri }
                                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(16.dp)) {
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(Modifier.weight(1f)) {
                                            Text(tr("يعمل الآن", "NOW PLAYING"), color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text(currentTrack?.displayName ?: tr("ملف صوتي", "Audio track"), color = foreground, maxLines = 1, fontWeight = FontWeight.SemiBold)
                                        }
                                        IconButton(onClick = { sendAudioCommand(AudioPlaybackService.ACTION_PREVIOUS) }) { Icon(Icons.Default.SkipPrevious, contentDescription = tr("السابق", "Previous"), tint = accent) }
                                        IconButton(onClick = { sendAudioCommand(if (audioIsPlaying) AudioPlaybackService.ACTION_PAUSE else AudioPlaybackService.ACTION_PLAY) }) { Text(if (audioIsPlaying) "Ⅱ" else "▶", color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                                        IconButton(onClick = { sendAudioCommand(AudioPlaybackService.ACTION_NEXT) }) { Icon(Icons.Default.SkipNext, contentDescription = tr("التالي", "Next"), tint = accent) }
                                    }
                                }
                            }
                            if (visibleFiles.isEmpty()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(tr("لا توجد ملفات في هذا القسم", "No files in this section"), color = mutedText) }
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
                                    items(visibleFiles, key = { it.uri.toString() }) { item ->
                                        val isActiveAudio = activeAudioUri == item.uri
                                        Row(Modifier.fillMaxWidth().background(if (isActiveAudio && audioIsPlaying) accent.copy(alpha = 0.12f) else panelColor, RoundedCornerShape(14.dp)).clickable {
                                            if (fileSection == "audio") {
                                                val playlist = visibleFiles.filter { it.mediaKind == "audio" || it.file.extension.lowercase(Locale.ROOT) in setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac") }
                                                val selectedIndex = playlist.indexOfFirst { it.uri == item.uri }.coerceAtLeast(0)
                                                val command = Intent(context, AudioPlaybackService::class.java)
                                                    .setAction(AudioPlaybackService.ACTION_SET_QUEUE)
                                                    .putStringArrayListExtra(AudioPlaybackService.EXTRA_URIS, ArrayList(playlist.map { it.uri.toString() }))
                                                    .putStringArrayListExtra(AudioPlaybackService.EXTRA_TITLES, ArrayList(playlist.map { it.displayName }))
                                                    .putExtra(AudioPlaybackService.EXTRA_INDEX, selectedIndex)
                                                ContextCompat.startForegroundService(context, command)
                                                selectedMedia = item
                                                activeAudioUri = item.uri
                                                audioIsPlaying = true
                                            } else {
                                                selectedMedia = item
                                                videoResumePosition = prefs.getInt("resume_${item.uri}", 0)
                                                videoPosition = videoResumePosition
                                                videoDuration = 0
                                                videoIsPlaying = true
                                                showPlayerControls = true
                                                showBrightnessPanel = false
                                                playerLocked = false
                                                page = "player"
                                            }
                                        }.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Icon(if (fileSection == "video") Icons.Default.Download else Icons.Default.Share, null, tint = accent)
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(item.displayName, color = foreground, maxLines = 2, fontWeight = FontWeight.SemiBold)
                                                Text(formatSize(item.sizeBytes), color = mutedText, fontSize = 11.sp)
                                            }
                                            Text(when { isActiveAudio && audioIsPlaying -> tr("يعمل الآن", "Playing now"); isActiveAudio -> tr("متوقف", "Paused"); else -> tr("تشغيل", "Play") }, color = if (isActiveAudio) accent else mutedText, fontSize = 12.sp)
                                        }
                                    }
                                }                            }
                        }
                    }
                    "player" -> {
                        val mediaFile = selectedMedia
                        if (mediaFile != null && mediaFile.mediaKind != "audio") {
                            val activity = context as? android.app.Activity
                            LaunchedEffect(mediaFile.uri, page) {
                                while (page == "player") {
                                    videoViewRef?.let { view ->
                                        if (view.duration > 0) videoDuration = view.duration
                                        if (view.isPlaying) {
                                            videoPosition = view.currentPosition
                                            videoResumePosition = view.currentPosition
                                        }
                                    }
                                    delay(450)
                                }
                            }
                            LaunchedEffect(showPlayerControls, videoIsPlaying, playerLocked) {
                                if (showPlayerControls && videoIsPlaying && !playerLocked) {
                                    delay(3200)
                                    showPlayerControls = false
                                    showBrightnessPanel = false
                                }
                            }
                            DisposableEffect(mediaFile.uri) {
                                onDispose {
                                    videoViewRef?.let { view ->
                                        videoResumePosition = runCatching { view.currentPosition }.getOrDefault(videoResumePosition)
                                        prefs.edit().putInt("resume_${mediaFile.uri}", videoResumePosition).apply()
                                        runCatching { view.pause() }
                                    }
                                    videoViewRef = null
                                    activeVideoPlayer = null
                                }
                            }
                            Box(
                                Modifier.weight(1f).fillMaxWidth().background(Color.Black)
                                    .pointerInput(mediaFile.uri, playerLocked) {
                                        detectTapGestures(
                                            onTap = {
                                                if (!playerLocked) showPlayerControls = !showPlayerControls
                                            },
                                            onDoubleTap = { offset ->
                                                if (!playerLocked) {
                                                    val view = videoViewRef
                                                    if (view != null) {
                                                        val delta = if (offset.x < size.width / 2f) -10000 else 10000
                                                        view.seekTo((view.currentPosition + delta).coerceAtLeast(0))
                                                        videoPosition = view.currentPosition
                                                        showPlayerControls = true
                                                    }
                                                }
                                            }
                                        )
                                    }
                            ) {
                                key(videoLandscape, mediaFile.uri) {
                                    AndroidView(
                                        factory = { ctx ->
                                            VideoView(ctx).apply {
                                                keepScreenOn = true
                                                setVideoURI(mediaFile.uri)
                                                setOnPreparedListener { player ->
                                                    activeVideoPlayer = player
                                                    videoDuration = player.duration
                                                    videoResumePosition = if (videoResumePosition > 0) videoResumePosition else prefs.getInt("resume_${mediaFile.uri}", 0)
                                                    if (videoResumePosition > 0) seekTo(videoResumePosition)
                                                    runCatching { player.playbackParams = player.playbackParams.setSpeed(videoSpeed) }
                                                    if (videoIsPlaying) start() else pause()
                                                }
                                                setOnCompletionListener {
                                                    videoIsPlaying = false
                                                    videoPosition = 0
                                                    videoResumePosition = 0
                                                    prefs.edit().remove("resume_${mediaFile.uri}").apply()
                                                    showPlayerControls = true
                                                }
                                            }.also { videoViewRef = it }
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                if (playerLocked) {
                                    IconButton(
                                        onClick = { playerLocked = false; showPlayerControls = true },
                                        modifier = Modifier.align(Alignment.CenterStart).padding(10.dp)
                                            .background(Color.Black.copy(alpha = 0.48f), RoundedCornerShape(50))
                                    ) { Icon(Icons.Default.LockOpen, "Unlock", tint = Color.White) }
                                } else if (showPlayerControls || !videoIsPlaying) {
                                    Column(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(onClick = { page = "files" }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
                                            Text(mediaFile.displayName, color = Color.White, maxLines = 1, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                            IconButton(onClick = { playerLocked = true; showPlayerControls = false; showBrightnessPanel = false }) {
                                                Icon(Icons.Default.Lock, "Lock controls", tint = Color.White)                                            }
                                            IconButton(onClick = { showBrightnessPanel = !showBrightnessPanel }) {
                                                Icon(Icons.Default.Brightness6, "Brightness", tint = Color.White)
                                            }
                                            IconButton(onClick = {
                                                videoResumePosition = videoViewRef?.currentPosition ?: videoResumePosition
                                                videoLandscape = !videoLandscape
                                                activity?.requestedOrientation = if (videoLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                            }) { Icon(Icons.Default.ScreenRotation, "Rotate", tint = Color.White) }
                                        }
                                        Spacer(Modifier.weight(1f))
                                        if (showBrightnessPanel) {
                                            Row(
                                                Modifier.align(Alignment.End).padding(horizontal = 14.dp, vertical = 4.dp)
                                                    .widthIn(max = 210.dp).background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(18.dp))
                                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.Brightness6, null, tint = Color.White, modifier = Modifier.size(17.dp))
                                                Slider(
                                                    value = playerBrightness,
                                                    onValueChange = { value ->
                                                        playerBrightness = value
                                                        activity?.let { a ->
                                                            val params = a.window.attributes
                                                            params.screenBrightness = value
                                                            a.window.attributes = params
                                                        }
                                                    },
                                                    valueRange = 0.1f..1f,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                IconButton(onClick = { showBrightnessPanel = false }) { Icon(Icons.Default.Close, null, tint = Color.White) }
                                            }
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(onClick = { videoViewRef?.let { it.seekTo((it.currentPosition - 10000).coerceAtLeast(0)) }; showPlayerControls = true }) {
                                                Icon(Icons.Default.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(32.dp))
                                            }
                                            Spacer(Modifier.width(26.dp))
                                            IconButton(onClick = {
                                                videoViewRef?.let { view ->
                                                    if (view.isPlaying) { view.pause(); videoIsPlaying = false }
                                                    else { view.start(); videoIsPlaying = true }
                                                }
                                                showPlayerControls = true
                                            }, modifier = Modifier.size(58.dp).background(accent, RoundedCornerShape(50))) {
                                                Icon(if (videoIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", tint = Color.Black, modifier = Modifier.size(34.dp))
                                            }
                                            Spacer(Modifier.width(26.dp))
                                            IconButton(onClick = { videoViewRef?.let { it.seekTo((it.currentPosition + 10000).coerceAtMost(videoDuration)) }; showPlayerControls = true }) {
                                                Icon(Icons.Default.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(32.dp))
                                            }
                                        }
                                        Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.48f)).padding(horizontal = 14.dp, vertical = 6.dp)) {
                                            Slider(
                                                value = videoPosition.toFloat().coerceIn(0f, videoDuration.coerceAtLeast(1).toFloat()),
                                                onValueChange = { value -> videoPosition = value.toInt() },
                                                onValueChangeFinished = { videoViewRef?.seekTo(videoPosition); videoResumePosition = videoPosition },
                                                valueRange = 0f..videoDuration.coerceAtLeast(1).toFloat(),
                                                modifier = Modifier.fillMaxWidth().height(28.dp)
                                            )
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("${formatDuration(videoPosition / 1000)} / ${formatDuration(videoDuration / 1000)}", color = Color.White, fontSize = 11.sp, modifier = Modifier.weight(1f))
                                                TextButton(onClick = {
                                                    videoSpeed = when { videoSpeed >= 2f -> 0.5f; videoSpeed >= 1.5f -> 2f; videoSpeed >= 1f -> 1.5f; else -> 1f }
                                                    activeVideoPlayer?.let { runCatching { it.playbackParams = it.playbackParams.setSpeed(videoSpeed) } }
                                                }) {
                                                    Icon(Icons.Default.Speed, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("${videoSpeed}x", color = Color.White, fontSize = 11.sp)
                                                }
                                                TextButton(onClick = {
                                                    videoResumePosition = videoViewRef?.currentPosition ?: videoResumePosition
                                                    prefs.edit().putInt("resume_${mediaFile.uri}", videoResumePosition).apply()
                                                    page = "files"
                                                }) { Text(tr("حفظ وخروج", "Save & exit"), color = Color.White, fontSize = 11.sp) }
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (mediaFile != null) {
                            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(mediaFile.displayName, color = foreground, fontWeight = FontWeight.Bold)
                                Text(tr("يستمر تشغيل الأغنية أثناء التنقل بين صفحات التطبيق", "Audio keeps playing while navigating between app pages"), color = mutedText)
                                Button(onClick = { sendAudioCommand(if (audioIsPlaying) AudioPlaybackService.ACTION_PAUSE else AudioPlaybackService.ACTION_PLAY) }, colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) {
                                    Text(if (audioIsPlaying) tr("إيقاف مؤقت", "Pause") else tr("استمرار", "Resume"))
                                }
                                OutlinedButton(onClick = { page = "files" }, modifier = Modifier.fillMaxWidth()) { Text(tr("العودة إلى ملفاتي", "Back to My files")) }
                            }
                        }
                    }
                    else -> Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)                    ) {
                        Text(tr("الإعدادات", "Settings"), color = foreground, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(tr("محرك التنزيل", "Download engine"), color = foreground, fontWeight = FontWeight.Bold)
                                Text("NewPipe + fallback: $engineVersion", color = Muted, fontSize = 12.sp)
                                Button(onClick = { updateEngine() }, enabled = ytDlpFallbackReady && !updating, colors = ButtonDefaults.buttonColors(containerColor = Emerald)) {
                                    Text(if (updating) "جارٍ التحديث..." else "تحديث yt-dlp الاحتياطي", color = Background)
                                }
                                Text(tr("NewPipe هو المسار الأساسي للاستخراج؛ yt-dlp يبقى كمسار احتياطي. تنزيل الروابط المباشرة يتم عبر HTTP مجزأ مع الاستئناف.", "NewPipe is the primary extractor; yt-dlp remains as fallback. Direct streams use resumable segmented HTTP transfers."), color = mutedText, fontSize = 11.sp)
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(tr("مظهر التطبيق", "Appearance"), color = foreground, fontWeight = FontWeight.Bold)
                                Text(tr("الثيم الأساسي", "App theme"), color = mutedText, fontSize = 12.sp)
                                listOf("emerald" to tr("Emerald • أخضر", "Emerald • Green"), "ocean" to tr("Ocean • أزرق", "Ocean • Blue"), "purple" to tr("Purple • بنفسجي", "Purple • Purple"), "light" to tr("Light • فاتح", "Light • Light")).forEach { (key, label) ->
                                    Row(Modifier.fillMaxWidth().clickable { selectedTheme = key; saveAppearance() }.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(selected = selectedTheme == key, onClick = { selectedTheme = key; saveAppearance() }, colors = RadioButtonDefaults.colors(selectedColor = accent))
                                        Text(label, color = foreground)
                                    }
                                }
                                Divider(color = mutedText.copy(alpha = 0.25f))
                                Text(tr("لون الأزرار", "Button color"), color = mutedText, fontSize = 12.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("green" to tr("أخضر", "Green"), "blue" to tr("أزرق", "Blue"), "red" to tr("أحمر", "Red")).forEach { (key, label) ->
                                        Button(onClick = { buttonColor = key; saveAppearance() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = when (key) { "blue" -> Color(0xFF287BFF); "red" -> Color(0xFFE53945); else -> Color(0xFF13B86A) }), contentPadding = PaddingValues(horizontal = 4.dp)) { Text(label, color = Color.White, fontSize = 12.sp) }
                                    }
                                }
                                Divider(color = mutedText.copy(alpha = 0.25f))
                                Text(tr("لغة التطبيق", "App language"), color = mutedText, fontSize = 12.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { language = "ar"; saveAppearance() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = if (language == "ar") accent else panelColor)) { Text("العربية", color = foreground) }
                                    Button(onClick = { language = "en"; saveAppearance() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = if (language == "en") accent else panelColor)) { Text("English", color = foreground) }
                                }
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(tr("تحويل الفيديو إلى AAC", "Convert video to AAC"), color = foreground, fontWeight = FontWeight.Bold)
                                Text(tr("اختر فيديو لاستخراج مساره الصوتي وحفظه بصيغة AAC", "Choose a video to extract its audio track and save it as AAC."), color = mutedText, fontSize = 12.sp)
                                OutlinedButton(onClick = { conversionLauncher.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth()) { Text(tr("اختيار فيديو", "Choose video")) }
                                if (conversionInput != null) Text(conversionInput.toString().takeLast(48), color = mutedText, fontSize = 10.sp)
                                Button(onClick = { convertSelectedVideoToM4a() }, enabled = conversionInput != null && !conversionBusy, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) { Text(if (conversionBusy) tr("جارٍ التحويل...", "Converting...") else tr("بدء التحويل", "Convert")) }
                                if (conversionStatus.isNotBlank()) Text(conversionStatus, color = mutedText, fontSize = 12.sp)
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(tr("تسجيل الدخول وملف Cookies", "Sign-in & Cookies"), color = foreground, fontWeight = FontWeight.Bold)
                                Text(tr("سجّل الدخول إلى YouTube في المتصفح ثم استورد ملف cookies.txt. لا تدخل كلمة مرور Google هنا.", "Sign in to YouTube in your browser, then import cookies.txt. Never enter your Google password here."), color = mutedText, fontSize = 12.sp)
                                OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))) }, modifier = Modifier.fillMaxWidth()) { Text(tr("فتح YouTube", "Open YouTube")) }
                                Button(onClick = { cookieLauncher.launch(arrayOf("text/*", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text(tr("استيراد cookies.txt", "Import cookies.txt")) }
                                Text(cookieStatus, color = mutedText, fontSize = 12.sp)
                                OutlinedButton(onClick = { CookieVault.clear(prefs); cookieStatus = tr("تم حذف Cookies", "Cookies deleted") }) { Text(tr("حذف Cookies", "Delete cookies")) }
                                Text(tr("حول التطبيق", "About app"), color = Color.White, fontWeight = FontWeight.Bold)
                                Text("YT Download • Version 1.8.0", color = mutedText, fontSize = 12.sp)
                                Text("Developer: osama hassan musa", color = mutedText, fontSize = 12.sp)
                                Button(onClick = {
                                    runCatching {
                                        val apk = File(context.cacheDir, "YT-Download.apk")
                                        context.packageManager.getApplicationInfo(context.packageName, 0).sourceDir.let { source -> File(source).copyTo(apk, overwrite = true) }
                                        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/vnd.android.package-archive"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(share, tr("مشاركة ملف APK", "Share APK file")))
                                    }.onFailure { conversionStatus = tr("تعذرت مشاركة APK: ", "Could not share APK: ") + friendlyError(it) }
                                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) { Text(tr("مشاركة ملف APK", "Share APK")) }
                            }
                        }
                    }
                }
                if (showFormatsDialog && video != null) {
                    AlertDialog(
                        onDismissRequest = { showFormatsDialog = false },
                        title = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AsyncImage(model = video?.thumbnail, contentDescription = "Video thumbnail", modifier = Modifier.fillMaxWidth().height(150.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                Text(video?.title ?: tr("الفيديو", "Video"), color = foreground, fontWeight = FontWeight.Bold, maxLines = 2)
                                Text(tr("اختر الدقة والجودة", "Choose resolution and quality"), color = mutedText, fontSize = 13.sp)
                            }
                        },
                        text = {
                            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(1080, 720, 480, 360, 240, 144).forEach { height ->
                                    val rowChoices = choices.filter { it.height == height }
                                    if (rowChoices.isNotEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("${height}p", color = accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            rowChoices.forEach { choice ->
                                                Button(onClick = { showFormatsDialog = false; startDownload(choice) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 3.dp, vertical = 8.dp), colors = ButtonDefaults.buttonColors(containerColor = panelColor)) {
                                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                        Text(choice.label.substringAfter("•", "متاح").trim(), color = foreground, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                        Text((if (choice.approximateSize) "~" else "") + formatSize(choice.estimatedBytes), color = mutedText, fontSize = 9.sp)
                                                    }
                                                }                                            }
                                            }
                                        }
                                    }
                                }
                                val audioChoice = choices.firstOrNull { it.height == 0 }
                                if (audioChoice != null) Button(onClick = { showFormatsDialog = false; startDownload(audioChoice) }, modifier = Modifier.fillMaxWidth()) { Text(tr("الصوت فقط • ", "Audio only • ") + formatSize(audioChoice.estimatedBytes)) }
                            }
                        },
                        confirmButton = { TextButton(onClick = { showFormatsDialog = false }) { Text(tr("إغلاق", "Close")) } },
                        containerColor = panelColor
                    )
                }
                if (!(page == "player" && videoLandscape)) Row(Modifier.fillMaxWidth().navigationBarsPadding().background(panelColor).padding(horizontal = 6.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(Triple("home", tr("الرئيسية", "Home"), Icons.Default.Home), Triple("downloads", tr("التحميلات", "Downloads"), Icons.Default.Download), Triple("files", tr("ملفاتي", "My files"), Icons.Default.Folder), Triple("settings", tr("الإعدادات", "Settings"), Icons.Default.Settings)).forEach { (key, label, icon) ->
                        TextButton(onClick = { page = key; if (key == "downloads" || key == "files") refreshFiles() }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 5.dp, horizontal = 2.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Icon(icon, contentDescription = label, tint = if (page == key) accent else mutedText)
                                Text(label, color = if (page == key) accent else mutedText, fontSize = 10.sp, fontWeight = if (page == key) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildSmallestChoices(info: AppVideoInfo): List<QualityChoice> {
    val formats = info.formats ?: return emptyList()
    val durationSeconds = info.duration.toLong()

    val audioFormats = formats
        .filter {
            (it.audioOnly || it.vcodec == "none") &&
                it.acodec != null && it.acodec != "none" && it.formatId.isNotBlank()
        }
        .map { it to estimateFormatSize(it, durationSeconds) }

    val smallestAudio = audioFormats
        .filter { it.second.bytes > 0L || it.first.directUrl != null }
        .minByOrNull { if (it.second.bytes > 0L) it.second.bytes else Long.MAX_VALUE }

    val result = mutableListOf<QualityChoice>()
    for (height in listOf(1080, 720, 480, 360, 240, 144)) {
        val candidates = formats
            .filter {
                !it.audioOnly && it.height == height &&
                    it.vcodec != null && it.vcodec != "none" && it.formatId.isNotBlank()
            }
            .mapNotNull { format ->
                val videoEstimate = estimateFormatSize(format, durationSeconds)
                val hasAudio = format.acodec != null && format.acodec != "none"
                val selectorAndSize = when {
                    format.directUrl != null && hasAudio -> Triple(
                        "npv|${format.formatId}|",
                        videoEstimate.bytes,
                        videoEstimate.approximate || videoEstimate.bytes == 0L
                    )
                    format.directUrl != null && smallestAudio?.first?.directUrl != null -> Triple(
                        "npv|${format.formatId}|${smallestAudio.first.formatId}",
                        videoEstimate.bytes + smallestAudio.second.bytes,
                        videoEstimate.approximate || smallestAudio.second.approximate ||
                            videoEstimate.bytes == 0L || smallestAudio.second.bytes == 0L
                    )
                    format.directUrl != null -> return@mapNotNull null
                    hasAudio -> Triple(
                        format.formatId,
                        videoEstimate.bytes,
                        videoEstimate.approximate || videoEstimate.bytes == 0L
                    )
                    smallestAudio != null -> Triple(
                        "${format.formatId}+${smallestAudio.first.formatId}",
                        videoEstimate.bytes + smallestAudio.second.bytes,
                        videoEstimate.approximate || smallestAudio.second.approximate ||
                            videoEstimate.bytes == 0L
                    )
                    audioFormats.isNotEmpty() -> Triple("${format.formatId}+bestaudio", 0L, true)
                    else -> return@mapNotNull null
                }
                QualityChoice(
                    height = height,
                    label = "${height}p",
                    formatSelector = selectorAndSize.first,
                    estimatedBytes = selectorAndSize.second,
                    approximateSize = selectorAndSize.third
                )
            }
            .distinctBy { it.formatSelector }
            .sortedWith(
                compareBy<QualityChoice> { if (it.estimatedBytes > 0L) 0 else 1 }
                    .thenBy { if (it.estimatedBytes > 0L) it.estimatedBytes else Long.MAX_VALUE }
            )

        val selected = when {
            candidates.size <= 3 -> candidates.sortedByDescending {
                if (it.estimatedBytes > 0L) it.estimatedBytes else Long.MIN_VALUE
            }
            else -> listOf(candidates.last(), candidates[candidates.size / 2], candidates.first())
                .distinctBy { it.formatSelector }
        }

        selected.forEachIndexed { index, choice ->
            val tier = when {
                selected.size == 1 -> "Available"
                selected.size == 2 && index == 0 -> "High"
                selected.size == 2 -> "Low"
                index == 0 -> "High"
                index == 1 -> "Moderate"
                else -> "Low"
            }
            result += choice.copy(label = "${height}p • $tier")
        }
    }

    val audioChoice = smallestAudio?.let { (format, estimate) ->
        val selector = if (format.directUrl != null) "npa|${format.formatId}" else format.formatId
        QualityChoice(
            height = 0,
            label = "Audio",
            formatSelector = selector,
            estimatedBytes = estimate.bytes,
            approximateSize = estimate.approximate || estimate.bytes == 0L
        )
    }
    if (audioChoice != null) result += audioChoice
    return result
}

private fun estimateFormatSize(format: AppVideoFormat, durationSeconds: Long): FormatSizeEstimate {
    val exactSize = format.fileSize.takeIf { it > 0L }
        ?: format.fileSizeApproximate.takeIf { it > 0L }
    if (exactSize != null) return FormatSizeEstimate(exactSize, false)

    val bitrateKbps = (if (format.audioOnly || format.vcodec == "none") format.abr else format.tbr)
        .takeIf { it > 0.0 }
    if (bitrateKbps != null && durationSeconds > 0L) {
        val estimated = (bitrateKbps * 1000.0 / 8.0 * durationSeconds).toLong()
        if (estimated > 0L) return FormatSizeEstimate(estimated, true)
    }
    return FormatSizeEstimate(0L, true)
}

private fun formatSize(bytes: Long): String {    if (bytes <= 0) return "الحجم غير معروف"
    val mb = bytes / 1024.0 / 1024.0
    return if (mb >= 1024) String.format(Locale.US, "%.2f GB", mb / 1024) else String.format(Locale.US, "%.1f MB", mb)
}

private fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "غير معروفة"
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun friendlyError(error: Throwable): String =
    (error.message ?: error.javaClass.simpleName).lineSequence().firstOrNull()?.take(220) ?: "خطأ غير معروف"

@Composable
private fun AnimatedStripedProgressBar(
    modifier: Modifier = Modifier,
    color: Color
) {
    val transition = rememberInfiniteTransition(label = "striped-progress")
    val offset by transition.animateFloat(
        initialValue = 0f,
        targetValue = 24f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = LinearEasing)
        ),
        label = "stripe-offset"
    )

    Canvas(modifier = modifier) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(
            color = color.copy(alpha = 0.16f),
            cornerRadius = radius
        )

        val clip = Path().apply {
            addRoundRect(RoundRect(0f, 0f, size.width, size.height, radius))
        }
        clipPath(clip) {
            var x = -size.height * 2f + offset
            while (x < size.width + size.height) {
                val stripe = Path().apply {
                    moveTo(x, size.height)
                    lineTo(x + size.height, size.height)
                    lineTo(x + size.height * 2f, 0f)
                    lineTo(x + size.height, 0f)
                    close()
                }
                drawPath(stripe, color = color)
                x += size.height * 1.5f
            }
        }
    }
}
