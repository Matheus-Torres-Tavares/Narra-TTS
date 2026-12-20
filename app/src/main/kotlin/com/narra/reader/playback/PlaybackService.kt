package com.narra.reader.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.narra.reader.MainActivity
import com.narra.reader.R
import com.narra.reader.data.Book
import com.narra.reader.data.BookContent
import com.narra.reader.data.Library
import com.narra.reader.parse.Sentences
import com.narra.reader.tts.TtsEngine
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlayerState(
    val bookId: String? = null,
    val title: String = "",
    val author: String = "",
    val lang: String = "en",
    val segment: Int = 0,
    val segmentCount: Int = 0,
    val playing: Boolean = false,
    val preparing: Boolean = false,
    val speed: Float = 1f,
    val voice: Int = 0,
    val engine: String = TtsEngine.KOKORO,
    /** 0 = off, -1 = end of chapter, otherwise minutes. */
    val sleepMode: Int = 0,
    val error: String? = null
)

/** Shared, observable playback state for the UI. */
object PlayerHub {
    val state = MutableStateFlow(PlayerState())
}

private class Chunk(val index: Int, val pcm: ShortArray)

/**
 * Reads the current book aloud in the background: synthesizes sentences a little ahead of
 * the listener and streams them to the speaker, with lock-screen and headset controls.
 */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val synthExecutor = Executors.newSingleThreadExecutor()
    private val synth = synthExecutor.asCoroutineDispatcher()
    private val paused = MutableStateFlow(true)

    private lateinit var library: Library
    private lateinit var engine: TtsEngine
    private lateinit var session: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    private var book: Book? = null
    private var content: BookContent? = null
    private var current = 0
    private var wantPlaying = false
    private var resumeOnFocusGain = false
    private var generation = 0
    private var pipeline: Job? = null
    private var loadJob: Job? = null
    private var track: AudioTrack? = null
    private var foreground = false
    private var noisyRegistered = false
    private var sleepMode = 0
    private var sleepDeadline = 0L

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val wasPlaying = wantPlaying
                pause()
                resumeOnFocusGain = wasPlaying
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    play()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        library = Library.get(this)
        engine = TtsEngine(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "narra:playback").apply { setReferenceCounted(false) }

        val channel = NotificationChannel(CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)

        session = MediaSessionCompat(this, "Narra")
        session.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = play()
            override fun onPause() = pause()
            override fun onStop() = stopEverything()
            override fun onSkipToNext() = seekTo(current + 1)
            override fun onSkipToPrevious() = seekTo(current - 1)
            override fun onFastForward() = seekTo(current + 1)
            override fun onRewind() = seekTo(current - 1)
        })
        session.isActive = true
        PlayerHub.state.update { it.copy(speed = library.speed, engine = library.engine) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        when (intent.action) {
            ACTION_OPEN -> {
                val id = intent.getStringExtra(EXTRA_BOOK)
                if (id != null) {
                    open(id, intent.getIntExtra(EXTRA_SEGMENT, -1), intent.getBooleanExtra(EXTRA_PLAY, false))
                }
            }
            ACTION_TOGGLE -> if (wantPlaying) pause() else play()
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_SEEK -> seekTo(intent.getIntExtra(EXTRA_SEGMENT, current))
            ACTION_NEXT -> seekTo(current + 1)
            ACTION_PREVIOUS -> seekTo(current - 1)
            ACTION_NEXT_CHAPTER -> jumpChapter(1)
            ACTION_PREVIOUS_CHAPTER -> jumpChapter(-1)
            ACTION_SPEED -> setSpeed(intent.getFloatExtra(EXTRA_VALUE, 1f))
            ACTION_VOICE -> setVoice(intent.getIntExtra(EXTRA_VALUE, 0))
            ACTION_LANGUAGE -> setLanguage(intent.getStringExtra(EXTRA_VALUE) ?: "en")
            ACTION_ENGINE -> setEngine(intent.getStringExtra(EXTRA_VALUE) ?: TtsEngine.KOKORO)
            ACTION_SLEEP -> setSleep(intent.getIntExtra(EXTRA_VALUE, 0))
            ACTION_CLOSE_BOOK -> {
                val id = intent.getStringExtra(EXTRA_BOOK)
                if (id != null && id == book?.id) stopEverything()
            }
            ACTION_STOP -> stopEverything()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!wantPlaying) stopEverything()
    }

    override fun onDestroy() {
        generation++
        savePosition()
        scope.cancel()
        releaseTrack()
        abandonFocus()
        unregisterNoisy()
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // Ignore.
        }
        session.isActive = false
        session.release()
        // Free the model once any in-flight synthesis has finished.
        synthExecutor.execute {
            try {
                engine.release()
            } catch (e: Throwable) {
                Log.w(TAG, "Engine release failed", e)
            }
        }
        synthExecutor.shutdown()
        PlayerHub.state.update { it.copy(playing = false, preparing = false) }
        super.onDestroy()
    }

    // ---- commands -------------------------------------------------------------------------

    private fun open(id: String, segment: Int, autoPlay: Boolean) {
        val loaded = content
        if (loaded != null && book?.id == id) {
            if (segment >= 0) seekTo(segment)
            if (autoPlay) play()
            return
        }
        if (wantPlaying) pause()
        cancelPipeline()
        savePosition()
        val target = library.book(id) ?: return
        loadJob?.cancel()
        loadJob = scope.launch {
            val data = try {
                withContext(Dispatchers.IO) { library.content(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Could not load book", e)
                PlayerHub.state.update { it.copy(error = "This book could not be loaded.") }
                return@launch
            }
            book = target
            content = data
            val saved = if (segment >= 0) segment else library.savedSegment(id)
            current = saved.coerceIn(0, maxOf(0, data.segments.size - 1))
            sleepMode = 0
            PlayerHub.state.value = PlayerState(
                bookId = id,
                title = target.title,
                author = target.author,
                lang = target.lang,
                segment = current,
                segmentCount = data.segments.size,
                playing = false,
                preparing = false,
                speed = library.speed,
                voice = library.voiceFor(target.lang),
                engine = library.engine,
                sleepMode = 0,
                error = null
            )
            updateSession()
            if (autoPlay) play()
        }
    }

    private fun play() {
        val data = content
        if (data == null) {
            // The service was restarted (for example from the notification): reopen the last book.
            val last = library.lastBookId
            if (last != null && loadJob?.isActive != true) open(last, -1, true)
            return
        }
        if (data.segments.isEmpty()) return
        if (current >= data.segments.size) current = 0
        if (!requestFocus()) return
        wantPlaying = true
        paused.value = false
        PlayerHub.state.update { it.copy(playing = true, error = null) }
        if (pipeline?.isActive == true) {
            try {
                track?.play()
            } catch (e: Exception) {
                startPipeline()
            }
        } else {
            startPipeline()
        }
        try {
            wakeLock?.acquire(12 * 60 * 60 * 1000L)
        } catch (e: Exception) {
            // Playback still works while the screen is on.
        }
        registerNoisy()
        enterForeground()
        updateSession()
    }

    private fun pause() {
        resumeOnFocusGain = false
        if (!wantPlaying && paused.value) {
            PlayerHub.state.update { it.copy(playing = false, preparing = false) }
            return
        }
        wantPlaying = false
        paused.value = true
        try {
            track?.pause()
        } catch (e: Exception) {
            // Ignore.
        }
        PlayerHub.state.update { it.copy(playing = false, preparing = false) }
        savePosition()
        unregisterNoisy()
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // Ignore.
        }
        updateSession()
        leaveForeground()
    }

    private fun seekTo(segment: Int) {
        val data = content ?: return
        if (data.segments.isEmpty()) return
        current = segment.coerceIn(0, data.segments.size - 1)
        PlayerHub.state.update { it.copy(segment = current) }
        savePosition()
        if (wantPlaying) startPipeline() else cancelPipeline()
        updateSession()
    }

    private fun jumpChapter(direction: Int) {
        val data = content ?: return
        if (data.chapterStarts.isEmpty()) return
        val chapter = data.chapterOf(current)
        val target = if (direction > 0) {
            if (chapter + 1 < data.chapterStarts.size) data.chapterStarts[chapter + 1] else return
        } else {
            // Going back first returns to the start of this chapter, then to the previous one.
            if (current > data.chapterStarts[chapter] + 1 || chapter == 0) data.chapterStarts[chapter] else data.chapterStarts[chapter - 1]
        }
        seekTo(target)
    }

    private fun setSpeed(value: Float) {
        val speed = value.coerceIn(0.7f, 2.0f)
        library.speed = speed
        PlayerHub.state.update { it.copy(speed = speed) }
        restartIfNeeded()
    }

    private fun setVoice(voice: Int) {
        val lang = book?.lang ?: PlayerHub.state.value.lang
        library.setVoiceFor(lang, voice)
        PlayerHub.state.update { it.copy(voice = voice) }
        restartIfNeeded()
    }

    private fun setLanguage(lang: String) {
        val target = book ?: return
        library.setLanguage(target.id, lang)
        book = library.book(target.id) ?: target.copy(lang = lang)
        PlayerHub.state.update { it.copy(lang = lang, voice = library.voiceFor(lang)) }
        restartIfNeeded()
    }

    private fun setEngine(name: String) {
        if (name != TtsEngine.KOKORO && name != TtsEngine.SUPERTONIC) return
        library.engine = name
        val lang = book?.lang ?: PlayerHub.state.value.lang
        PlayerHub.state.update { it.copy(engine = name, voice = library.voiceFor(lang)) }
        restartIfNeeded()
    }

    private fun setSleep(mode: Int) {
        sleepMode = mode
        sleepDeadline = if (mode > 0) SystemClock.elapsedRealtime() + mode * 60_000L else 0L
        PlayerHub.state.update { it.copy(sleepMode = mode) }
    }

    private fun restartIfNeeded() {
        if (wantPlaying) startPipeline() else cancelPipeline()
    }

    private fun stopEverything() {
        pause()
        cancelPipeline()
        abandonFocus()
        book = null
        content = null
        PlayerHub.state.value = PlayerState(speed = library.speed, engine = library.engine)
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // Ignore.
        }
        foreground = false
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
        stopSelf()
    }

    // ---- synthesis and audio ----------------------------------------------------------------

    private fun cancelPipeline() {
        generation++
        pipeline?.cancel()
        pipeline = null
        releaseTrack()
        PlayerHub.state.update { it.copy(preparing = false) }
    }

    private fun releaseTrack() {
        val old = track ?: return
        track = null
        try {
            old.pause()
            old.flush()
        } catch (e: Exception) {
            // Ignore.
        }
        try {
            old.release()
        } catch (e: Exception) {
            // Ignore.
        }
    }

    private fun startPipeline() {
        val data = content ?: return
        val target = book ?: return
        cancelPipeline()
        val gen = generation
        val from = current
        val lang = target.lang
        val voice = library.voiceFor(lang)
        val speed = library.speed
        val engineName = library.engine
        PlayerHub.state.update { it.copy(preparing = true, error = null) }
        pipeline = scope.launch {
            try {
                runPipeline(gen, from, data, engineName, lang, voice, speed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Playback failed", e)
                if (gen == generation) {
                    pause()
                    cancelPipeline()
                    PlayerHub.state.update { it.copy(error = "The voice engine could not start on this device.") }
                }
            }
        }
    }

    private suspend fun runPipeline(gen: Int, from: Int, data: BookContent, engineName: String, lang: String, voice: Int, speed: Float) = coroutineScope {
        withContext(synth) { engine.ensureLoaded(engineName, lang) }
        val sampleRate = engine.sampleRate
        // Synthesize a few sentences ahead so a slow one does not leave a hole in the audio.
        val queue = Channel<Chunk>(5)

        val producer = launch(synth) {
            try {
                var index = from
                while (isActive && index < data.segments.size) {
                    val text = data.segments[index].text
                    val pcm = if (Sentences.speakable(text)) {
                        try {
                            engine.synthesize(text, lang, voice, speed)
                        } catch (e: Throwable) {
                            Log.w(TAG, "Skipping a sentence the voice could not read", e)
                            ShortArray(0)
                        }
                    } else {
                        ShortArray(0)
                    }
                    queue.send(Chunk(index, pcm))
                    index++
                }
            } finally {
                queue.close()
            }
        }

        val out = buildTrack(sampleRate)
        if (gen != generation) {
            out.release()
            producer.cancel()
            return@coroutineScope
        }
        track = out
        if (!paused.value) out.play()

        try {
            var first = true
            for (chunk in queue) {
                if (gen != generation) break
                val segment = data.segments[chunk.index]
                if (!first) {
                    // A breath between sentences, a slightly longer one between paragraphs.
                    val gapMs = (if (segment.heading) 480 else if (segment.paraStart) 330 else 140) / speed
                    writeSamples(out, ShortArray((sampleRate * gapMs / 1000f).toInt()))
                }
                first = false
                if (gen != generation) break
                onSegmentStarted(chunk.index)
                writeSamples(out, chunk.pcm)
                if (gen != generation) break
                if (sleepDue(data, chunk.index)) {
                    // Let the last sentence finish playing before stopping.
                    delay(BUFFER_MS + 100L)
                    if (gen == generation) {
                        current = minOf(chunk.index + 1, data.segments.size - 1)
                        setSleep(0)
                        pause()
                        cancelPipeline()
                        PlayerHub.state.update { it.copy(segment = current) }
                        savePosition()
                    }
                    return@coroutineScope
                }
            }
            if (gen == generation) {
                // Reached the end of the book.
                delay(BUFFER_MS + 200L)
                if (gen == generation) {
                    pause()
                    cancelPipeline()
                }
            }
        } finally {
            producer.cancel()
            withContext(NonCancellable) {
                if (track === out) releaseTrack()
            }
        }
    }

    private fun onSegmentStarted(index: Int) {
        current = index
        PlayerHub.state.update { it.copy(segment = index, preparing = false) }
        savePosition()
        if (index % 20 == 0) updateSession()
    }

    private fun sleepDue(data: BookContent, index: Int): Boolean {
        return when {
            sleepMode > 0 -> SystemClock.elapsedRealtime() >= sleepDeadline
            sleepMode == -1 -> {
                val next = index + 1
                next < data.segments.size && data.chapterStarts.any { it == next }
            }
            else -> false
        }
    }

    private suspend fun writeSamples(out: AudioTrack, pcm: ShortArray) {
        var offset = 0
        while (offset < pcm.size) {
            coroutineContextCheck()
            if (paused.value) {
                paused.first { !it }
                continue
            }
            val written = try {
                out.write(pcm, offset, minOf(pcm.size - offset, 8192), AudioTrack.WRITE_NON_BLOCKING)
            } catch (e: IllegalStateException) {
                throw CancellationException("Audio track released")
            }
            if (written < 0) throw CancellationException("Audio track closed")
            if (written == 0) delay(12) else offset += written
        }
    }

    private suspend fun coroutineContextCheck() {
        kotlin.coroutines.coroutineContext.ensureActive()
    }

    private fun buildTrack(sampleRate: Int): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val wanted = sampleRate * 2 * BUFFER_MS / 1000
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimum, wanted))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    // ---- system integration -----------------------------------------------------------------

    private fun savePosition() {
        val target = book ?: return
        val data = content ?: return
        if (data.segments.isEmpty()) return
        val total = data.totalChars
        val fraction = if (total <= 0) 0f else data.charsBefore(current).toFloat() / total
        library.savePosition(target.id, current, fraction)
    }

    private fun requestFocus(): Boolean {
        val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
            .also { focusRequest = it }
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
    }

    private fun registerNoisy() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        noisyRegistered = true
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        try {
            unregisterReceiver(noisyReceiver)
        } catch (e: Exception) {
            // Ignore.
        }
        noisyRegistered = false
    }

    private fun enterForeground() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foreground = true
        } catch (e: Exception) {
            Log.w(TAG, "Could not enter the foreground", e)
        }
    }

    private fun leaveForeground() {
        if (!foreground) return
        try {
            stopForeground(STOP_FOREGROUND_DETACH)
        } catch (e: Exception) {
            // Ignore.
        }
        foreground = false
        postNotification()
    }

    private fun updateSession() {
        val state = PlayerHub.state.value
        val data = content
        val playbackState = when {
            state.preparing && wantPlaying -> PlaybackStateCompat.STATE_BUFFERING
            wantPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_STOP
                )
                .setState(playbackState, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, if (wantPlaying) 1f else 0f)
                .build()
        )
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, state.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, state.author.ifEmpty { "Narra" })
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, data?.chapterTitleAt(current) ?: "")
                .build()
        )
        if (foreground) postNotification()
    }

    private fun postNotification() {
        if (book == null) return
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            // Notifications may be disabled; playback is unaffected.
        }
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, PlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(): Notification {
        val state = PlayerHub.state.value
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val playPause = if (wantPlaying) {
            NotificationCompat.Action(R.drawable.ic_pause, "Pause", serviceIntent(ACTION_PAUSE, 2))
        } else {
            NotificationCompat.Action(R.drawable.ic_play, "Play", serviceIntent(ACTION_PLAY, 3))
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.title.ifEmpty { "Narra" })
            .setContentText(content?.chapterTitleAt(current) ?: state.author)
            .setContentIntent(openApp)
            .setDeleteIntent(serviceIntent(ACTION_STOP, 6))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(wantPlaying)
            .setShowWhen(false)
            .addAction(NotificationCompat.Action(R.drawable.ic_previous, "Back", serviceIntent(ACTION_PREVIOUS, 1)))
            .addAction(playPause)
            .addAction(NotificationCompat.Action(R.drawable.ic_next, "Forward", serviceIntent(ACTION_NEXT, 4)))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    companion object {
        private const val TAG = "NarraPlayback"
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 41
        private const val BUFFER_MS = 400

        const val ACTION_OPEN = "com.narra.reader.OPEN"
        const val ACTION_TOGGLE = "com.narra.reader.TOGGLE"
        const val ACTION_PLAY = "com.narra.reader.PLAY"
        const val ACTION_PAUSE = "com.narra.reader.PAUSE"
        const val ACTION_SEEK = "com.narra.reader.SEEK"
        const val ACTION_NEXT = "com.narra.reader.NEXT"
        const val ACTION_PREVIOUS = "com.narra.reader.PREVIOUS"
        const val ACTION_NEXT_CHAPTER = "com.narra.reader.NEXT_CHAPTER"
        const val ACTION_PREVIOUS_CHAPTER = "com.narra.reader.PREVIOUS_CHAPTER"
        const val ACTION_SPEED = "com.narra.reader.SPEED"
        const val ACTION_VOICE = "com.narra.reader.VOICE"
        const val ACTION_LANGUAGE = "com.narra.reader.LANGUAGE"
        const val ACTION_ENGINE = "com.narra.reader.ENGINE"
        const val ACTION_SLEEP = "com.narra.reader.SLEEP"
        const val ACTION_CLOSE_BOOK = "com.narra.reader.CLOSE_BOOK"
        const val ACTION_STOP = "com.narra.reader.STOP"

        const val EXTRA_BOOK = "book"
        const val EXTRA_SEGMENT = "segment"
        const val EXTRA_PLAY = "play"
        const val EXTRA_VALUE = "value"

        /** Sends a command from the UI. The service starts itself on demand. */
        fun send(context: Context, action: String, configure: Intent.() -> Unit = {}) {
            val intent = Intent(context, PlaybackService::class.java).setAction(action)
            intent.configure()
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not reach the playback service", e)
            }
        }
    }
}
