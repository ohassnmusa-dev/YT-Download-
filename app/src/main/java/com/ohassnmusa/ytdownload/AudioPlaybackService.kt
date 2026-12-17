package com.ohassnmusa.ytdownload

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat

class AudioPlaybackService : Service() {
    companion object {
        const val ACTION_SET_QUEUE = "com.ohassnmusa.ytdownload.audio.SET_QUEUE"
        const val ACTION_PLAY = "com.ohassnmusa.ytdownload.audio.PLAY"
        const val ACTION_PAUSE = "com.ohassnmusa.ytdownload.audio.PAUSE"
        const val ACTION_NEXT = "com.ohassnmusa.ytdownload.audio.NEXT"
        const val ACTION_PREVIOUS = "com.ohassnmusa.ytdownload.audio.PREVIOUS"
        const val ACTION_STATE = "com.ohassnmusa.ytdownload.audio.STATE"
        const val EXTRA_URIS = "audio_uris"
        const val EXTRA_INDEX = "audio_index"
        const val EXTRA_TITLES = "audio_titles"
        const val EXTRA_IS_PLAYING = "audio_is_playing"
        const val EXTRA_CURRENT_URI = "audio_current_uri"
        private const val CHANNEL_ID = "yt_audio_playback"
        private const val NOTIFICATION_ID = 7401
    }

    private val queue = mutableListOf<Uri>()
    private val titles = mutableListOf<String>()
    private var currentIndex = -1
    private var player: MediaPlayer? = null
    private var session: MediaSessionCompat? = null
    private var isPreparing = false
    private var isPlaying = false
    private var currentTitle = "YT Download"

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        session = MediaSessionCompat(this, "YTDownloadAudio").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onSkipToNext() = playIndex(currentIndex + 1)
                override fun onSkipToPrevious() = playIndex((currentIndex - 1).coerceAtLeast(0))
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_QUEUE -> {
                val values = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
                queue.clear()
                queue.addAll(values.map { Uri.parse(it) })
                titles.clear()
                titles.addAll(intent.getStringArrayListExtra(EXTRA_TITLES).orEmpty())
                val requested = intent.getIntExtra(EXTRA_INDEX, 0)
                if (queue.isNotEmpty()) {
                    startForeground(NOTIFICATION_ID, buildNotification())
                    playIndex(requested.coerceIn(queue.indices))
                } else stopSelf()
            }
            ACTION_PLAY -> resumePlayback()
            ACTION_PAUSE -> pausePlayback()
            ACTION_NEXT -> playIndex(currentIndex + 1)
            ACTION_PREVIOUS -> playIndex((currentIndex - 1).coerceAtLeast(0))
        }
        return START_NOT_STICKY
    }

    private fun playIndex(index: Int) {
        if (index !in queue.indices) {
            if (index >= queue.size && queue.isNotEmpty()) {
                pausePlayback()
                runCatching { player?.seekTo(0) }
            }
            return
        }
        currentIndex = index
        isPreparing = true
        isPlaying = false
        releasePlayer()
        val next = MediaPlayer()
        next.setWakeMode(this, android.os.PowerManager.PARTIAL_WAKE_LOCK)
        player = next
        try {
            next.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            next.setOnPreparedListener {
                isPreparing = false
                it.start()
                isPlaying = true
                currentTitle = titles.getOrNull(currentIndex)?.takeIf { it.isNotBlank() } ?: queue[currentIndex].lastPathSegment ?: "Audio"
                updateSessionAndNotification()
                broadcastState()
            }
            next.setOnCompletionListener {
                if (currentIndex + 1 < queue.size) playIndex(currentIndex + 1)
                else {
                    isPlaying = false
                    updateSessionAndNotification()
                    broadcastState()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            next.setOnErrorListener { _, _, _ ->
                isPreparing = false
                isPlaying = false
                if (currentIndex + 1 < queue.size) playIndex(currentIndex + 1)
                else {
                    updateSessionAndNotification()
                    broadcastState()
                }
                true
            }
            next.setDataSource(this, queue[currentIndex])
            next.prepareAsync()
            updateSessionAndNotification()
            broadcastState()
        } catch (_: Exception) {
            isPreparing = false
            isPlaying = false
            if (currentIndex + 1 < queue.size) playIndex(currentIndex + 1)
            else {
                updateSessionAndNotification()
                broadcastState()
            }
        }
    }

    private fun resumePlayback() {
        val active = player
        if (active == null) {
            if (queue.isNotEmpty()) playIndex(currentIndex.coerceAtLeast(0))
            return
        }
        if (isPreparing) return
        runCatching { active.start() }.onSuccess {
            isPlaying = true
            updateSessionAndNotification()
            broadcastState()
        }
    }

    private fun pausePlayback() {
        runCatching { if (player?.isPlaying == true) player?.pause() }
        isPlaying = false
        updateSessionAndNotification()
        broadcastState()
    }

    private fun releasePlayer() {
        runCatching {
            player?.setOnCompletionListener(null)
            player?.setOnErrorListener(null)
            player?.release()
        }
        player = null
    }

    private fun updateSessionAndNotification() {
        val state = when {
            isPlaying -> PlaybackStateCompat.STATE_PLAYING
            isPreparing -> PlaybackStateCompat.STATE_BUFFERING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        session?.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "YT Download")
                .build()
        )
        session?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(state, player?.currentPosition?.toLong() ?: 0L, if (isPlaying) 1f else 0f)
                .build()
        )
        if (queue.isNotEmpty()) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 1, packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun action(label: String, action: String, icon: Int, request: Int) =
            NotificationCompat.Action.Builder(
                icon, label,
                PendingIntent.getService(
                    this, request, Intent(this, AudioPlaybackService::class.java).setAction(action),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            ).build()

        val playPauseAction = if (isPlaying) {
            action("إيقاف مؤقت", ACTION_PAUSE, android.R.drawable.ic_media_pause, 3)
        } else {
            action("تشغيل", ACTION_PLAY, android.R.drawable.ic_media_play, 3)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(currentTitle)
            .setContentText("YT Download • " + if (isPlaying) "يعمل الآن" else if (isPreparing) "جارٍ التجهيز" else "متوقف مؤقتاً")
            .setContentIntent(contentIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying || isPreparing)
            .addAction(action("السابق", ACTION_PREVIOUS, android.R.drawable.ic_media_previous, 2))
            .addAction(playPauseAction)
            .addAction(action("التالي", ACTION_NEXT, android.R.drawable.ic_media_next, 4))
            .setStyle(
                MediaStyle()
                    .setMediaSession(session?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun broadcastState() {
        sendBroadcast(
            Intent(ACTION_STATE).setPackage(packageName).apply {
                putExtra(EXTRA_IS_PLAYING, isPlaying)
                putExtra(EXTRA_CURRENT_URI, queue.getOrNull(currentIndex)?.toString().orEmpty())
                putExtra(EXTRA_INDEX, currentIndex)
            }
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "تشغيل الموسيقى", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "التحكم في تشغيل الصوت في الخلفية" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Do not stop playback when the app is swiped away from recent apps.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releasePlayer()
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
