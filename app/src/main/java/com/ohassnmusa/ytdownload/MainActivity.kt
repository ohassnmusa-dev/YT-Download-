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
import com.ohassnmusa.ytdownload.NativeVideoInfo
import com.ohassnmusa.ytdownload.NativeVideoFormat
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

private data class QualityChoice(
    val height: Int,
    val label: String,
    val formatSelector: String,    val estimatedBytes: Long,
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
    val formatSelector: String, val qualityLabel: String, val estimatedBytes: Long, val height: Int,
    val approximateSize: Boolean = false
) {
    var state by mutableStateOf("queued")
    var progress by mutableFloatStateOf(0f)
    var elapsedSeconds by mutableLongStateOf(0L)
    var detail by mutableStateOf("في قائمة الانتظار")
    var outputUri by mutableStateOf<String?>(null)
    val pauseRequested = AtomicBoolean(false)
    val cancelRequested = AtomicBoolean(false)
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
    var video by remember { mutableStateOf<NativeVideoInfo?>(null) }
    var choices by remember { mutableStateOf<List<QualityChoice>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<VideoSearchResult>>(emptyList()) }
    var loadingResultUrl by remember { mutableStateOf<String?>(null) }
    var previewMode by remember { mutableStateOf(false) }
    var previewVideoUrl by remember { mutableStateOf<String?>(null) }
    var previewStreamUrl by remember { mutableStateOf<String?>(null) }
    var previewTitle by remember { mutableStateOf("") }
    var previewError by remember { mutableStateOf("") }
    var previewVideoView by remember { mutableStateOf<VideoView?>(null) }
    var refinedVideoMetadata by remember { mutableStateOf<VideoResCacheInfo?>(null) }
    var selectedVideoUrl by remember { mutableStateOf<String?>(null) }
    val newPipeRefreshJobs = remember { mutableMapOf<String, Job>() }
    val prefetchedVideoInfo = remember { mutableStateMapOf<String, Pair<NativeVideoInfo, List<QualityChoice>>>() }
    val prefetchJobs = remember { mutableMapOf<String, Job>() }
    val prefetchSemaphore = remember { Semaphore(3) }
    var openFormatsAfterInspect by remember { mutableStateOf(false) }
    var inspectRequestId by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var showFormatsDialog by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressLine by remember { mutableStateOf("") }
    var engineReady by remember { mutableStateOf(false) }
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
    var videoPreparing by remember { mutableStateOf(false) }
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
    val prefs = remember { context.getSharedPreferences("yt_download_preferences", android.content.Context.MODE_PRIVATE) }
    val searchHistory = remember {
        mutableStateListOf<String>().apply {
            runCatching {
                val json = JSONArray(prefs.getString("search_history", "[]") ?: "[]")
                for (index in 0 until json.length()) {
                    val term = json.optString(index).trim()
                    if (term.isNotBlank() && !contains(term)) add(term)
                }
            }
        }
    }
    var youtubeCookieCount by remember { mutableIntStateOf(0) }
    var youtubeCookieStatus by remember { mutableStateOf("") }
    var cookiesImportBusy by remember { mutableStateOf(false) }
    val cookieImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                cookiesImportBusy = true
                youtubeCookieStatus = "جارٍ استيراد الجلسة وتشفيرها..."
                runCatching {
                    withContext(Dispatchers.IO) {
                        YoutubeCookieStore.importCookieFile(context.applicationContext, uri)
                    }
                }.onSuccess { count ->
                    youtubeCookieCount = count
                    youtubeCookieStatus = "تم حفظ $count ملف Cookie محلياً بصورة مشفرة."
                }.onFailure { error ->
                    youtubeCookieStatus = friendlyError(error)
                }
                cookiesImportBusy = false
            }
        }
    }
    var selectedTheme by remember { mutableStateOf(prefs.getString("theme", "emerald") ?: "emerald") }
    var buttonColor by remember { mutableStateOf(prefs.getString("button_color", "green") ?: "green") }
    var language by remember { mutableStateOf(prefs.getString("language", "ar") ?: "ar") }
    fun tr(ar: String, en: String) = if (language == "ar") ar else en

    LaunchedEffect(Unit) {
        YoutubeCookieStore.initialize(context.applicationContext)
        youtubeCookieCount = withContext(Dispatchers.IO) { YoutubeCookieStore.cookieCount() }
    }

    fun saveSearchHistoryTerm(raw: String) {
        val term = raw.trim()
        if (term.isBlank() || normalizeYouTubeDirectUrl(term) != null ||
            term.contains("://") || term.startsWith("www.", ignoreCase = true)) return
        val updated = (listOf(term) + searchHistory.filterNot { it.equals(term, ignoreCase = true) }).take(15)
        searchHistory.clear()
        searchHistory.addAll(updated)
        val json = JSONArray()
        updated.forEach(json::put)
        prefs.edit().putString("search_history", json.toString()).apply()
    }

    fun clearSearchHistory() {
        searchHistory.clear()
        prefs.edit().remove("search_history").apply()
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

    fun taskOutputBaseName(task: DownloadTask): String {
        val safeTitle = task.title.replace(Regex("""[\\/:*?"<>|]"""), "_").take(120)
        val safeQuality = task.qualityLabel.replace(' ', '_').replace('•', '-')
        return "${safeTitle}-${safeQuality}-${task.id.takeLast(8)}"
    }

    fun taskOutputBaseFile(task: DownloadTask): File =
        File(downloadFolder(), taskOutputBaseName(task))

    fun cleanupTaskOutput(task: DownloadTask) {
        task.outputUri?.let { reference ->
            runCatching {
                if (reference.startsWith("content://")) {
                    context.contentResolver.delete(Uri.parse(reference), null, null)
                } else {
                    File(reference).delete()
                }
            }
        }
        val prefix = taskOutputBaseName(task)
        downloadFolder().listFiles()
            ?.filter { it.name == prefix || it.name.startsWith("$prefix.") }
            ?.forEach { runCatching { it.delete() } }
    }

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
                put("approximateSize", task.approximateSize)
                put("height", task.height)
                put("elapsedSeconds", task.elapsedSeconds)
                put("detail", task.detail)
                put("state", task.state)
                put("progress", task.progress.toDouble())
                put("outputUri", task.outputUri ?: "")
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
                    item.optLong("estimatedBytes"), item.optInt("height"),
                    item.optBoolean("approximateSize", true))
                task.elapsedSeconds = item.optLong("elapsedSeconds", 0L).coerceAtLeast(0L)
                val savedState = item.optString("state", if (legacyHistory) "completed" else "paused")
                task.state = when (savedState) {
                    "completed" -> "completed"
                    "failed" -> "failed"
                    "cancelled", "cancelling" -> "cancelled"
                    else -> "paused"
                }
                task.outputUri = item.optString("outputUri").takeIf { it.isNotBlank() }
                task.cancelRequested.set(task.state == "cancelled")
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

    fun publishVideoToGallery(source: File): Uri? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val mime = when (source.extension.lowercase(Locale.ROOT)) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            else -> "video/*"
        }
        val values = android.content.ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/YT Download")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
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

    fun publishAudioToLibrary(source: File): Uri? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val mime = when (source.extension.lowercase(Locale.ROOT)) {
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            else -> "audio/*"
        }
        val values = android.content.ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/YT Download")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: error("تعذر فتح ملف الصوت")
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
        downloadFolder().listFiles()?.filter {
            it.isFile && it.length() > 0L &&
                !it.name.endsWith(".part") &&
                !it.name.contains(".range") &&
                !it.name.endsWith(".merge") &&
                !it.name.endsWith(".muxing") &&
                !it.name.contains(".video.") &&
                !it.name.contains(".audio.")
        }?.forEach { file -> val ext = file.extension.lowercase(Locale.ROOT); val kind = if (ext in setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac")) "audio" else if (ext in setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp")) "video" else "file"; found.add(DownloadedFile(file, mediaKind = kind)) }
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

    fun deleteTask(task: DownloadTask) {
        if (task.state == "running" || task.state == "pausing" || task.state == "cancelling") return
        cleanupTaskOutput(task)
        task.outputUri = null
        downloadTasks.remove(task)
        saveCompletedHistory()
        refreshFiles()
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
        try {
            withContext(Dispatchers.IO) { NewPipeExtractorEngine.initialize(context.applicationContext) }
            engineReady = true
            engineVersion = "NewPipe Extractor 0.26.3 + BotGuard"
            status = "محرك NewPipe جاهز للاستخراج والتنزيل."
            refreshFiles()
        } catch (e: Exception) {
            engineReady = false
            status = "تعذر تهيئة NewPipe: ${friendlyError(e)}"
            engineVersion = "غير جاهز"
        }
    }

    LaunchedEffect(downloadTasks.size) {
        while (true) {
            delay(1000L)
            downloadTasks.filter { it.state == "running" }.forEach { it.elapsedSeconds += 1L }
        }
    }

    suspend fun fetchVideoInfo(videoUrl: String, processId: String): Pair<NativeVideoInfo, List<QualityChoice>> =
        withContext(Dispatchers.IO) {
            val info = NewPipeExtractorEngine.extractVideoInfo(videoUrl)
            info to buildSmallestChoices(info)
        }

    fun refreshNewPipeMetadata(videoUrl: String, fallback: VideoResCacheInfo? = null) {
        selectedVideoUrl = videoUrl
        if (newPipeRefreshJobs[videoUrl]?.isActive == true) return
        refinedVideoMetadata = YoutubeLinkRefresher.cached(videoUrl) ?: fallback
        val job = scope.launch {
            val refreshed = runCatching {
                withContext(Dispatchers.IO) { YoutubeLinkRefresher.refresh(videoUrl) }
            }.getOrNull()
            if (refreshed != null && selectedVideoUrl == videoUrl) {
                refinedVideoMetadata = refreshed
                searchResults = searchResults.map { item ->
                    if (item.url == videoUrl) item.copy(
                        title = refreshed.title,
                        thumbnail = refreshed.thumbnailUrl ?: item.thumbnail,
                        uploader = refreshed.uploader.ifBlank { item.uploader },
                        duration = refreshed.durationSeconds.takeIf { it > 0 } ?: item.duration
                    ) else item
                }
            }
        }
        newPipeRefreshJobs[videoUrl] = job
    }

    fun inspectVideo(input: String = url, showFormatsOnComplete: Boolean = false) {
        val queryOrUrl = input.trim()
        val normalizedVideoUrl = normalizeYouTubeDirectUrl(queryOrUrl)
        val isYoutubeLink = normalizedVideoUrl != null
        val looksLikeWebUrl = queryOrUrl.contains("://") || queryOrUrl.startsWith("www.", ignoreCase = true) ||
            queryOrUrl.startsWith("youtube.com/", ignoreCase = true) ||
            queryOrUrl.startsWith("m.youtube.com/", ignoreCase = true) ||
            queryOrUrl.startsWith("youtu.be/", ignoreCase = true)
        if (!engineReady) { status = "محرك التنزيل لا يزال قيد التهيئة أو تعذر تشغيله."; return }
        if (queryOrUrl.length < 2) { status = "اكتب اسم فيديو أو ألصق رابط YouTube."; return }
        if (looksLikeWebUrl && !isYoutubeLink) {
            status = "يدعم البحث والتحميل روابط YouTube فقط."
            return
        }
        if (!isYoutubeLink) saveSearchHistoryTerm(queryOrUrl)

        inspectRequestId += 1
        val requestId = inspectRequestId
        openFormatsAfterInspect = showFormatsOnComplete
        busy = true
        video = null
        choices = emptyList()
        if (!showFormatsOnComplete) searchResults = emptyList()
        if (!isYoutubeLink) {
            selectedVideoUrl = null
            refinedVideoMetadata = null
        }

        scope.launch {
            try {
                if (!isYoutubeLink) {
                    status = "جارٍ البحث في YouTube..."
                    val foundResults = withContext(Dispatchers.IO) {
                        val fastResults = runCatching { YouTubeFastSearch.search(queryOrUrl, 20) }
                            .getOrDefault(emptyList())
                        if (fastResults.isNotEmpty()) {
                            fastResults.map { item ->
                                VideoSearchResult(item.title, item.url, item.thumbnail, item.uploader, item.durationSeconds)
                            }
                        } else {
                            NewPipeExtractorEngine.search(queryOrUrl, 20).map { item ->
                                VideoSearchResult(item.title, item.url, item.thumbnailUrl, item.uploader, item.durationSeconds)
                            }
                        }
                    }
                    if (requestId != inspectRequestId) return@launch
                    searchResults = foundResults
                    status = if (foundResults.isEmpty()) "لم نعثر على نتائج. جرّب كلمات بحث أخرى." else "تم العثور على ${foundResults.size} نتائج بسرعة. جارٍ تجهيز بيانات أول 3 نتائج..."                    // Prioritise only the first few results to keep the UI responsive.
                    foundResults.take(3).forEach { result ->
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
                    val directVideoUrl = requireNotNull(normalizedVideoUrl)
                    val cached = prefetchedVideoInfo[directVideoUrl]
                    val (info, found) = if (cached != null) {
                        cached
                    } else {
                        status = "جارٍ فحص فيديو YouTube / Shorts واستخراج التنسيقات..."
                        fetchVideoInfo(directVideoUrl, VIDEO_INFO_PROCESS_ID)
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
                if (requestId == inspectRequestId) {
                    busy = false
                    loadingResultUrl = null
                }
            }
        }
    }

    fun openSearchResult(result: VideoSearchResult) {
        url = result.url
        loadingResultUrl = result.url
        val immediateMetadata = YoutubeLinkRefresher.cached(result.url)
            ?: VideoResCacheInfo(result.url, result.title, result.uploader, result.thumbnail, result.duration, System.currentTimeMillis())
        refinedVideoMetadata = immediateMetadata
        refreshNewPipeMetadata(result.url, immediateMetadata)
        scope.launch {
            prefetchJobs[result.url]?.join()
            val prepared = prefetchedVideoInfo[result.url]
            if (prepared != null) {
                video = prepared.first
                choices = prepared.second
                openFormatsAfterInspect = false
                showFormatsDialog = prepared.second.isNotEmpty()
                status = if (prepared.second.isEmpty()) tr("لم تتوفر صيغ لهذا الفيديو", "No formats are available for this video") else tr("تم تجهيز الفيديو. اختر الجودة.", "Video ready. Choose quality.")
                busy = false
                loadingResultUrl = null
            } else {
                inspectVideo(result.url, true)
            }
        }
    }

    fun openOnlinePreview(result: VideoSearchResult) {
        previewMode = true
        previewVideoUrl = result.url
        previewStreamUrl = null
        previewTitle = result.title
        previewError = ""
        videoPreparing = true
        videoIsPlaying = true
        videoDuration = result.duration * 1000
        videoPosition = 0
        selectedMedia = null
        page = "player"
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    NewPipeExtractorEngine.resolvePreviewStreamUrl(result.url)
                }
            }.onSuccess { streamUrl ->
                if (previewVideoUrl == result.url) {
                    previewStreamUrl = streamUrl
                    previewError = ""
                }
            }.onFailure { error ->
                if (previewVideoUrl == result.url) {
                    previewError = friendlyError(error)
                    videoPreparing = false
                }
            }
        }
    }

    fun launchTask(task: DownloadTask) {
        if (task.state == "completed" || task.state == "cancelled" || task.state == "cancelling" || downloadJobs[task.id]?.isActive == true) return
        task.pauseRequested.set(false)
        task.cancelRequested.set(false)
        downloadJobs[task.id] = scope.launch {
            downloadSemaphore.withPermit {
                if (task.cancelRequested.get()) {
                    withContext(Dispatchers.IO) { cleanupTaskOutput(task) }
                    task.outputUri = null
                    task.state = "cancelled"
                    task.detail = "تم إلغاء التنزيل وحذف الملف الجزئي"
                    saveCompletedHistory()
                    refreshFiles()
                    return@withPermit
                }
                if (task.pauseRequested.get()) return@withPermit
                task.state = "running"
                task.detail = "جارٍ التنزيل عبر NewPipe..."
                saveCompletedHistory()
                try {
                    val output = withContext(Dispatchers.IO) {
                        val folder = downloadFolder()
                        if (!folder.exists() && !folder.mkdirs()) error("تعذر إنشاء مجلد التنزيل")
                        NewPipeNativeDownloader.download(
                            videoUrl = task.sourceUrl,
                            formatSelector = task.formatSelector,
                            targetHeight = task.height,
                            outputBase = File(folder, taskOutputBaseName(task)),
                            shouldStop = { task.pauseRequested.get() || task.cancelRequested.get() },
                            onProgress = { pct, eta, line ->
                                task.progress = pct.coerceIn(0f, 100f)
                                                task.detail = if (eta > 0) "${line} • المتبقي ${formatElapsed(eta)}" else line.take(130)
                            }
                        )
                    }
                    if (task.cancelRequested.get() || task.pauseRequested.get()) {
                        throw java.io.InterruptedIOException("Download paused or cancelled")
                    }
                    val published = runCatching {
                        withContext(Dispatchers.IO) {
                            if (task.height == 0) publishAudioToLibrary(output) else publishVideoToGallery(output)
                        }
                    }.getOrNull()
                    task.outputUri = published?.toString() ?: output.absolutePath
                    if (task.cancelRequested.get()) throw java.io.InterruptedIOException("Download cancelled")
                    val finalSize = output.length().takeIf { it > 0L }?.let { formatSize(it) } ?: "الحجم النهائي غير معروف"
                    val finalTime = formatElapsed(task.elapsedSeconds)
                    task.detail = when {
                        published != null && task.height == 0 -> "اكتمل تنزيل الصوت • $finalSize • $finalTime • Music/YT Download"
                        published != null -> "اكتمل التنزيل • $finalSize • $finalTime • Movies/YT Download"
                        task.height == 0 -> "اكتمل تنزيل الصوت • $finalSize • $finalTime، لكن تعذّر نقله إلى Music/YT Download"
                        else -> "اكتمل التنزيل • $finalSize • $finalTime، لكن تعذّر نقله إلى Movies/YT Download"
                    }
                    task.progress = 100f
                    task.state = "completed"
                    saveCompletedHistory()
                    refreshFiles()
                } catch (e: Exception) {
                    if (task.cancelRequested.get()) {
                        withContext(Dispatchers.IO) { cleanupTaskOutput(task) }
                        task.outputUri = null
                        task.state = "cancelled"
                        task.detail = "تم إلغاء التنزيل وحذف الملف الجزئي"
                    } else if (task.pauseRequested.get()) {
                        task.state = "paused"
                        task.detail = "متوقف مؤقتاً — يمكن الاستمرار"
                    } else {
                        task.state = "failed"
                        task.detail = friendlyError(e)
                    }
                    saveCompletedHistory()
                    refreshFiles()
                }
            }
        }
    }

    fun startDownload(choice: QualityChoice) {
        val info = video ?: return
        val task = DownloadTask("yt-${UUID.randomUUID()}", info.title ?: "YouTube video", info.thumbnail, info.webpageUrl ?: url.trim(), choice.formatSelector, choice.label, choice.estimatedBytes, choice.height, choice.approximateSize)
        downloadTasks.add(0, task)
        saveCompletedHistory()
        page = "downloads"
        launchTask(task)
    }

    fun pauseTask(task: DownloadTask) {
        if (task.state != "running") return
        task.pauseRequested.set(true)
        NewPipeNativeDownloader.cancel(taskOutputBaseFile(task))
        task.state = "pausing"
        task.detail = "جارٍ إيقاف العملية لحفظ الجزء المنزّل..."
        saveCompletedHistory()
        
    }

    fun resumeTask(task: DownloadTask) {
        if (task.state != "paused" && task.state != "failed" && task.state != "queued") return
        task.detail = "جارٍ استئناف التنزيل من الجزء المحفوظ..."
        launchTask(task)
    }

    fun cancelTask(task: DownloadTask) {
        if (task.state != "running" && task.state != "queued" && task.state != "paused" && task.state != "failed") return
        val jobIsActive = downloadJobs[task.id]?.isActive == true
        task.pauseRequested.set(false)
        task.cancelRequested.set(true)
        NewPipeNativeDownloader.cancel(taskOutputBaseFile(task))
        task.state = "cancelling"
        task.detail = "جارٍ الإلغاء وحذف الملف الجزئي..."
        saveCompletedHistory()
        if (!jobIsActive) {
            scope.launch {
                withContext(Dispatchers.IO) { cleanupTaskOutput(task) }
                task.outputUri = null
                task.state = "cancelled"
                task.detail = "تم إلغاء التنزيل وحذف الملف الجزئي"
                saveCompletedHistory()
                refreshFiles()
            }
        }
    }
    fun cancelDownload() {
        // Invalidate the request so late extraction results cannot repaint the screen.
        inspectRequestId += 1
        openFormatsAfterInspect = false
        busy = false
        progress = 0f
        progressLine = ""
        status = "تم إلغاء الفحص."
        video = null
        choices = emptyList()
        prefetchJobs.values.forEach { it.cancel() }
        prefetchJobs.clear()
    }

    fun updateEngine() {
        status = "NewPipe Extractor مدمج مع التطبيق؛ تحديثه يتطلب إصداراً جديداً."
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
                                    singleLine = true, shape = RoundedCornerShape(16.dp),
                                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { inspectVideo() })
                                )
                                if (searchResults.isEmpty() && !busy && video == null && searchHistory.isNotEmpty()) {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = pageBackground),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(tr("سجل البحث", "Search history"), color = mutedText, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                                IconButton(onClick = { clearSearchHistory() }) {
                                                    Icon(Icons.Default.Delete, contentDescription = tr("مسح السجل", "Clear history"), tint = mutedText)
                                                }
                                            }
                                            searchHistory.forEach { term ->
                                                Row(
                                                    Modifier.fillMaxWidth().clickable {
                                                        url = term
                                                        inspectVideo(term)
                                                    }.padding(vertical = 7.dp, horizontal = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text("◷", color = mutedText, fontSize = 21.sp)
                                                    Spacer(Modifier.width(12.dp))
                                                    Text(term, color = foreground, modifier = Modifier.weight(1f), maxLines = 1)
                                                    Text("↖", color = mutedText, fontSize = 18.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                                Button(
                                    onClick = { inspectVideo() }, enabled = !busy && engineReady,
                                    modifier = Modifier.fillMaxWidth().height(54.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = buttonAccent),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (busy) tr("جارٍ البحث أو الفحص...", "Searching or checking...") else if (normalizeYouTubeDirectUrl(url.trim()) != null) tr("فحص الرابط", "Check link") else tr("بحث في YouTube", "Search YouTube"), color = Color.White, fontWeight = FontWeight.Bold)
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
                                            openOnlinePreview(result)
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
                                                Text(tr("تشغيل المعاينة", "Play preview"), color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                            IconButton(onClick = { openSearchResult(result) }) {
                                                if (loadingResultUrl == result.url) {
                                                    CircularProgressIndicator(Modifier.size(25.dp), color = accent, strokeWidth = 2.dp)
                                                } else {
                                                    Icon(Icons.Default.Download, contentDescription = tr("تنزيل", "Download"), tint = accent)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (video == null) {
                            refinedVideoMetadata?.let { metadata ->
                                Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (!metadata.thumbnailUrl.isNullOrBlank()) {
                                            AsyncImage(model = metadata.thumbnailUrl, contentDescription = "Video thumbnail", modifier = Modifier.fillMaxWidth().height(170.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                        }
                                        Text(metadata.title, color = foreground, fontWeight = FontWeight.Bold, maxLines = 2)
                                        if (metadata.uploader.isNotBlank()) Text(tr("القناة", "Channel") + ": " + metadata.uploader, color = mutedText, fontSize = 12.sp)
                                        if (metadata.durationSeconds > 0) Text(tr("المدة", "Duration") + ": " + formatDuration(metadata.durationSeconds), color = mutedText, fontSize = 12.sp)
                                        Text(if (busy) tr("يتم تجهيز بيانات التنسيقات عبر NewPipe...", "Format details are being prepared by NewPipe...") else status, color = if (busy) accent else mutedText, fontSize = 11.sp, maxLines = 3)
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
                                                    Text(task.qualityLabel + " • " + (if (task.approximateSize) "~" else "") + formatSize(task.estimatedBytes), color = mutedText, fontSize = 11.sp)
                                                    Text(when(task.state) { "queued" -> tr("في الانتظار", "Queued"); "running" -> tr("قيد التحميل", "Downloading"); "pausing" -> tr("جارٍ الإيقاف", "Pausing"); "paused" -> tr("متوقف مؤقتاً", "Paused"); "completed" -> tr("مكتمل", "Completed"); "cancelling" -> tr("جارٍ الإلغاء", "Cancelling"); "cancelled" -> tr("ملغي", "Cancelled"); else -> tr("فشل", "Failed") }, color = when(task.state) { "completed" -> accent; "failed" -> Color(0xFFFF7777); else -> mutedText }, fontSize = 11.sp)
                                                }                                            }
                                            LinearProgressIndicator(progress = { task.progress / 100f }, modifier = Modifier.fillMaxWidth(), color = accent)
                                            Text("${task.progress.toInt()}% • ${task.detail}", color = mutedText, fontSize = 10.sp, maxLines = 3)
                                            Text(tr("الوقت المنقضي: ", "Elapsed: ") + formatElapsed(task.elapsedSeconds), color = mutedText, fontSize = 10.sp)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (task.state == "running") OutlinedButton(onClick = { pauseTask(task) }, modifier = Modifier.weight(1f)) { Text(tr("إيقاف مؤقت", "Pause")) }
                                                else if (task.state == "paused" || task.state == "failed") Button(onClick = { resumeTask(task) }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)) { Text(tr("استمرار", "Resume")) }
                                                if (task.state == "queued" || task.state == "running" || task.state == "paused" || task.state == "failed") OutlinedButton(onClick = { cancelTask(task) }, modifier = Modifier.weight(1f)) { Text(tr("إلغاء", "Cancel")) }
                                                if (task.state == "completed") OutlinedButton(onClick = { deleteTask(task) }, modifier = Modifier.weight(1f)) { Text(tr("حذف الفيديو", "Delete file")) }
                                                if (task.state == "cancelled") TextButton(onClick = { deleteTask(task) }, modifier = Modifier.weight(1f)) { Text(tr("إزالة", "Remove")) }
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
                                                videoPreparing = true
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
                        if (previewMode) {
                            DisposableEffect(previewVideoUrl) {
                                onDispose {
                                    previewVideoView?.let { runCatching { it.stopPlayback() } }
                                    previewVideoView = null
                                }
                            }
                            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(previewTitle, color = foreground, fontWeight = FontWeight.Bold, maxLines = 2)
                                Box(
                                    Modifier.weight(1f).fillMaxWidth().background(Color.Black, RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    previewStreamUrl?.let { streamUrl ->
                                        key(streamUrl) {
                                            AndroidView(
                                                factory = { ctx ->
                                                    VideoView(ctx).apply {
                                                        keepScreenOn = true
                                                        val controller = MediaController(ctx)
                                                        controller.setAnchorView(this)
                                                        setMediaController(controller)
                                                        setOnPreparedListener { player ->
                                                            videoPreparing = false
                                                            videoDuration = player.duration
                                                            if (videoIsPlaying) start() else pause()
                                                        }
                                                        setOnErrorListener { _, _, _ ->
                                                            videoPreparing = false
                                                            videoIsPlaying = false
                                                            previewError = tr("تعذر تشغيل معاينة هذا الفيديو.", "Unable to play this video preview.")
                                                            true
                                                        }
                                                        setVideoURI(Uri.parse(streamUrl))
                                                        previewVideoView = this
                                                    }
                                                },
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                    if (videoPreparing) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            CircularProgressIndicator(color = accent, strokeWidth = 3.dp)
                                            Text(tr("جارٍ تجهيز مشغل الفيديو...", "Preparing video player..."), color = Color.White, fontSize = 12.sp)
                                        }
                                    }
                                    if (previewError.isNotBlank()) {
                                        Text(previewError, color = Color.White, modifier = Modifier.padding(18.dp))
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            previewVideoView?.start()
                                            videoIsPlaying = true
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = buttonAccent),
                                        enabled = previewStreamUrl != null
                                    ) { Text(tr("تشغيل", "Play")) }
                                    OutlinedButton(
                                        onClick = {
                                            previewVideoView?.pause()
                                            videoIsPlaying = false
                                        },
                                        modifier = Modifier.weight(1f),
                                        enabled = previewStreamUrl != null
                                    ) { Text(tr("إيقاف مؤقت", "Pause")) }
                                    OutlinedButton(
                                        onClick = {
                                            previewVideoView?.stopPlayback()
                                            previewVideoView = null
                                            previewMode = false
                                            previewVideoUrl = null
                                            previewStreamUrl = null
                                            previewError = ""
                                            videoPreparing = false
                                            page = "home"
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text(tr("رجوع", "Back")) }
                                }
                                Text(
                                    tr("المعاينة تستخدم رابط بث مؤقتاً ولا تحفظه في سجل التطبيق.", "Preview uses a temporary stream URL and does not save it to app history."),
                                    color = mutedText,
                                    fontSize = 10.sp
                                )
                            }
                        } else {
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
                                                    videoPreparing = false
                                                    videoDuration = player.duration
                                                    videoResumePosition = if (videoResumePosition > 0) videoResumePosition else prefs.getInt("resume_${mediaFile.uri}", 0)
                                                    if (videoResumePosition > 0) seekTo(videoResumePosition)
                                                    runCatching { player.playbackParams = player.playbackParams.setSpeed(videoSpeed) }
                                                    if (videoIsPlaying) start() else pause()
                                                }
                                                setOnErrorListener { _, _, _ ->
                                                    videoPreparing = false
                                                    videoIsPlaying = false
                                                    showPlayerControls = true
                                                    false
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
                                if (videoPreparing) {
                                    Column(
                                        Modifier.align(Alignment.Center)
                                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                                            .padding(horizontal = 22.dp, vertical = 18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(color = accent, strokeWidth = 3.dp)
                                        Text(tr("جارٍ تجهيز الفيديو...", "Preparing video..."), color = Color.White, fontSize = 12.sp)
                                    }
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
                    }
                    else -> Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)                    ) {
                        Text(tr("الإعدادات", "Settings"), color = foreground, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(tr("تسجيل الدخول إلى YouTube", "YouTube sign-in session"), color = foreground, fontWeight = FontWeight.Bold)
                                Text(
                                    tr(
                                        "استورد ملف cookies.txt أو JSON. تُحفظ الجلسة مشفرة محلياً باستخدام Android Keystore وتُستخدم مع طلبات YouTube المطابقة فقط.",
                                        "Import a Netscape cookies.txt or JSON export. The session is encrypted locally using Android Keystore and sent only with matching YouTube requests."
                                    ),
                                    color = mutedText,
                                    fontSize = 12.sp
                                )
                                Text(
                                    if (youtubeCookieCount > 0) tr("جلسة محفوظة • $youtubeCookieCount Cookies", "Session saved • $youtubeCookieCount cookies")
                                    else tr("لا توجد جلسة Cookies محفوظة", "No cookie session stored"),
                                    color = if (youtubeCookieCount > 0) accent else mutedText,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Button(
                                    onClick = { cookieImportLauncher.launch(arrayOf("*/*")) },
                                    enabled = !cookiesImportBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = buttonAccent)
                                ) {
                                    if (cookiesImportBusy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                                    else Icon(Icons.Default.Link, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (cookiesImportBusy) tr("جارٍ الاستيراد...", "Importing...") else tr("استيراد ملف Cookies", "Import cookies file"))
                                }
                                OutlinedButton(
                                    onClick = {
                                        YoutubeCookieStore.clear()
                                        youtubeCookieCount = 0
                                        youtubeCookieStatus = tr("تم حذف جلسة YouTube المحلية.", "Local YouTube session deleted.")
                                    },
                                    enabled = youtubeCookieCount > 0 && !cookiesImportBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(tr("حذف بيانات تسجيل الدخول", "Delete sign-in data"))
                                }
                                if (youtubeCookieStatus.isNotBlank()) Text(youtubeCookieStatus, color = mutedText, fontSize = 11.sp)
                                Text(
                                    tr("لا ترفع ملف Cookies إلى GitHub أو تشاركه. حذف الجلسة هنا يزيل النسخة المشفرة ومفتاحها المحلي.",
                                        "Never upload or share your cookie file. Deleting the session removes the encrypted copy and its local key."),
                                    color = mutedText,
                                    fontSize = 10.sp
                                )
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(tr("محرك التنزيل", "Download engine"), color = foreground, fontWeight = FontWeight.Bold)
                                Text("Download engine: $engineVersion", color = Muted, fontSize = 12.sp)
                                Text("NewPipe engine is bundled with this app.", color = Muted, fontSize = 12.sp)
                                Text(tr("يحتوي المحرك على QuickJS مدمجًا لتشغيل JavaScript المطلوب لبعض منصات الفيديو.", "The engine includes QuickJS for JavaScript required by some video platforms."), color = mutedText, fontSize = 11.sp)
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
                                Text(tr("حول التطبيق", "About app"), color = Color.White, fontWeight = FontWeight.Bold)
                                Text("YT Download • Version 2.0.6", color = mutedText, fontSize = 12.sp)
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
                            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(tr("فيديو", "Video"), color = accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                val videoChoices = choices.filter { it.height > 0 }.sortedByDescending { it.height }
                                videoChoices.chunked(3).forEach { rowChoices ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        rowChoices.forEach { choice ->
                                            Button(
                                                onClick = { showFormatsDialog = false; startDownload(choice) },
                                                modifier = Modifier.weight(1f).height(76.dp),
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 7.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = panelColor),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text("${choice.height}p", color = foreground, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                                    Text((if (choice.approximateSize) "~" else "") + formatSize(choice.estimatedBytes), color = mutedText, fontSize = 10.sp)
                                                }
                                            }
                                        }
                                        repeat(3 - rowChoices.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                                val audioChoice = choices.firstOrNull { it.height == 0 }
                                if (audioChoice != null) {
                                    Divider(color = mutedText.copy(alpha = 0.24f))
                                    Text(tr("صوت", "Audio"), color = accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Button(
                                        onClick = { showFormatsDialog = false; startDownload(audioChoice) },
                                        modifier = Modifier.fillMaxWidth().height(68.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = panelColor),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(tr("الصوت فقط", "Audio only"), color = foreground, fontWeight = FontWeight.Bold)
                                            Text((if (audioChoice.approximateSize) "~" else "") + formatSize(audioChoice.estimatedBytes), color = mutedText, fontSize = 11.sp)
                                        }
                                    }
                                }
                                if (videoChoices.isEmpty() && audioChoice == null) {
                                    Text(tr("لا توجد تنسيقات تنزيل متوافقة لهذا الفيديو.", "No compatible download formats are available."), color = mutedText)
                                }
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

/**
 * Accepts normal YouTube links, youtu.be short links and /shorts/{id}, then normalizes
 * every supported direct video link to a canonical watch URL understood by NewPipe.
 */
private fun normalizeYouTubeDirectUrl(input: String): String? {
    val raw = input.trim()
    if (raw.isBlank()) return null
    val candidate = when {
        raw.startsWith("https://", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true) -> raw
        raw.startsWith("www.", ignoreCase = true) ||
            raw.startsWith("youtube.com/", ignoreCase = true) ||
            raw.startsWith("m.youtube.com/", ignoreCase = true) ||
            raw.startsWith("music.youtube.com/", ignoreCase = true) ||
            raw.startsWith("youtu.be/", ignoreCase = true) ||
            raw.startsWith("youtube-nocookie.com/", ignoreCase = true) -> "https://$raw"
        else -> return null
    }
    val uri = runCatching { Uri.parse(candidate) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    val allowedHost = host == "youtu.be" || host == "youtube.com" ||
        host.endsWith(".youtube.com") || host == "youtube-nocookie.com" ||
        host.endsWith(".youtube-nocookie.com")
    if (!allowedHost) return null

    val segments = uri.pathSegments
    val id = when {
        host == "youtu.be" -> segments.firstOrNull()
        segments.firstOrNull() in setOf("shorts", "embed", "live", "v") -> segments.getOrNull(1)
        else -> uri.getQueryParameter("v")
    }?.trim().orEmpty()
    if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
    return "https://www.youtube.com/watch?v=$id"
}

private fun buildSmallestChoices(info: NativeVideoInfo): List<QualityChoice> {
    val durationSeconds = info.duration.toLong()
    val formats = info.formats

    // One smallest supported audio stream is shared by all video-only formats.
    val audioCandidates = formats
        .filter {
            it.vcodec == "none" && it.acodec != null && it.acodec != "none" &&
                it.formatId.isNotBlank() && it.suffix.lowercase(Locale.ROOT) in setOf("m4a", "mp4")
        }
        .distinctBy { it.formatId }
        .map { format -> Triple(format, estimateFormatSize(format, durationSeconds), format.abr) }

    val smallestAudio = audioCandidates.minWithOrNull(
        compareBy<Triple<NativeVideoFormat, FormatSizeEstimate, Double>> {
            if (it.second.bytes > 0L) it.second.bytes else Long.MAX_VALUE
        }.thenBy { if (it.third > 0.0) it.third else Double.MAX_VALUE }
    )

    val result = mutableListOf<QualityChoice>()
    for (height in listOf(1080, 720, 480, 360, 240, 144)) {
        val candidates = formats
            .filter {
                it.height == height && it.vcodec != null && it.vcodec != "none" &&
                    it.formatId.isNotBlank() &&
                    it.suffix.lowercase(Locale.ROOT) in setOf("mp4", "m4v")
            }
            .mapNotNull { format ->
                val videoSize = estimateFormatSize(format, durationSeconds)
                val hasAudio = format.acodec != null && format.acodec != "none"
                val choice = if (hasAudio) {
                    QualityChoice(height, "${height}p", format.formatId, videoSize.bytes, videoSize.approximate)
                } else {
                    val audio = smallestAudio ?: return@mapNotNull null
                    val totalSize = if (videoSize.bytes > 0L && audio.second.bytes > 0L) {
                        videoSize.bytes + audio.second.bytes
                    } else {
                        (videoSize.bytes + audio.second.bytes).takeIf { it > 0L } ?: 0L
                    }
                    QualityChoice(
                        height,
                        "${height}p",
                        format.formatId + "+" + audio.first.formatId,
                        totalSize,
                        videoSize.approximate || audio.second.approximate || totalSize <= 0L
                    )
                }
                Triple(choice, format.tbr, format.formatId)
            }

        // Exactly one entry per resolution: minimum total transfer size. Unknown sizes sort
        // after measured/estimated sizes; bitrate is only a tie-breaker, never the main selector.
        val smallest = candidates.minWithOrNull(
            compareBy<Triple<QualityChoice, Double, String>> {
                if (it.first.estimatedBytes > 0L) it.first.estimatedBytes else Long.MAX_VALUE
            }.thenBy {
                if (it.second > 0.0) it.second else Double.MAX_VALUE
            }.thenBy { it.third }
        )
        if (smallest != null) result += smallest.first
    }

    if (smallestAudio != null) {
        result += QualityChoice(
            0,
            "Audio only",
            smallestAudio.first.formatId,
            smallestAudio.second.bytes,
            smallestAudio.second.approximate || smallestAudio.second.bytes <= 0L
        )
    }
    return result
}

private fun estimateFormatSize(format: NativeVideoFormat, durationSeconds: Long): FormatSizeEstimate {
    if (format.fileSize > 0L) return FormatSizeEstimate(format.fileSize, false)
    if (format.fileSizeApproximate > 0L) return FormatSizeEstimate(format.fileSizeApproximate, true)

    val bitrateKbps = format.tbr.takeIf { it > 0 } ?: format.abr.takeIf { it > 0 }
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

private fun formatElapsed(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val hours = safe / 3600L
    val minutes = (safe % 3600L) / 60L
    val remaining = safe % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, remaining)
}

private fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "غير معروفة"
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun friendlyError(error: Throwable): String {
    val raw = (error.message ?: error.javaClass.simpleName)
        .lineSequence().firstOrNull().orEmpty()
    val normalized = raw.lowercase(Locale.ROOT)
    return when {
        normalized.contains("age-restricted") || normalized.contains("age restricted") ||
            normalized.contains("confirm your age") || normalized.contains("inappropriate for some users") ->
            "هذا الفيديو مقيّد بالعمر. سيحاول التطبيق مشغّل التضمين المسموح دون حساب، لكن إذا طلبت YouTube توثيق العمر فلن يمكن تنزيله دون حساب موثّق."
        normalized.contains("login_required") && (normalized.contains("not a bot") || normalized.contains("confirm that you're not a bot")) ->
            "رفض YouTube الطلب مؤقتاً وطلب تأكيد أنك لست روبوتاً. جرّب لاحقاً أو بدّل الشبكة."
        normalized.contains("login_required") ->
            "يتطلب هذا الفيديو تسجيل الدخول إلى YouTube أو أنه غير متاح للمشاهدة العامة."
        else -> raw.take(220).ifBlank { "خطأ غير معروف" }
    }
}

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
