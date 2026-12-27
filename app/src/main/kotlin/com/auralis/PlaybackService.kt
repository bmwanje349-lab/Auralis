package com.auralis

import android.app.Notification
import android.graphics.Bitmap
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioManager
import android.media.AudioFocusRequest
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.PowerManager
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executors
import kotlin.math.max

/** Playback is split into decoder, native DSP, and output threads. */
class PlaybackService : Service() {
    inner class LocalBinder : Binder() { fun service(): PlaybackService = this@PlaybackService }

    private val binder = LocalBinder()
    // Serializes configuration producers only; the native DSP consumer never takes this lock.
    private val configLock = Any()
    private val cleanupExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Auralis-cleanup").apply { isDaemon = true }
    }
    // Cover loading can be slow; it must never delay releasing codecs and audio tracks.
    private val artExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Auralis-art").apply { isDaemon = true }
    }
    private val sessionLock = Any()
    private val queueLock = Any()
    private val queue = ArrayList<QueueEntry>()
    @Volatile private var queueIndex = -1
    @Volatile private var repeatMode = REPEAT_OFF
    @Volatile private var shuffleEnabled = false
    private var mediaSession: MediaSession? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var pausedForFocus = false
    @Volatile private var session: PlaybackSession? = null
    internal val soundStore by lazy { SoundStore(this) }
    internal var sound = SoundState()
        private set
    private val soundApplier = SoundApplier()
    private val playlistStore by lazy { PlaylistStore(this) }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    private var orderSeed = 0.0
    @Volatile private var speed = 1.0f
    // Which output frame holds which part of the song, for the output that is playing.
    @Volatile private var speedClock: Pair<AudioTrack, SpeedClock>? = null
    // Added to the output buffer when the phone has run dry; kept for as long as the app lives.
    @Volatile private var extraBufferFrames = 0
    private val budgetPhone by lazy {
        val manager = getSystemService(android.app.ActivityManager::class.java)
        val memory = android.app.ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        OutputRules.isBudgetPhone(manager.isLowRamDevice, memory.totalMem)
    }
    @Volatile private var stopAtTrackEnd = false
    @Volatile private var failuresInRow = 0
    @Volatile private var inForeground = false
    @Volatile private var pausedByUnplugAt = 0L
    internal val spectrum = SpectrumTap()
    @Volatile private var transitionSettings = MBSTransitionSettings()
    @Volatile private var preloadedSession: PlaybackSession? = null
    @Volatile private var preloadedQueueIndex = -1
    @Volatile private var transitionIncoming: PlaybackSession? = null
    @Volatile private var transitionDurationMs = 0
    @Volatile private var pendingManualTarget = -1
    /** The song a skip was last asked to blend into; it only counts while it is still the one preloaded. */
    @Volatile private var manualIncoming: PlaybackSession? = null
    @Volatile private var pendingManualDurationMs = 0
    @Volatile private var outputTrack: AudioTrack? = null
    @Volatile private var outputPumpThread: Thread? = null
    @Volatile private var outputGeneration = 0L
    @Volatile private var transitionMixer: NativeTransitionMixer? = null
    @Volatile private var outputFadeMixer: NativeTransitionMixer? = null
    @Volatile private var pauseAfterFade = false
    @Volatile private var stopAfterFade = false
    @Volatile private var pendingSeekAfterFade: Pair<Long, Boolean>? = null
    @Volatile private var endSilenceRemainingFrames = 0L
    @Volatile private var endSilenceAppliedForSession = false
    @Volatile private var preloadBlockedUntil = 0L
    @Volatile private var fadeInOnStartMs = 0

    // The Volume boost is the part of the volume from 100 to 200 percent (see VolumeScale), so it only exists while the
    // phone is at full volume. Whenever the phone volume is lowered from anywhere (its buttons, its volume panel, another
    // app) the boost goes with it, so lowering the volume never leaves a boost behind that jumps back later.
    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return
            dropBoostBelowFullVolume()
            publishVolume()
        }
    }
    private var volumeReceiverRegistered = false

    internal fun dropBoostBelowFullVolume() {
        val manager = audioManager ?: return
        if (sound.boostDb <= 0f) return
        if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) >= manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) return
        sound.boostDb = 0f
        soundChanged(SoundPart.OUTPUT)
    }

    // With the app off the screen the phone's volume buttons stop at its full volume. While the music plays, the media
    // session takes the buttons (and the slider of the phone's volume panel) over instead, so the volume can go on into
    // the boost (see VolumeScale) with the app closed, on the lock screen or with the screen off. With the app open the
    // buttons are handled by the app itself (see volumeKey).
    //
    // The panel works on a scale with one unit for every press of a button (see VolumeScale.unitsOf). The phone guesses
    // that a press moves the scale by one unit and shows that guess for a second before it shows the real volume, so
    // the scale must be that one: with a 0 to 200 scale the panel crept by 1 per press while the sound moved a whole
    // step, then jumped to the real value.
    private var volumeProvider: VolumeProvider? = null
    private var volumeProviderSteps = 0

    private fun newVolumeProvider(steps: Int, current: Int): VolumeProvider =
        object : VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, steps, current) {
            override fun onAdjustVolume(direction: Int) {
                when (direction) {
                    AudioManager.ADJUST_RAISE -> main.post { stepVolume(true) }
                    AudioManager.ADJUST_LOWER -> main.post { stepVolume(false) }
                    else -> main.post { publishVolume() }
                }
            }

            override fun onSetVolumeTo(volume: Int) {
                main.post { applyVolumeUnits(volume) }
            }
        }

    /** Tells the phone where the volume stands now on the panel's scale: the phone volume and the boost together. */
    @Synchronized
    internal fun publishVolume() {
        val manager = audioManager ?: return
        val attached = mediaSession ?: return
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val units = VolumeScale.unitsOf(manager.getStreamVolume(AudioManager.STREAM_MUSIC), max, sound.boostDb)
        var provider = volumeProvider
        // The phone can have a different number of volume steps on another output, which needs a scale of its own.
        if (provider == null || volumeProviderSteps != 2 * max) {
            provider = newVolumeProvider(2 * max, units)
            volumeProvider = provider
            volumeProviderSteps = 2 * max
            attached.setPlaybackToRemote(provider)
        }
        if (provider.currentVolume != units) provider.currentVolume = units
    }

    // Pause when headphones are unplugged or the Bluetooth route drops, instead of
    // blasting the track out of the phone speaker.
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            // Nothing may start later on the speaker: not after a call ends, not when a song finishes opening.
            pausedForFocus = false
            synchronized(sessionLock) { session?.takeIf { !it.running.get() }?.autoPlay = false }
            if (isPlaying()) {
                pausedByUnplugAt = SystemClock.elapsedRealtime()
                cancelFades()
                // At once, without the soft fade: the sound must not carry on through the phone speaker.
                outputTrack?.let { if (it.playState == AudioTrack.PLAYSTATE_PLAYING) finishPause(it) }
            }
        }
    }
    private var noisyReceiverRegistered = false

    // Optional: carry on when headphones come back within a few minutes.
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            val headset = added.any {
                it.isSink && (it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_USB_HEADSET)
            }
            val recently = pausedByUnplugAt > 0L && SystemClock.elapsedRealtime() - pausedByUnplugAt < 10 * 60_000L
            if (headset && recently && Prefs(this@PlaybackService).resumeOnHeadset) {
                pausedByUnplugAt = 0L
                main.postDelayed({ resumePlayback() }, 900L)
            }
        }
    }

    @Volatile private var sleepDeadlineMs = 0L
    private val sleepRunnable = Runnable {
        sleepDeadlineMs = 0L
        pausePlayback()
        changed()
    }

    /** Pauses playback after [minutes]; 0 cancels the timer. */
    fun setSleepTimer(minutes: Int) {
        main.removeCallbacks(sleepRunnable)
        stopAtTrackEnd = false
        if (minutes <= 0) {
            sleepDeadlineMs = 0L
        } else {
            val delayMs = minutes * 60_000L
            sleepDeadlineMs = SystemClock.elapsedRealtime() + delayMs
            main.postDelayed(sleepRunnable, delayMs)
        }
        changed()
    }

    /** Stops when the current song finishes. */
    fun sleepAtEndOfTrack() {
        main.removeCallbacks(sleepRunnable)
        sleepDeadlineMs = 0L
        stopAtTrackEnd = true
        invalidatePreload()
        changed()
    }

    fun sleepsAtEndOfTrack(): Boolean = stopAtTrackEnd

    fun sleepTimerRemainingMs(): Long =
        if (sleepDeadlineMs == 0L) 0L else (sleepDeadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    fun addListener(listener: () -> Unit) { if (listener !in listeners) listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
    private val notifyListeners = Runnable { listeners.toList().forEach { it() } }
    private fun changed() { main.removeCallbacks(notifyListeners); main.post(notifyListeners) }

    // Saves the position regularly, so closing the app abruptly loses at most a few seconds.
    private val autosave = object : Runnable {
        override fun run() {
            if (isPlaying()) persistSession()
            main.postDelayed(this, 10_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        transitionSettings = MBSTransitionSettings.read(this)
        sound = soundStore.load()
        speed = Prefs(this).speed
        val powerManager = getSystemService(PowerManager::class.java)
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Auralis:Playback").apply { setReferenceCounted(false) }
        createNotificationChannel()
        createMediaSession()
        MetaEngine.addListener(coverFound)
        val noisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisyReceiver, noisyFilter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(noisyReceiver, noisyFilter)
        noisyReceiverRegistered = true
        val volumeFilter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(volumeReceiver, volumeFilter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(volumeReceiver, volumeFilter)
        volumeReceiverRegistered = true
        dropBoostBelowFullVolume()
        audioManager?.registerAudioDeviceCallback(deviceCallback, main)
        main.postDelayed(autosave, 10_000L)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        // A play request from the notification or widget may arrive after the process was recreated.
        if (action == ACTION_PLAY || action == ACTION_TOGGLE || action == ACTION_NEXT || action == ACTION_PREVIOUS) {
            enterForeground()
            if (queueSize() == 0) {
                val startNow = action == ACTION_PLAY || action == ACTION_TOGGLE
                if (!restoreSession(autoPlay = startNow)) closePlayer()
                if (startNow) return START_NOT_STICKY
            }
        }
        when (action) {
            ACTION_PLAY -> resumePlayback()
            ACTION_PAUSE -> pausePlayback()
            ACTION_TOGGLE -> if (isPlaying()) pausePlayback() else resumePlayback()
            ACTION_NEXT -> skipToNext()
            ACTION_PREVIOUS -> skipToPrevious()
            ACTION_FAVOURITE -> toggleCurrentFavourite()
            ACTION_CLOSE -> closePlayer()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        EffectsPass.swipedAway = true
        if (!isPlaying()) closePlayer()
        super.onTaskRemoved(rootIntent)
    }

    /** Where the song was when the player was closed, so that playing again carries on from there. */
    @Volatile private var heldPositionMs = 0L

    private fun closePlayer() {
        // Swiped away and now silent: the app is closed, though Android may keep its process for a while.
        if (EffectsPass.swipedAway) EffectsPass.end()
        val at = playbackPositionMs()
        persistSession(at)
        stopCurrent()
        heldPositionMs = at
        inForeground = false
        updatePlaybackState(PlaybackState.STATE_STOPPED)
        // Not updateNotification(): that could put back the notification being removed here.
        PlayerWidget.update(this, currentEntry()?.title, currentEntry()?.artist,
            currentEntry()?.let { if (it.uri == notificationArtUri) notificationArt else null }, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        stopSelf()
        changed()
    }

    /**
     * The small x on the mini player: the music stops, the notification goes and the mini player disappears.
     * The queue is dropped the same way as when its last song is removed.
     */
    fun dismissPlayer() {
        synchronized(queueLock) {
            queue.clear()
            queueIndex = -1
        }
        closePlayer()
    }

    private fun enterForeground() {
        runCatching { startService(Intent(this, PlaybackService::class.java)) }
        runCatching {
            startForeground(NOTIFICATION_ID, buildNotification())
            inForeground = true
        }
    }

    fun currentMediaId(): Long {
        val uri = currentEntry()?.uri ?: return -1L
        return if (uri.authority == "media") uri.lastPathSegment?.toLongOrNull() ?: -1L else -1L
    }

    fun toggleCurrentFavourite() {
        val id = currentMediaId()
        if (id < 0L) return
        playlistStore.toggleFavourite(id)
        refreshControls()
    }

    /** Redraws the notification and lock screen after something about the current song changed. */
    fun refreshControls() {
        updatePlaybackState(if (isPlaying()) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED)
        updateNotification()
    }

    /** Applies and remembers the sound settings after the caller changed [sound]. */
    internal fun soundChanged(part: SoundPart) {
        synchronized(configLock) {
            listOfNotNull(session?.engine, preloadedSession?.engine).forEach { soundApplier.apply(it, sound, part, EffectsPass.open(this@PlaybackService, PaidEffect.BASS), EffectsPass.open(this@PlaybackService, PaidEffect.WIDE)) }
        }
        soundStore.save(sound)
        publishVolume()
    }

    /** Switches bass boost and the widener on or off again after the pass for them changed. */
    internal fun refreshEffects() {
        val bass = EffectsPass.open(this, PaidEffect.BASS)
        val wide = EffectsPass.open(this, PaidEffect.WIDE)
        synchronized(configLock) {
            listOfNotNull(session?.engine, preloadedSession?.engine).forEach {
                soundApplier.apply(it, sound, SoundPart.BASS, bass, wide)
                soundApplier.apply(it, sound, SoundPart.WIDE, bass, wide)
            }
        }
    }

    internal fun replaceSound(state: SoundState) {
        sound = state
        soundChanged(SoundPart.ALL)
    }

    fun playbackSpeed(): Float = speed

    fun setPlaybackSpeed(value: Float) {
        speed = value.coerceIn(0.5f, 2.0f)
        Prefs(this).speed = speed
        refreshControls()
    }

    /** The audio frame now being heard on the current output, for the visualizer. */
    fun audibleFrame(): Long = runCatching { outputTrack?.playbackHeadPosition?.toLong()?.and(0xffffffffL) }.getOrNull() ?: 0L

    fun load(uri: Uri) {
        var name = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: (uri.lastPathSegment ?: "Selected audio")
        var artist = "Unknown artist"
        var album = "Unknown album"
        var duration = 0L
        runCatching {
            val reader = android.media.MediaMetadataRetriever()
            try {
                reader.setDataSource(this, uri)
                name = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE) ?: name
                artist = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: artist
                album = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: album
                duration = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                reader.release()
            }
        }
        synchronized(queueLock) {
            queue.clear()
            queue.add(QueueEntry(uri, name, artist, album, duration, nextOrder()))
            queueIndex = 0
        }
        startQueueEntry(0, 0L)
    }

    private fun nextOrder(): Double { orderSeed += 1.0; return orderSeed }

    private fun entryOf(t: MusicTrack) = QueueEntry(t.uri, t.title, t.artist, t.album, t.durationMs, nextOrder())

    /** Replaces the queue. With [shuffle], the chosen song plays first and the rest follow in random order. */
    internal fun playQueue(tracks: List<MusicTrack>, startIndex: Int = 0, shuffle: Boolean = shuffleEnabled) {
        if (tracks.isEmpty()) return
        synchronized(queueLock) {
            queue.clear()
            queue.addAll(tracks.map { entryOf(it) })
            queueIndex = startIndex.coerceIn(0, queue.lastIndex)
            shuffleEnabled = shuffle
            if (shuffle) shuffleLocked()
        }
        startQueueEntry(queueIndex, 0L)
    }

    /** Shuffles everything and starts at a random song. */
    internal fun shuffleAll(tracks: List<MusicTrack>) {
        if (tracks.isNotEmpty()) playQueue(tracks, tracks.indices.random(), true)
    }

    private fun shuffleLocked() {
        val current = queue.getOrNull(queueIndex) ?: return
        val rest = queue.filterIndexed { i, _ -> i != queueIndex }.shuffled()
        queue.clear()
        queue.add(current)
        queue.addAll(rest)
        queueIndex = 0
    }

    internal fun addToQueue(tracks: List<MusicTrack>, playNext: Boolean) {
        if (tracks.isEmpty()) return
        val shouldStart = synchronized(queueLock) {
            val wasEmpty = queue.isEmpty()
            if (playNext && queueIndex in queue.indices) {
                val here = queue[queueIndex].order
                val items = tracks.mapIndexed { i, t -> entryOf(t).copy(order = here + (i + 1.0) / (tracks.size + 1.0) * 0.001) }
                queue.addAll(queueIndex + 1, items)
            } else {
                queue.addAll(tracks.map { entryOf(it) })
            }
            if (queueIndex < 0) queueIndex = 0
            wasEmpty
        }
        if (shouldStart) startQueueEntry(0, 0L)
        else { invalidatePreload(); persistSession(); changed() }
    }

    /** Drops songs that were deleted from the device. */
    fun forget(uris: Set<Uri>) {
        val indices = synchronized(queueLock) { queue.indices.filter { queue[it].uri in uris }.reversed() }
        indices.forEach { removeFromQueue(it) }
    }

    private val persistExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Auralis-persist").apply { isDaemon = true }
    }

    /** Saves the queue and position so the app can resume where the listener left off. */
    private fun persistSession(positionMs: Long = playbackPositionMs()) {
        val (items, index) = synchronized(queueLock) { queue.toList() to queueIndex }
        val shuffle = shuffleEnabled
        val repeat = repeatMode
        runCatching {
            persistExecutor.execute {
                runCatching {
                    val prefs = getSharedPreferences("auralis.session", Context.MODE_PRIVATE)
                    val current = items.getOrNull(index)
                    if (current == null || current.uri.authority != "media") {
                        prefs.edit().clear().apply()
                        return@runCatching
                    }
                    val media = items.filter { it.uri.authority == "media" }
                    val mediaIndex = items.subList(0, index).count { it.uri.authority == "media" }
                    // Keep the whole list the song was tapped in; only a very long one is trimmed.
                    val from = if (media.size <= 1500) 0 else (mediaIndex - 300).coerceAtLeast(0)
                    val window = media.drop(from).take(1500)
                    val array = org.json.JSONArray()
                    window.forEach { e ->
                        array.put(org.json.JSONObject().put("uri", e.uri.toString()).put("title", e.title)
                            .put("artist", e.artist).put("album", e.album).put("duration", e.durationMs).put("order", e.order))
                    }
                    prefs.edit().putString("queue", array.toString()).putInt("index", mediaIndex - from)
                        .putLong("position", positionMs).putBoolean("shuffle", shuffle).putInt("repeat", repeat).apply()
                }
            }
        }
    }

    /** Restores the saved queue paused at the saved position; returns false if there is nothing to restore. */
    fun restoreSession(autoPlay: Boolean = false): Boolean {
        if (synchronized(queueLock) { queue.isNotEmpty() }) return false
        val prefs = getSharedPreferences("auralis.session", Context.MODE_PRIVATE)
        val raw = prefs.getString("queue", null) ?: return false
        val entries = runCatching {
            val array = org.json.JSONArray(raw)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                QueueEntry(Uri.parse(o.getString("uri")), o.getString("title"), o.getString("artist"),
                    o.getString("album"), o.optLong("duration", 0L), o.optDouble("order", i.toDouble()))
            }
        }.getOrNull()
        if (entries.isNullOrEmpty()) return false
        val index = prefs.getInt("index", 0).coerceIn(0, entries.lastIndex)
        synchronized(queueLock) {
            queue.clear()
            queue.addAll(entries)
            queueIndex = index
            orderSeed = maxOf(orderSeed, entries.maxOf { it.order })
        }
        shuffleEnabled = prefs.getBoolean("shuffle", false)
        repeatMode = prefs.getInt("repeat", REPEAT_OFF).coerceIn(REPEAT_OFF, REPEAT_ONE)
        startQueueEntry(index, prefs.getLong("position", 0L), autoPlay)
        return true
    }

    fun removeFromQueue(index: Int) {
        var restartAt = -1
        var emptied = false
        synchronized(queueLock) {
            if (index !in queue.indices) return
            queue.removeAt(index)
            when {
                queue.isEmpty() -> { queueIndex = -1; emptied = true }
                index < queueIndex -> queueIndex--
                index == queueIndex -> { queueIndex = index.coerceAtMost(queue.lastIndex); restartAt = queueIndex }
                else -> Unit
            }
        }
        if (emptied) {
            closePlayer()
        } else if (restartAt >= 0) {
            startQueueEntry(restartAt, 0L, isPlaying())
        } else {
            invalidatePreload()
        }
        persistSession()
        changed()
    }

    fun moveQueueItem(from: Int, to: Int) {
        synchronized(queueLock) {
            if (from !in queue.indices || to !in queue.indices || from == to) return
            val item = queue.removeAt(from)
            queue.add(to, item)
            // With shuffle off, the dragged arrangement is now the queue's own order, so it survives shuffle on and off.
            if (!shuffleEnabled) {
                val orders = queue.map { it.order }.sorted()
                for (i in queue.indices) queue[i] = queue[i].copy(order = orders[i])
            }
            queueIndex = when {
                queueIndex == from -> to
                from < queueIndex && to >= queueIndex -> queueIndex - 1
                from > queueIndex && to <= queueIndex -> queueIndex + 1
                else -> queueIndex
            }
        }
        invalidatePreload()
        persistSession()
        changed()
    }

    fun pausePlayback() {
        // A pause asked for while a call has the sound must stop it coming back by itself.
        pausedForFocus = false
        // The song may still be opening: it must then open paused.
        val opening = synchronized(sessionLock) { session?.takeIf { !it.running.get() }?.also { it.autoPlay = false } }
        if (opening != null) {
            releaseWakeLock()
            updatePlaybackState(PlaybackState.STATE_PAUSED)
            updateNotification()
            return
        }
        val track = outputTrack ?: return
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
            session?.autoPlay = false
            return
        }
        if (transitionSettings.fadePlayPause && transitionSettings.shortFadeMs > 0) {
            requestOutputFade(1.0f, 0.0f, transitionSettings.shortFadeMs, pauseAfter = true)
        } else {
            finishPause(track)
        }
    }

    fun resumePlayback() {
        val active = session
        if (active == null) {
            val index = synchronized(queueLock) { queueIndex }
            if (index >= 0) startQueueEntry(index, heldPositionMs)
            return
        }
        active.autoPlay = true
        // Still opening the file: start as soon as it is ready.
        synchronized(sessionLock) {
            if (!active.running.get()) {
                return
            }
        }
        val track = outputTrack ?: active.audioTrack ?: return
        if (!requestAudioFocus()) {
            pausedForFocus = true
            main.post { toast("Another app or a call is using the sound. Press play again.") }
            return
        }
        acquireWakeLock()
        pausedForFocus = false
        pauseAfterFade = false
        stopAfterFade = false
        enterForeground()
        track.play()
        if (transitionSettings.fadePlayPause && transitionSettings.shortFadeMs > 0) {
            requestOutputFade(0.0f, 1.0f, transitionSettings.shortFadeMs)
        } else {
            track.setVolume(1.0f)
        }
        updatePlaybackState(PlaybackState.STATE_PLAYING)
        updateNotification()
    }

    fun stopPlayback() {
        val track = outputTrack
        if (track != null && track.playState == AudioTrack.PLAYSTATE_PLAYING &&
            transitionSettings.fadePlayPause && transitionSettings.shortFadeMs > 0) {
            requestOutputFade(1.0f, 0.0f, transitionSettings.shortFadeMs, stopAfter = true)
        } else {
            stopCurrent()
            updatePlaybackState(PlaybackState.STATE_STOPPED)
            updateNotification()
        }
    }

    fun skipToNext() = advanceQueue(userInitiated = true)

    /**
     * A swipe on the mini player: the neighbouring song of the queue, with the same blend as the skip buttons
     * (the "When you skip" setting). Going back always means the song before, however long this one has played.
     */
    fun swipeToSong(forward: Boolean) {
        retriedUri = null
        failuresInRow = 0
        val target = if (forward) nextQueueIndex(userInitiated = true) else {
            val from = headingIndex()
            synchronized(queueLock) {
                when {
                    queue.isEmpty() -> -1
                    from > 0 -> from - 1
                    else -> queue.lastIndex
                }
            }
        }
        if (target < 0) return
        // Swiped back before the blend was over: stay with the song that is playing.
        if (target == currentQueueIndex() && isPlaying() && headingElsewhere()) {
            stayOnCurrent()
            return
        }
        requestManualQueueChange(target, transitionSettings.manualCrossfadeMs(), true)
    }

    private fun headingElsewhere(): Boolean = manualIncoming.let { it != null && it === preloadedSession }

    /** The song a skip is still blending into, or else the playing one. */
    private fun headingIndex(): Int = synchronized(queueLock) {
        val incoming = manualIncoming
        if (incoming == null || incoming !== preloadedSession) return@synchronized queueIndex
        if (queue.getOrNull(preloadedQueueIndex)?.uri == incoming.entry.uri) return@synchronized preloadedQueueIndex
        val found = queue.indexOfFirst { it.uri == incoming.entry.uri }
        if (found >= 0) found else queueIndex
    }

    internal fun headingEntry(): QueueEntry? = synchronized(queueLock) { queue.getOrNull(headingIndex()) }

    fun skipToPrevious() {
        retriedUri = null
        failuresInRow = 0
        val position = playbackPositionMs()
        val target = synchronized(queueLock) {
            // Counted from the song on show, so two quick presses go back two songs.
            val from = headingIndex()
            when {
                queue.isEmpty() -> -1
                position > 3000L -> from
                from > 0 -> from - 1
                repeatMode == REPEAT_ALL -> queue.lastIndex
                else -> from
            }
        }
        if (target < 0) return
        if (target == currentQueueIndex() && isPlaying() && headingElsewhere()) {
            stayOnCurrent()
            return
        }
        // Back to the start of the same song: its file is already open, so a long mix is not read all over again.
        if (target == currentQueueIndex() && !headingElsewhere()) {
            startQueueEntry(target, 0L, true, keepReader = true)
            return
        }
        val fade = if (target == currentQueueIndex()) 0 else transitionSettings.manualCrossfadeMs()
        requestManualQueueChange(target, fade, true)
    }

    @Volatile private var seekTargetMs = -1L
    @Volatile private var seekAskedAt = 0L
    private var retriedUri: Uri? = null

    /** Playing, or still opening a song that is meant to play. */
    private fun wantsToPlay(): Boolean = isPlaying() || session?.let { !it.running.get() && it.autoPlay } == true

    fun seekTo(positionMs: Long) {
        // A seek while a skip is still opening belongs to the song on show.
        if (headingElsewhere()) {
            startQueueEntry(headingIndex(), positionMs.coerceAtLeast(0L), wantsToPlay())
            return
        }
        val index = synchronized(queueLock) { queueIndex }
        if (index < 0) return
        val duration = session?.durationMs ?: 0L
        val target = positionMs.coerceIn(0L, if (duration > 0L) duration else Long.MAX_VALUE)
        val wasPlaying = wantsToPlay()
        if (seekRamp != null) {
            // The sound is already going quiet for an earlier seek, so only where it lands changes.
            seekTargetMs = target
            seekAskedAt = SystemClock.elapsedRealtime()
            seekRampTo = target
        } else if (isPlaying() && transitionSettings.fadeSeek && transitionSettings.seekFadeMs > 0) {
            rampDownThenSeek(index, target, wasPlaying, transitionSettings.seekFadeMs.coerceAtLeast(30))
        } else {
            // A song that was still opening from an earlier seek is replaced; the new one fades in as usual.
            if (wasPlaying && transitionSettings.fadeSeek && transitionSettings.seekFadeMs > 0) {
                fadeInOnStartMs = transitionSettings.seekFadeMs
            }
            startQueueEntry(index, target, wasPlaying, keepReader = true)
        }
    }

    /** The seek that is waiting for the sound to go quiet, and where it will land. Only touched on the main thread. */
    private var seekRamp: Runnable? = null
    @Volatile private var seekRampTo = -1L

    /**
     * Quietens the output at once, then plays from [target]. The track's own volume acts on the sound already queued
     * in the output (a quarter of a second of it), so the old spot is gone in a moment. A fade written into the sound
     * would only be heard after everything queued before it had played, and then had to be waited for.
     */
    private fun rampDownThenSeek(index: Int, target: Long, wasPlaying: Boolean, rampMs: Int) {
        val track = outputTrack
        val seeking = session
        seekTargetMs = target
        seekAskedAt = SystemClock.elapsedRealtime()
        seekRampTo = target
        fadeInOnStartMs = rampMs
        val begun = SystemClock.elapsedRealtime()
        val step = object : Runnable {
            override fun run() {
                // A pause, a stop or another song clears the seek: then there is nothing left to finish.
                if (seekTargetMs < 0L || session !== seeking || pauseAfterFade || stopAfterFade) {
                    seekRamp = null
                    seekRampTo = -1L
                    fadeInOnStartMs = 0
                    try { track?.setVolume(1.0f) } catch (_: Throwable) { }
                    return
                }
                val done = ((SystemClock.elapsedRealtime() - begun).toFloat() / rampMs).coerceIn(0f, 1f)
                try { track?.setVolume(1.0f - done) } catch (_: Throwable) { }
                if (done < 1f) {
                    main.postDelayed(this, 8L)
                    return
                }
                seekRamp = null
                val where = seekRampTo
                seekRampTo = -1L
                startQueueEntry(index, where, wasPlaying, keepReader = true)
            }
        }
        seekRamp = step
        main.post(step)
    }

    fun setShuffle(enabled: Boolean) {
        if (enabled == shuffleEnabled) return
        invalidatePreload()
        synchronized(queueLock) {
            shuffleEnabled = enabled
            if (enabled) shuffleLocked() else {
                val current = queue.getOrNull(queueIndex)
                queue.sortBy { it.order }
                if (current != null) queueIndex = queue.indexOf(current)
            }
        }
        persistSession()
        refreshControls()
    }
    fun isShuffleEnabled(): Boolean = shuffleEnabled
    fun setRepeatMode(mode: Int) {
        repeatMode = mode.coerceIn(REPEAT_OFF, REPEAT_ONE)
        invalidatePreload()
        persistSession()
        changed()
    }
    fun getRepeatMode(): Int = repeatMode
    fun queueSize(): Int = synchronized(queueLock) { queue.size }
    fun currentQueueIndex(): Int = queueIndex
    /** The song to show: the one a skip is heading to, from the moment of the press, not only once it is heard. */
    internal fun currentEntry(): QueueEntry? = headingEntry()
    internal fun queueSnapshot(): List<QueueEntry> = synchronized(queueLock) { queue.toList() }
    fun skipToQueueIndex(index: Int) {
        val valid = synchronized(queueLock) { index in queue.indices }
        if (!valid) return
        if (isPlaying()) requestManualQueueChange(index, transitionSettings.manualCrossfadeMs(), true)
        else startQueueEntry(index, 0L, true)
    }

    /** Keeps only the song that is playing. */
    fun clearUpcoming() {
        invalidatePreload()
        synchronized(queueLock) {
            val current = queue.getOrNull(queueIndex) ?: return
            queue.clear()
            queue.add(current)
            queueIndex = 0
        }
        persistSession()
        changed()
    }
    fun isPlaying(): Boolean = outputTrack?.playState == AudioTrack.PLAYSTATE_PLAYING
    fun playbackPositionMs(): Long {
        if (headingElsewhere()) return 0L
        val seeking = seekTargetMs
        // Held only while the fade before the seek runs; if the seek never happens the real position shows again.
        if (seeking >= 0L && SystemClock.elapsedRealtime() - seekAskedAt < SEEK_HOLD_MAX_MS) return seeking
        val s = session ?: return heldPositionMs
        val track = outputTrack ?: return s.startPositionMs
        val frames = (track.playbackHeadPosition.toLong() and 0xffffffffL)
        val heard = speedClock?.takeIf { it.first === track }?.second?.sourceAt(frames) ?: frames
        val relative = (heard - s.outputHeadStartFrames).coerceAtLeast(0L)
        return s.startPositionMs + relative * 1000L / s.sampleRate.coerceAtLeast(1)
    }
    // While a seek reopens the song its length is not read yet; the library's figure keeps the seek bar in place.
    fun playbackDurationMs(): Long = if (headingElsewhere()) currentEntry()?.durationMs ?: 0L else session?.let { if (it.durationMs > 0L) it.durationMs else it.entry.durationMs } ?: 0L

    fun getTransitionSettings(): MBSTransitionSettings = transitionSettings

    fun setTransitionSettings(settings: MBSTransitionSettings) {
        val normalized = settings.normalized()
        transitionSettings = normalized
        normalized.write(this)
    }

    /** False once a newer request has replaced this session, so a song being opened for nothing stops at once. */
    private fun stillWanted(s: PlaybackSession, forPreload: Boolean): Boolean =
        if (forPreload) preloadedSession === s else session === s

    /** Opens the file and picks its sound track. On a long mix this reads a big index, so it takes a while. */
    private fun openFile(reader: SongReader) {
        reader.opening = true
        try { readFile(reader) } finally { reader.opening = false }
    }

    private fun readFile(reader: SongReader) {
        val opened = MediaExtractor()
        reader.extractor = opened
        opened.setDataSource(this, reader.uri, null)
        for (i in 0 until opened.trackCount) {
            val candidate = opened.getTrackFormat(i)
            val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                opened.selectTrack(i)
                reader.format = candidate
                break
            }
        }
    }

    // Songs opened ahead of time, so a long file is not read while the listener waits: the one before the current
    // one for Previous, and with Repeat One the one after it too (the next-song preload then holds the same song).
    private val spareLock = Any()
    private val spares = HashMap<Uri, SongReader>()

    private fun warmPrevious(active: PlaybackSession) {
        if (active.framesConsumed < active.sampleRate.toLong() * EARLY_PRELOAD_AFTER_MS / 1000L) return
        var previous: Uri? = null
        var next: Uri? = null
        synchronized(queueLock) {
            previous = queue.getOrNull(if (queueIndex > 0) queueIndex - 1 else queue.lastIndex)?.uri
            if (repeatMode == REPEAT_ONE) next = queue.getOrNull(if (queueIndex + 1 < queue.size) queueIndex + 1 else 0)?.uri
        }
        if (previous == active.entry.uri) previous = null
        if (next == active.entry.uri) next = null
        synchronized(spareLock) {
            val stale = spares.keys.filter { it != previous && it != next }
            stale.forEach { spares.remove(it)?.drop() }
            previous?.let { warm(it) }
            next?.let { warm(it) }
        }
    }

    /** Called with [spareLock] held. The reader can be taken while it is still opening. */
    private fun warm(uri: Uri) {
        if (uri in spares) return
        val reader = SongReader(uri)
        reader.inUse.tryAcquire()
        reader.opening = true
        spares[uri] = reader
        // The thread's own hold, so the file is never closed while it is still being read.
        reader.share()
        Thread({
            try {
                // A file that fails here is opened afresh, and reported, by whoever takes it.
                runCatching {
                    openFile(reader)
                    reader.replayGain = ReplayGainReader.read(this, uri) ?: ReplayGainTags()
                }
            } finally {
                reader.opening = false
                reader.inUse.release()
                reader.drop()
            }
        }, "Auralis-warm").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun takeSpare(uri: Uri): SongReader? = synchronized(spareLock) { spares.remove(uri) }

    private fun dropSpares() = synchronized(spareLock) {
        spares.values.forEach { it.drop() }
        spares.clear()
    }

    private fun prepareAndStart(s: PlaybackSession, forPreload: Boolean = false) {
        var holding = false
        val begun = SystemClock.elapsedRealtime()
        var last = begun
        val steps = StringBuilder()
        fun timed(step: String) {
            val now = SystemClock.elapsedRealtime()
            steps.append(' ').append(step).append('=').append(now - last).append("ms")
            last = now
        }
        try {
            var reader = s.reader
            if (reader != null) {
                // Handed over by a seek: the session before lets go of it within a few milliseconds.
                // While the file is still being opened the wait is as long as that takes: opening it a second
                // time would be slower. Once it is open, whoever holds it lets go quickly.
                var waited = 0L
                while (!holding && stillWanted(s, forPreload) && waited < READER_WAIT_MS) {
                    val opening = reader.opening
                    holding = reader.inUse.tryAcquire(READER_STEP_MS, TimeUnit.MILLISECONDS)
                    if (!opening) waited += READER_STEP_MS
                }
                if (!stillWanted(s, forPreload)) throw IOException("Playback request was superseded")
                if (!holding || reader.broken || reader.extractor == null || reader.format == null) {
                    if (holding) reader.inUse.release()
                    holding = false
                    s.reader = null
                    reader.drop()
                    reader = null
                }
            }
            val reused = reader != null
            if (reused) timed("wait")
            if (reader == null) {
                if (!stillWanted(s, forPreload)) throw IOException("Playback request was superseded")
                reader = SongReader(s.uri)
                reader.inUse.acquire()
                holding = true
                s.reader = reader
                openFile(reader)
                timed("open")
            }
            val song = checkNotNull(reader)
            val extractor = song.extractor ?: throw IOException("The selected file could not be opened")
            val format = song.format ?: throw IOException("The selected file has no supported audio track")
            if (reused || s.requestedStartMs > 0L) {
                // Start a little before the wanted spot: decoders need the frames before it to sound right (MP3 and
                // AAC both build each frame on the one before), and the decoder trims to the exact spot afterwards.
                val from = (s.requestedStartMs - SeekTrim.PREROLL_MS).coerceAtLeast(0L)
                extractor.seekTo(from * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("Missing audio MIME type")
            s.durationMs = (if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000L else s.entry.durationMs).coerceAtLeast(0L)

            // A decoder that has already played is emptied and used again; making a new one takes far longer.
            val kept = song.codec
            if (kept != null && !(song.warm && runCatching { kept.flush() }.isSuccess)) song.closeDecoder()
            val codec = song.codec ?: openDecoder(mime, format).also { song.codec = it }
            // What the decoder really puts out is not always what the file declares (HE-AAC files say half
            // their rate, some leave it out), so the output is set up from the first decoded sound.
            val start = probeDecoder(s, codec, extractor, format)
            song.warm = true
            timed("decoder")
            // Seeks that follow each other quickly replace the song before it has opened; the song they replace
            // holds the file until it lets go, so it lets go as early as it can.
            if (!stillWanted(s, forPreload)) throw IOException("Playback request was superseded")
            if (start.channels > 8) throw IOException("Unsupported channel layout")
            s.sourceRate = start.rate
            var sampleRate = if (forPreload) OutputRules.preloadRate(start.rate, s.targetRate) else OutputRules.playableRate(start.rate)
            val track = if (forPreload) null else try {
                createOutputTrack(sampleRate)
            } catch (e: Exception) {
                // A rate this phone cannot open is converted to one every phone can.
                if (sampleRate == OutputRules.FALLBACK_RATE) throw e
                sampleRate = OutputRules.FALLBACK_RATE
                createOutputTrack(sampleRate)
            }
            s.audioTrack = track
            s.sampleRate = sampleRate
            timed("output")
            if (!stillWanted(s, forPreload)) {
                try { track?.release() } catch (_: Throwable) { }
                throw IOException("Playback request was superseded")
            }

            // With levelling off the tags change nothing that is heard, so they are read after the sound has started.
            val knownTags = song.replayGain
                ?: if (sound.levelling != 0) (ReplayGainReader.read(this, s.uri) ?: ReplayGainTags()).also { song.replayGain = it }
                else null
            timed("tags")
            val nativeEngine = NativeAudioEngine(sampleRate)
            s.engine = nativeEngine
            synchronized(configLock) {
                knownTags?.let { nativeEngine.setReplayGainMetadata(it) }
                soundApplier.apply(nativeEngine, sound, SoundPart.ALL, EffectsPass.open(this@PlaybackService, PaidEffect.BASS), EffectsPass.open(this@PlaybackService, PaidEffect.WIDE))
            }

            synchronized(sessionLock) {
                if (forPreload) {
                    if (preloadedSession !== s) throw IOException("Preload request was superseded")
                } else if (session !== s) {
                    throw IOException("Playback request was superseded")
                }
                s.running.set(true)
                if (!forPreload) {
                    outputTrack = track
                    s.outputHeadStartFrames = 0L
                    spectrum.reset()
                    if (s.autoPlay && requestAudioFocus()) {
                        failuresInRow = 0
                        acquireWakeLock()
                        main.post { if (session === s) enterForeground() }
                        track!!.play()
                    } else {
                        pausedForFocus = s.autoPlay
                        if (s.autoPlay) {
                            acquireWakeLock()
                            main.post { toast("Another app or a call is using the sound. Press play again.") }
                        }
                    }
                }
                s.dspThread = Thread({ runDsp(s) }, "Auralis-DSP")
                s.decoderThread = Thread({ runDecoder(s, start) }, "Auralis-decoder")
                s.dspThread?.start()
                s.decoderThread?.start()
                holding = false   // The decoder thread lets go of the song when it ends.
                if (!forPreload) {
                    val generation = ++outputGeneration
                    val output = track!!
                    val pump = Thread({ runOutput(generation, output) }, "Auralis-output")
                    outputPumpThread = pump
                    s.outputThread = pump
                    val fadeIn = fadeInOnStartMs
                    fadeInOnStartMs = 0
                    if (fadeIn > 0 && s.autoPlay) requestOutputFade(0.0f, 1.0f, fadeIn)
                    pump.start()
                    endSilenceAppliedForSession = false
                    endSilenceRemainingFrames = 0L
                    updateNowPlaying(s.entry)
                    updatePlaybackState(if (output.playState == AudioTrack.PLAYSTATE_PLAYING) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED)
                    updateNotification()
                }
            }
            timed("start")
            android.util.Log.i("AuralisOpen", "${if (forPreload) "next" else "play"} total=" +
                "${SystemClock.elapsedRealtime() - begun}ms$steps length=${s.durationMs / 1000}s mime=$mime")
            if (knownTags == null) readTagsLater(s.uri, song, nativeEngine)
        } catch (t: Throwable) {
            s.running.set(false)
            s.reader?.let {
                if (session === s || preloadedSession === s) it.broken = true
                if (holding) it.inUse.release()
            }
            try { s.audioTrack?.pause(); s.audioTrack?.stop() } catch (_: Throwable) { }
            val failedCurrent = synchronized(sessionLock) {
                if (session === s) { session = null; true } else false
            }
            val failedPreload = synchronized(sessionLock) {
                if (preloadedSession === s) { preloadedSession = null; preloadedQueueIndex = -1; true } else false
            }
            if (failedCurrent) {
                outputGeneration++
                outputTrack = null
                releaseWakeLock()
                abandonAudioFocus()
                updatePlaybackState(PlaybackState.STATE_STOPPED)
                updateNotification()
                if (retriedUri != s.uri) {
                    retriedUri = s.uri
                    main.postDelayed({
                        if (session == null && currentEntry()?.uri == s.uri) {
                            startQueueEntry(queueIndex, s.startPositionMs, s.autoPlay)
                        }
                    }, 300L)
                } else {
                    skipBrokenTrack(s, t.message ?: t.javaClass.simpleName)
                }
            }
            // A file that cannot be opened is not tried again every few seconds for the rest of the song.
            if (failedPreload) preloadBlockedUntil = SystemClock.elapsedRealtime() + 30_000L
            if (failedPreload && pendingManualTarget >= 0) {
                val target = pendingManualTarget
                val shouldPlay = isPlaying()
                pendingManualTarget = -1
                Handler(Looper.getMainLooper()).post { startQueueEntry(target, 0L, shouldPlay) }
            }
            scheduleSessionCleanup(s)
        }
    }

    private val tagExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Auralis-tags").apply { isDaemon = true }
    }

    /** So that switching levelling on during the song still finds its tags. A closed engine ignores them. */
    private fun readTagsLater(uri: Uri, song: SongReader, engine: NativeAudioEngine) {
        runCatching {
            tagExecutor.execute {
                val tags = ReplayGainReader.read(this, uri) ?: ReplayGainTags()
                song.replayGain = tags
                synchronized(configLock) { engine.setReplayGainMetadata(tags) }
            }
        }
    }

    private fun createOutputTrack(sampleRate: Int): AudioTrack {
        val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build())
            // Room for twice the speed and for growing; only part of it is filled (see resizeOutput).
            .setBufferSizeInBytes(OutputRules.bufferBytes(sampleRate, minBytes) * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IOException("The phone could not open the audio output")
        }
        resizeOutput(track)
        return track
    }

    private fun resizeOutput(track: AudioTrack) {
        runCatching {
            val minBytes = AudioTrack.getMinBufferSize(track.sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            val frames = OutputRules.bufferFrames(track.sampleRate, minBytes, speed, budgetPhone) + extraBufferFrames
            val set = track.setBufferSizeInFrames(frames)
            // Newer phones wait for this much before the first sound; it must not be more than the buffer holds.
            if (Build.VERSION.SDK_INT >= 31 && set > 0) track.setStartThresholdInFrames(set)
        }
    }

    /** Hands the decoder the next piece of the file; true once the end of the file has been handed over. */
    private fun feedDecoder(decoder: MediaCodec, extractor: MediaExtractor): Boolean {
        val index = decoder.dequeueInputBuffer(10_000)
        if (index < 0) return false
        val buffer = decoder.getInputBuffer(index) ?: throw IOException("Decoder returned an empty input buffer")
        buffer.clear()
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) {
            decoder.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
        extractor.advance()
        return false
    }

    /** Decodes up to the first sound. That buffer is left with the decoder thread, so nothing is lost. */
    private fun probeDecoder(s: PlaybackSession, decoder: MediaCodec, extractor: MediaExtractor, source: MediaFormat): DecoderStart {
        val info = MediaCodec.BufferInfo()
        var inputEos = false
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (true) {
            if (session !== s && preloadedSession !== s) throw IOException("Playback request was superseded")
            if (!inputEos) inputEos = feedDecoder(decoder, extractor)
            val index = decoder.dequeueOutputBuffer(info, 10_000)
            if (index >= 0) {
                if (info.size > 0 || (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    val output = decoder.getOutputFormat(index)
                    val rate = output.integerOr(MediaFormat.KEY_SAMPLE_RATE, source.integerOr(MediaFormat.KEY_SAMPLE_RATE, 44_100))
                    val channels = output.integerOr(MediaFormat.KEY_CHANNEL_COUNT, source.integerOr(MediaFormat.KEY_CHANNEL_COUNT, 2))
                    return DecoderStart(rate, channels.coerceAtLeast(1), index, info, inputEos)
                }
                decoder.releaseOutputBuffer(index, false)
            }
            if (SystemClock.elapsedRealtime() > deadline) throw IOException("The decoder produced no sound")
        }
    }

    /** A song that cannot be played is reported and skipped instead of stopping the music. */
    private fun skipBrokenTrack(s: PlaybackSession, reason: String) {
        failuresInRow++
        android.util.Log.w("Auralis", "Can't play ${s.uri}: $reason")
        main.post {
            toast("Can't play ${s.entry.title} ($reason)")
            if (s.autoPlay && failuresInRow <= 8 && session == null) {
                val next = synchronized(queueLock) {
                    when {
                        queueIndex + 1 < queue.size -> queueIndex + 1
                        repeatMode == REPEAT_ALL && queue.size > 1 -> 0
                        else -> -1
                    }
                }
                if (next >= 0) startQueueEntry(next, 0L, true)
            }
        }
    }

    /** The phone's preferred decoder first; if it refuses the file, every other one it has for that type. */
    private fun openDecoder(mime: String, format: MediaFormat): MediaCodec {
        fun open(create: () -> MediaCodec): MediaCodec {
            // Ask for float samples first: 24-bit files keep their full detail and a decoder that supports it does not
            // cut peaks to 16 bits. A decoder that cannot simply reports 16-bit, which is handled as before. Not for
            // raw PCM (WAV), where this key describes the data going in.
            val askFloat = mime != MediaFormat.MIMETYPE_AUDIO_RAW && Build.VERSION.SDK_INT >= 24
            var codec = create()
            try {
                if (askFloat) format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                codec.configure(format, null, null, 0)
                codec.start()
            } catch (t: Throwable) {
                codec.release()
                if (!askFloat) throw t
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                codec = create()
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                } catch (second: Throwable) {
                    codec.release()
                    throw second
                }
            }
            return codec
        }
        // Software decoders first: they behave the same on every phone, while some vendor audio
        // decoders refuse files, return the wrong rate or go silent. The vendor ones remain as fallbacks.
        var firstError: Throwable? = null
        for (name in runCatching { decoderNames(mime) }.getOrDefault(emptyList())) {
            try {
                return open { MediaCodec.createByCodecName(name) }
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
        }
        try {
            return open { MediaCodec.createDecoderByType(mime) }
        } catch (t: Throwable) {
            throw firstError ?: t
        }
    }

    private fun decoderNames(mime: String): List<String> {
        fun software(info: MediaCodecInfo): Boolean =
            if (Build.VERSION.SDK_INT >= 29) info.isSoftwareOnly
            else info.name.startsWith("OMX.google.") || info.name.startsWith("c2.android.")
        return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { info -> !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
            .sortedBy { if (software(it)) 0 else 1 }
            .map { it.name }
    }

    private fun toast(message: String) =
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    private fun runDecoder(s: PlaybackSession, start: DecoderStart) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val reader = s.reader ?: return
        val decoder = reader.codec
        val extractor = reader.extractor
        if (decoder == null || extractor == null) {
            reader.inUse.release()
            return
        }
        val stager = FrameStager(s)
        var inputEos = start.inputEos
        var outputEos = false
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        var actualChannels = start.channels
        val info = start.info
        var heldOutput = start.outputIndex
        var decodedUpToMs = s.requestedStartMs
        // Sound before the wanted spot is decoded but not played, so the song starts exactly where it was asked to.
        var trimToUs = if (s.requestedStartMs > 0L) s.requestedStartMs * 1000L else -1L
        var decoderRate = if (s.sourceRate > 0) s.sourceRate else s.sampleRate
        var resampler: StreamResampler? =
            if (decoderRate != s.sampleRate) StreamResampler(decoderRate, s.sampleRate) else null

        // The format only changes when the decoder says so (INFO_OUTPUT_FORMAT_CHANGED below), so it is read once here
        // instead of building a new MediaFormat for every buffer.
        runCatching {
            val first = decoder.outputFormat
            pcmEncoding = first.integerOr(MediaFormat.KEY_PCM_ENCODING, pcmEncoding)
            actualChannels = first.integerOr(MediaFormat.KEY_CHANNEL_COUNT, actualChannels).coerceAtLeast(1)
        }

        try {
            while (s.running.get() && !outputEos) {
                if (!inputEos) inputEos = feedDecoder(decoder, extractor)

                val outputIndex = if (heldOutput >= 0) heldOutput else decoder.dequeueOutputBuffer(info, 10_000)
                heldOutput = -1
                when {
                    outputIndex >= 0 -> {
                        val output = decoder.getOutputBuffer(outputIndex)
                        if (output != null && info.size > 0) {
                            if (actualChannels !in 1..8) throw IOException("Unsupported channel layout")
                            var offset = info.offset
                            var size = info.size
                            if (trimToUs >= 0L) {
                                val bytesPerFrame = pcmBytesPerSample(pcmEncoding) * actualChannels
                                val step = SeekTrim.step(info.presentationTimeUs, size / bytesPerFrame, decoderRate, trimToUs)
                                offset += step.skipFrames * bytesPerFrame
                                size -= step.skipFrames * bytesPerFrame
                                if (step.done) {
                                    // From here on the position is counted from the first sound that really plays.
                                    s.startPositionMs = step.playsFromUs / 1000L
                                    trimToUs = -1L
                                }
                            }
                            if (size > 0) {
                                output.position(offset)
                                output.limit(offset + size)
                                convertPcmToStereo(output.slice().order(ByteOrder.LITTLE_ENDIAN), pcmEncoding, actualChannels,
                                    stager, s, resampler)
                            }
                        }
                        if (info.size > 0) decodedUpToMs = info.presentationTimeUs / 1000L
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputEos = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val changed = decoder.outputFormat
                        val changedRate = changed.integerOr(MediaFormat.KEY_SAMPLE_RATE, decoderRate)
                        if (changedRate != decoderRate) {
                            decoderRate = changedRate
                            resampler = if (decoderRate != s.sampleRate) StreamResampler(decoderRate, s.sampleRate) else null
                        }
                        // A format without this key means 16-bit, whatever came before.
                        pcmEncoding = changed.integerOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        actualChannels = changed.integerOr(MediaFormat.KEY_CHANNEL_COUNT, actualChannels).coerceAtLeast(1)
                        if (actualChannels !in 1..8) throw IOException("Unsupported channel layout")
                    }
                }
            }
            // The last few samples are still inside the converter; without them a gapless join has a tiny cut.
            if (outputEos) resampler?.drain(stager)
            stager.flush()
        } catch (t: Throwable) {
            // Stop requests and codec shutdown can interrupt dequeue operations.
            // Damage in the last seconds of a file (common in downloads) just ends the song normally.
            val nearEnd = s.durationMs > 0L && decodedUpToMs >= s.durationMs - 3_000L
            if (s.running.get() && nearEnd) runCatching { stager.flush() }
            if (s.running.get() && !nearEnd) {
                reader.broken = true
                s.running.set(false)
                val at = playbackPositionMs()
                main.post {
                    if (preloadedSession === s) {
                        // A broken next song must not leave the Next button waiting for it.
                        val target = pendingManualTarget
                        pendingManualTarget = -1
                        cancelPreload()
                        preloadBlockedUntil = SystemClock.elapsedRealtime() + 5_000L
                        if (target >= 0) startQueueEntry(target, 0L, true)
                        return@post
                    }
                    if (session !== s) return@post
                    if (retriedUri != s.uri) {
                        retriedUri = s.uri
                        startQueueEntry(queueIndex, at, s.autoPlay)
                    } else {
                        stopCurrent()
                        skipBrokenTrack(s, t.message ?: t.javaClass.simpleName)
                    }
                }
            }
        } finally {
            s.decoderDone.set(true)
            // The file and decoder stay open until the session is cleared away, so a seek can use them again.
            reader.inUse.release()
        }
    }

    /**
     * Collects decoded frames into blocks of up to 1024 and hands each block to the DSP. Nothing is allocated per
     * sample: this runs 44,100 times a second or more on the audio side, and garbage made here shows up as pauses there.
     */
    private inner class FrameStager(private val s: PlaybackSession) : StreamResampler.Sink {
        private val staging = ByteBuffer.allocateDirect(1024 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0
            private set

        override fun put(l: Float, r: Float) {
            staging.putFloat(l)
            staging.putFloat(r)
            if (++frames == 1024) flush()
        }

        fun flush() {
            if (frames == 0) return
            val engine = s.engine
            if (engine != null) {
                staging.position(0)
                staging.limit(frames * 2 * 4)
                while (s.running.get() && !engine.enqueueInput(staging, frames)) Thread.sleep(queueFullWait(s))
            }
            staging.clear()
            frames = 0
        }
    }

    private fun convertPcmToStereo(
        pcm: ByteBuffer,
        encoding: Int,
        channels: Int,
        stager: FrameStager,
        s: PlaybackSession,
        resampler: StreamResampler?
    ) {
        val bytesPerFrame = pcmBytesPerSample(encoding) * channels
        val frameCount = pcm.remaining() / bytesPerFrame
        for (frame in 0 until frameCount) {
            val left = readPcmSample(pcm, encoding)
            var l = left
            var r = if (channels >= 2) readPcmSample(pcm, encoding) else left
            if (channels == 4) {
                // Front pair then rear pair: each rear goes to its own side.
                l = (l + readPcmSample(pcm, encoding) * 0.707f) * 0.586f
                r = (r + readPcmSample(pcm, encoding) * 0.707f) * 0.586f
            } else if (channels > 2) {
                // Surround files: fold the centre into both sides.
                val centre = readPcmSample(pcm, encoding) * 0.707f
                for (extra in 3 until channels) readPcmSample(pcm, encoding)
                l = (l + centre) * 0.586f
                r = (r + centre) * 0.586f
            }
            if (resampler == null) stager.put(l, r) else resampler.push(l, r, stager)
        }
        // A part-filled block stays in the stager for the next buffer. Sending it on now would use a whole queue slot
        // for a few frames (MP3 buffers are 1152 frames), leaving the queue with about half the music it is sized for.
    }

    private fun pcmBytesPerSample(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_8BIT -> 1
        else -> 2
    }

    private fun readPcmSample(buffer: ByteBuffer, encoding: Int): Float = when (encoding) {
        // A damaged file can decode to "not a number" in float, which would stick in the equalizer filters and
        // silence the rest of the song. Values above full scale are real detail and are kept.
        AudioFormat.ENCODING_PCM_FLOAT -> buffer.float.let { if (it.isFinite()) it else 0f }
        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xFF) - 128) / 128.0f
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt()
            val value = (b2 shl 16) or (b1 shl 8) or b0
            value / 8388608.0f
        }
        AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648.0f
        else -> buffer.short / 32768.0f
    }

    /**
     * How long a worker rests while the queue it feeds is full. The queues hold several blocks and the output holds a
     * quarter of a second, so resting this long cannot starve the sound; waking every few milliseconds only used battery.
     */
    private fun queueFullWait(s: PlaybackSession): Long = when {
        outputTrack?.playState != AudioTrack.PLAYSTATE_PLAYING -> 40L
        s !== session && s !== transitionIncoming -> 40L
        else -> 10L
    }

    private fun runDsp(s: PlaybackSession) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val engine = s.engine ?: return
        while (s.running.get()) {
            // Read the flag first: if the decoder finishes between the two calls, the last chunks
            // would otherwise be dropped before they were processed.
            val inputFinished = s.decoderDone.get()
            val result = engine.processOne()
            if (result > 0) continue
            if (result == 0 && inputFinished) {
                // Everything is processed. Hand over what the bass filter was still holding before the song is
                // declared finished.
                while (s.running.get() && engine.flushTail() < 0) {
                    try { Thread.sleep(5) } catch (_: InterruptedException) { break }
                }
                break
            }
            // Longer when the queue is full (always so while paused) to spare the battery.
            try { Thread.sleep(if (result < 0) queueFullWait(s) else 5L) } catch (_: InterruptedException) { break }
        }
        s.dspDone.set(true)
    }

    private fun runOutput(generation: Long, track: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var currentBuffer = ByteBuffer.allocateDirect(1024 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        var incomingBuffer = ByteBuffer.allocateDirect(1024 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        val mixedBuffer = ByteBuffer.allocateDirect(1024 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        val fadeBuffer = ByteBuffer.allocateDirect(1024 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        val zeroBuffer = ByteBuffer.allocateDirect(1024 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        var currentFrames = 0
        var currentOffset = 0
        var incomingFrames = 0
        var incomingOffset = 0
        var outputBytesWritten = 0L
        var fadeDrainTargetFrames = -1L
        var fadeStartFrame = -1L
        var incomingOwner: PlaybackSession? = null
        // Frames of music handed on so far; the same as the frames written until another speed is chosen.
        var sourceFrames = 0L
        var stretch: NativeTimeStretch? = null
        var stretchedBase = 0L   // music frames that went past before the stretcher existed
        var stretching = false
        var stretched = ByteBuffer.allocateDirect(0)
        val clock = SpeedClock()
        speedClock = track to clock
        var crossGuard: PeakGuard? = null
        var underruns = 0
        var blocksPlayed = 0

        fun takeStartFrame(): Long {
            val f = if (fadeStartFrame >= 0L) fadeStartFrame else sourceFrames
            fadeStartFrame = -1L
            return f
        }

        fun fill(engine: NativeAudioEngine?, buffer: ByteBuffer): Int {
            if (engine == null) return 0
            buffer.clear()
            return engine.dequeueOutput(buffer, 1024)
        }

        fun slice(buffer: ByteBuffer, frameOffset: Int, frames: Int): ByteBuffer {
            val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            view.position(frameOffset * 8)
            view.limit((frameOffset + frames) * 8)
            return view.slice().order(ByteOrder.LITTLE_ENDIAN)
        }

        fun send(block: ByteBuffer, count: Int) {
            if (count <= 0) return
            block.position(0)
            block.limit(count * 8)
            spectrum.push(block, count, outputBytesWritten / 8L)
            // Noted before writing, so the position is right while the block is going out.
            clock.add(outputBytesWritten / 8L + count, stretch?.let { stretchedBase + it.sourcePosition() } ?: sourceFrames)
            var bytesRemaining = count * 8
            while (bytesRemaining > 0 && outputGeneration == generation) {
                val written = track.write(block, bytesRemaining, AudioTrack.WRITE_NON_BLOCKING)
                if (written < 0) {
                    if (written == AudioTrack.ERROR_DEAD_OBJECT) {
                        val dead = session
                        val at = playbackPositionMs()
                        outputGeneration++
                        main.post { if (session === dead) startQueueEntry(queueIndex, at, dead?.autoPlay != false) }
                    }
                    try { Thread.sleep(5) } catch (_: InterruptedException) { return }
                    break
                }
                if (written == 0) {
                    // Nothing is taken while paused, so there is no need to ask a thousand times a second.
                    val rest = if (track.playState == AudioTrack.PLAYSTATE_PLAYING) 10L else 40L
                    try { Thread.sleep(rest) } catch (_: InterruptedException) { return }
                } else {
                    outputBytesWritten += written.toLong()
                    bytesRemaining -= written
                }
            }
        }

        /** Sends [frames] through the stretcher; with none, lets out what it still holds. */
        fun stretchAndSend(block: ByteBuffer?, frames: Int, rate: Float) {
            val s = stretch ?: return
            // Half speed doubles the sound, on top of what was waiting.
            val capacity = frames * 4 + track.sampleRate / 4
            if (stretched.capacity() < capacity * 8) stretched = ByteBuffer.allocateDirect(capacity * 8).order(ByteOrder.LITTLE_ENDIAN)
            stretched.clear()
            val made = s.process(block, frames, rate, stretched, capacity)
            stretching = rate != 1.0f
            send(stretched, made)
        }

        fun writeBlock(source: ByteBuffer, frames: Int) {
            var block = source
            val fade = outputFadeMixer
            if (fade != null && !fade.singleFadeComplete) {
                fadeBuffer.clear()
                // False when the fade was replaced or dropped just now: the music then goes out as it is.
                if (fade.processSingle(source, fadeBuffer, frames)) block = fadeBuffer
            }
            block.position(0)
            block.limit(frames * 8)
            val rate = speed
            sourceFrames += frames
            if (rate != 1.0f && stretch == null) {
                stretch = NativeTimeStretch(track.sampleRate)
                stretchedBase = sourceFrames - frames
            }
            // Once made it sees every block, so its count of the music stays right; at normal speed it changes nothing.
            if (stretch != null) stretchAndSend(block, frames, rate) else send(block, frames)
            // A buffer that ran dry while playing is too short for this phone: give it 40 ms more. The first second
            // after a start or a pause is not counted, as running dry there says nothing.
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                blocksPlayed = 0
            } else {
                val now = track.underrunCount
                if (++blocksPlayed > 50 && now > underruns && extraBufferFrames < track.sampleRate / 4) {
                    extraBufferFrames += track.sampleRate / 25
                    resizeOutput(track)
                }
                underruns = now
            }
            val activeFade = outputFadeMixer
            if (activeFade != null && activeFade.singleFadeComplete) {
                outputFadeMixer = null
                activeFade.close()
                if (pauseAfterFade || stopAfterFade || pendingSeekAfterFade != null) {
                    // The end of the fade may still be in the stretcher.
                    if (stretching) stretchAndSend(null, 0, 1.0f)
                    // The fade block is queued in AudioTrack. Defer pause/stop/seek
                    // until playbackHeadPosition has actually passed that block.
                    fadeDrainTargetFrames = outputBytesWritten / 8L
                }
            }
        }

        fun startFadeIfReady(active: PlaybackSession, incoming: PlaybackSession) {
            if (transitionMixer == null) {
                val ramp = NativeTransitionMixer(active.sampleRate)
                if (ramp.startCrossfade(transitionDurationMs, 1024)) {
                    transitionMixer = ramp
                } else {
                    ramp.close()
                    transitionMixer = null
                }
            }
        }

        while (outputGeneration == generation) {
            if (fadeDrainTargetFrames >= 0L) {
                // Never wait for ever: a few phones stop reporting just short of the last frame.
                val drainUntil = SystemClock.elapsedRealtime() + 2_000L
                var lastHead = -1L
                var movedAt = SystemClock.elapsedRealtime()
                while (outputGeneration == generation && SystemClock.elapsedRealtime() < drainUntil) {
                    val head = track.playbackHeadPosition.toLong() and 0xffffffffL
                    // A head that stands still has played all it is going to.
                    if (head != lastHead) {
                        lastHead = head
                        movedAt = SystemClock.elapsedRealtime()
                    } else if (SystemClock.elapsedRealtime() - movedAt > DRAIN_STALL_MS) break
                    // A pause from outside (call, unplug) stops the head; waiting on would never end.
                    if (head >= fadeDrainTargetFrames || track.playState != AudioTrack.PLAYSTATE_PLAYING) break
                    try { Thread.sleep(1) } catch (_: InterruptedException) { break }
                }
                if (outputGeneration != generation) break
                fadeDrainTargetFrames = -1L
                when {
                    pauseAfterFade -> {
                        pauseAfterFade = false
                        finishPause(track)
                    }
                    stopAfterFade -> {
                        stopAfterFade = false
                        Handler(Looper.getMainLooper()).post {
                            stopCurrent()
                            updatePlaybackState(PlaybackState.STATE_STOPPED)
                            updateNotification()
                        }
                        break
                    }
                    pendingSeekAfterFade != null -> {
                        val (position, wasPlaying) = pendingSeekAfterFade!!
                        pendingSeekAfterFade = null
                        val index = synchronized(queueLock) { queueIndex }
                        val seeking = session
                        Handler(Looper.getMainLooper()).post {
                            if (index >= 0 && session === seeking) startQueueEntry(index, position, wasPlaying, keepReader = true)
                            else seekTargetMs = -1L
                        }
                        break
                    }
                }
            }
            if (track.playState == AudioTrack.PLAYSTATE_PAUSED) {
                blocksPlayed = 0
                try { Thread.sleep(40) } catch (_: InterruptedException) { break }
                continue
            }
            val active = session ?: break
            val activeEngine = active.engine
            maybePreloadNext(active)

            val pendingTarget = pendingManualTarget
            val prepared = preloadedSession
            if (pendingTarget >= 0 && prepared != null && prepared.running.get() && prepared.engine != null) {
                if (prepared.sampleRate == active.sampleRate) {
                    transitionIncoming = prepared
                    transitionDurationMs = pendingManualDurationMs
                    pendingManualTarget = -1
                    pendingManualDurationMs = 0
                } else {
                    val target = pendingTarget
                    val wasPlaying = track.playState == AudioTrack.PLAYSTATE_PLAYING
                    pendingManualTarget = -1
                    pendingManualDurationMs = 0
                    Handler(Looper.getMainLooper()).post { startQueueEntry(target, 0L, wasPlaying) }
                    break
                }
            }

            maybeBeginAutomaticCrossfade(active)
            val incoming = transitionIncoming
            if (incomingOwner != null && incomingOwner !== incoming) {
                // The song being faded in was changed or dropped: forget its half-done fade and audio.
                incomingOwner = null
                incomingFrames = 0
                incomingOffset = 0
                fadeStartFrame = -1L
                transitionMixer?.close()
                transitionMixer = null
            }

            // Decided before reading the queue, so a last block that arrives in between is played, not skipped.
            val activeFinishedBeforeFill = active.decoderDone.get() && active.dspDone.get()
            if (currentFrames == 0) {
                currentFrames = fill(activeEngine, currentBuffer)
                currentOffset = 0
            }

            if (incoming != null) {
                if (incoming.sampleRate != active.sampleRate) {
                    transitionIncoming = null
                    transitionMixer?.close()
                    transitionMixer = null
                } else {
                    incomingOwner = incoming
                    if (incomingFrames == 0) {
                        incomingFrames = fill(incoming.engine, incomingBuffer)
                        incomingOffset = 0
                    }
                    if (incomingFrames == 0 && transitionMixer?.crossfadeComplete == false &&
                        !(incoming.decoderDone.get() && incoming.dspDone.get())) {
                        // Incoming slot is briefly behind: wait instead of letting the
                        // outgoing song jump back to full gain mid-fade.
                        try { Thread.sleep(1) } catch (_: InterruptedException) { break }
                        continue
                    }
                    val outgoingEnded = currentFrames == 0 && active.decoderDone.get() && active.dspDone.get()
                    if (incomingFrames > 0 && (currentFrames > 0 || outgoingEnded)) {
                        if (fadeStartFrame < 0L) {
                            fadeStartFrame = sourceFrames
                            crossGuard = PeakGuard(active.sampleRate)
                        }
                        startFadeIfReady(active, incoming)
                        val frames = if (currentFrames > 0) minOf(currentFrames - currentOffset, incomingFrames - incomingOffset)
                            else incomingFrames - incomingOffset
                        val outSlice = if (currentFrames > 0) slice(currentBuffer, currentOffset, frames) else null
                        val inSlice = slice(incomingBuffer, incomingOffset, frames)
                        mixedBuffer.clear()
                        mixedBuffer.limit(frames * 8)
                        if (transitionMixer?.processCrossfade(outSlice, inSlice, mixedBuffer, frames) != true) {
                            mixedBuffer.position(0)
                            mixedBuffer.put(inSlice)
                            mixedBuffer.flip()
                        }
                        mixedBuffer.position(0)
                        // Two full-level songs together can pass full scale; with the Volume boost that is left alone.
                        if (sound.boostDb == 0f) crossGuard?.process(mixedBuffer, frames)
                        writeBlock(mixedBuffer, frames)
                        if (currentFrames > 0) {
                            active.framesConsumed += frames
                            currentOffset += frames
                        }
                        incoming.framesConsumed += frames
                        incomingOffset += frames
                        if (currentFrames > 0 && currentOffset >= currentFrames) { currentFrames = 0; currentOffset = 0 }
                        if (incomingOffset >= incomingFrames) { incomingFrames = 0; incomingOffset = 0 }
                        if (transitionMixer?.crossfadeComplete == true) {
                            val old = active
                            finishTransition(old, incoming, track, takeStartFrame())
                            // Keep any unread incoming frames as the new current stream.
                            val oldCurrentBuffer = currentBuffer
                            currentBuffer = incomingBuffer
                            incomingBuffer = oldCurrentBuffer
                            currentFrames = incomingFrames
                            currentOffset = incomingOffset
                            incomingFrames = 0
                            incomingOffset = 0
                        }
                        continue
                    }
                }
            }

            if (currentFrames > 0) {
                val frames = currentFrames - currentOffset
                val block = slice(currentBuffer, currentOffset, frames)
                writeBlock(block, frames)
                active.framesConsumed += frames
                currentFrames = 0
                currentOffset = 0
                continue
            }

            if (activeFinishedBeforeFill) {
                val fadingIn = transitionIncoming
                if (fadingIn != null && transitionMixer?.crossfadeComplete == false &&
                    !(fadingIn.decoderDone.get() && fadingIn.dspDone.get())) {
                    try { Thread.sleep(1) } catch (_: InterruptedException) { break }
                    continue
                }
                if (!endSilenceAppliedForSession && transitionIncoming == null &&
                    transitionSettings.trackEndSilenceMs > 0) {
                    endSilenceAppliedForSession = true
                    endSilenceRemainingFrames = active.sampleRate.toLong() * transitionSettings.trackEndSilenceMs / 1000L
                }
                if (endSilenceRemainingFrames > 0L && transitionIncoming == null) {
                    val frames = minOf(1024L, endSilenceRemainingFrames).toInt()
                    zeroBuffer.clear()
                    zeroBuffer.limit(frames * 8)
                    for (i in 0 until frames * 2) zeroBuffer.putFloat(0.0f)
                    zeroBuffer.flip()
                    writeBlock(zeroBuffer, frames)
                    endSilenceRemainingFrames -= frames
                    continue
                }

                val readyNext = preloadedSession
                if (transitionIncoming != null && readyNext === transitionIncoming) {
                    // The outgoing slot ended before the fade could complete. MBS's
                    // native path explicitly has a FADE_OUT_CRITICAL no-frames case.
                    finishTransition(active, readyNext!!, track, takeStartFrame())
                    val oldCurrentBuffer = currentBuffer
                    currentBuffer = incomingBuffer
                    incomingBuffer = oldCurrentBuffer
                    currentFrames = incomingFrames
                    currentOffset = incomingOffset
                    incomingFrames = 0
                    incomingOffset = 0
                    continue
                }
                if (readyNext != null && readyNext.running.get() && readyNext.engine != null &&
                    readyNext.sampleRate == active.sampleRate) {
                    finishTransition(active, readyNext!!, track, takeStartFrame())
                    val oldCurrentBuffer = currentBuffer
                    currentBuffer = incomingBuffer
                    incomingBuffer = oldCurrentBuffer
                    currentFrames = incomingFrames
                    currentOffset = incomingOffset
                    incomingFrames = 0
                    incomingOffset = 0
                    continue
                }
                // Wait for a next song still opening; one that needs its own output is started after this one.
                if (readyNext != null && (!readyNext.running.get() || readyNext.sampleRate == active.sampleRate) &&
                    !readyNext.decoderDone.get() && !readyNext.dspDone.get()) {
                    try { Thread.sleep(1) } catch (_: InterruptedException) { break }
                    continue
                }
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    try { Thread.sleep(10) } catch (_: InterruptedException) { break }
                    continue
                }
                // A pause or seek asked for in the last moment still counts.
                if (pauseAfterFade || stopAfterFade || pendingSeekAfterFade != null) {
                    outputFadeMixer?.close()
                    outputFadeMixer = null
                    fadeDrainTargetFrames = outputBytesWritten / 8L
                    continue
                }
                if (stretching) stretchAndSend(null, 0, 1.0f)
                val old = active
                outputGeneration++
                try {
                    track.stop()
                    val end = outputBytesWritten / 8L
                    var waited = 0
                    while (waited < 1000 && (track.playbackHeadPosition.toLong() and 0xffffffffL) < end) {
                        Thread.sleep(10)
                        waited += 10
                    }
                } catch (_: Throwable) { }
                Handler(Looper.getMainLooper()).post {
                    if (session === old) onPlaybackEnded(old)
                }
                break
            }
            try { Thread.sleep(1) } catch (_: InterruptedException) { break }
        }
        stretch?.close()
    }

    private fun stopCurrent(changingSong: Boolean = false) {
        val pair = synchronized(sessionLock) {
            val current = session
            val preload = preloadedSession
            session = null
            preloadedSession = null
            preloadedQueueIndex = -1
            transitionIncoming = null
            pendingManualTarget = -1
            pendingManualDurationMs = 0
            outputGeneration++
            current?.running?.set(false)
            preload?.running?.set(false)
            current to preload
        }
        val old = pair.first
        val preload = pair.second
        transitionMixer?.close()
        transitionMixer = null
        outputFadeMixer?.close()
        outputFadeMixer = null
        pauseAfterFade = false
        stopAfterFade = false
        pendingSeekAfterFade = null
        seekTargetMs = -1L
        seekRamp?.let { main.removeCallbacks(it) }
        seekRamp = null
        seekRampTo = -1L
        endSilenceRemainingFrames = 0L
        endSilenceAppliedForSession = false
        outputTrack = null
        outputPumpThread?.interrupt()
        if (!changingSong) {
            releaseWakeLock()
            abandonAudioFocus()
            updatePlaybackState(PlaybackState.STATE_STOPPED)
        }
        if (old != null) scheduleSessionCleanup(old)
        if (preload != null && preload !== old) scheduleSessionCleanup(preload)
    }

    /**
     * Decoder shutdown and resource release happen off the main thread. Track changes
     * must never wait synchronously for codec, DSP, or AudioTrack workers to exit.
     */
    private fun scheduleSessionCleanup(old: PlaybackSession) {
        if (!old.cleanupQueued.compareAndSet(false, true)) return
        val cleanup = Runnable {
            val complete = cleanupSession(old)
            old.cleanupQueued.set(false)
            if (!complete) scheduleSessionCleanup(old)
        }
        try {
            cleanupExecutor.execute(cleanup)
        } catch (_: Throwable) {
            Thread({
                while (!cleanupSession(old)) {
                    try { Thread.sleep(100) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                old.cleanupQueued.set(false)
            }, "Auralis-cleanup-fallback").apply { isDaemon = true; start() }
        }
    }

    private fun cleanupSession(old: PlaybackSession): Boolean {
        val threads = listOf(old.prepareThread, old.decoderThread, old.dspThread, old.outputThread)
        threads.forEach { thread ->
            if (thread != null && thread !== Thread.currentThread() && thread.isAlive) {
                try { thread.join(1200) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
        if (threads.any { it != null && it !== Thread.currentThread() && it.isAlive }) return false

        if (old.resourcesReleased.compareAndSet(false, true)) {
            try { old.audioTrack?.pause(); old.audioTrack?.flush(); old.audioTrack?.stop() } catch (_: Throwable) { }
            try { old.audioTrack?.release() } catch (_: Throwable) { }
            old.reader?.drop()
            try { old.engine?.close() } catch (_: Throwable) { }
        }
        return true
    }

    private fun startQueueEntry(index: Int, positionMs: Long, autoPlay: Boolean = true, keepReader: Boolean = false) {
        val entry = synchronized(queueLock) {
            if (index !in queue.indices) return
            queueIndex = index
            queue[index]
        }
        // Taken before the old session is cleared away, which would otherwise close it.
        val reader = if (keepReader) session?.reader?.takeIf { it.uri == entry.uri && !it.broken }?.share() else null
        // A song already made ready as the next one keeps its open file, even when it has to start on a new output.
        val ready = if (reader != null) null else synchronized(sessionLock) {
            preloadedSession?.takeIf { it.entry.uri == entry.uri }?.reader?.takeIf { !it.broken }?.share()
        }
        stopCurrent(changingSong = true)
        heldPositionMs = 0L
        if (autoPlay) acquireWakeLock() else releaseWakeLock()
        preloadBlockedUntil = 0L
        val next = PlaybackSession(entry, positionMs.coerceAtLeast(0L), autoPlay)
        next.reader = reader ?: ready ?: takeSpare(entry.uri)
        synchronized(sessionLock) {
            session = next
            val thread = Thread({ prepareAndStart(next, false) }, "Auralis-prepare")
            next.prepareThread = thread
            thread.start()
        }
        updateNowPlaying(entry)
        updateNotification()
        persistSession(positionMs.coerceAtLeast(0L))
        // A seek or a restart of the same song (keepReader) is not another listen.
        if (autoPlay && positionMs <= 0L && !keepReader) countWhenHeard(entry)
    }

    @Volatile private var hearing: QueueEntry? = null
    @Volatile private var heardMs = 0L

    /** "Jump back in", Recently played and Most played list songs that were listened to, not ones skipped past. */
    private val listening = object : Runnable {
        override fun run() {
            val entry = hearing ?: return
            val current = session ?: return
            if (current.entry.uri != entry.uri) return
            if (isPlaying()) heardMs += LISTEN_STEP_MS
            val length = if (current.durationMs > 0L) current.durationMs else entry.durationMs
            val enough = if (length > 0L) minOf(LISTEN_MS, length / 2) else LISTEN_MS
            if (heardMs >= enough) {
                hearing = null
                PlayHistory.record(this@PlaybackService, entry.uri)
            } else main.postDelayed(this, LISTEN_STEP_MS)
        }
    }

    private fun countWhenHeard(entry: QueueEntry) {
        main.removeCallbacks(listening)
        hearing = entry
        heardMs = 0L
        main.postDelayed(listening, LISTEN_STEP_MS)
    }

    private fun advanceQueue(userInitiated: Boolean) {
        val target = nextQueueIndex(userInitiated)
        if (!userInitiated && stopAtTrackEnd) {
            stopAtTrackEnd = false
            if (target >= 0) startQueueEntry(target, 0L, false) else stopCurrent()
            updateNotification()
            changed()
            return
        }
        if (target >= 0) {
            if (userInitiated) {
                retriedUri = null
                failuresInRow = 0
                requestManualQueueChange(target, transitionSettings.manualCrossfadeMs(), true)
            }
            else startQueueEntry(target, 0L, true)
        } else if (!userInitiated) {
            stopCurrent()
            updateNotification()
            changed()
        }
    }

    private fun nextQueueIndex(userInitiated: Boolean): Int = synchronized(queueLock) {
        if (queue.isEmpty()) return@synchronized -1
        // A second skip made during a blend counts on from the song being blended in.
        val from = if (userInitiated) headingIndex() else queueIndex
        when {
            !userInitiated && repeatMode == REPEAT_ONE -> queueIndex
            from + 1 < queue.size -> from + 1
            repeatMode == REPEAT_ALL || userInitiated -> 0
            else -> -1
        }
    }

    private fun requestManualQueueChange(index: Int, crossfadeMs: Int, autoPlay: Boolean) {
        val entry = synchronized(queueLock) { queue.getOrNull(index) } ?: return
        // A pause still fading out must not pause the song that was just asked for.
        if (crossfadeMs <= 0 || !autoPlay || !isPlaying() || pauseAfterFade) {
            startQueueEntry(index, 0L, autoPlay)
            return
        }
        val existing = preloadedSession
        // Already being made ready, finished or not: wait for it. Opening it again would throw away the work done
        // so far, and a long mix takes a while. Its rate is only known once it runs; the output thread checks again.
        if (existing != null && existing.entry.uri == entry.uri) {
            if (existing.running.get() && session?.sampleRate != existing.sampleRate) {
                startQueueEntry(index, 0L, autoPlay)
                return
            }
            synchronized(queueLock) { preloadedQueueIndex = index }
            manualIncoming = existing
            pendingManualDurationMs = crossfadeMs
            pendingManualTarget = index
            announceSkip()
            return
        }
        cancelPreload()
        pendingManualTarget = index
        pendingManualDurationMs = crossfadeMs
        startPreload(index)
        manualIncoming = preloadedSession
        announceSkip()
    }

    /** Puts the song being skipped to on the player, the notification and the lock screen while it is still opening. */
    private fun announceSkip() {
        val entry = currentEntry() ?: return
        updateNowPlaying(entry)
        updatePlaybackState(PlaybackState.STATE_PLAYING)
        updateNotification()
    }

    /** A skip taken back before its song was heard: the playing song carries on and is shown again. */
    private fun stayOnCurrent() {
        pendingManualTarget = -1
        pendingManualDurationMs = 0
        cancelPreload()
        announceSkip()
    }

    private fun startPreload(index: Int) {
        val entry = synchronized(queueLock) { queue.getOrNull(index) } ?: return
        synchronized(sessionLock) {
            if (preloadedSession != null || index !in queue.indices) return
            val next = PlaybackSession(entry, 0L, true).also { it.targetRate = session?.sampleRate ?: 0 }
            next.reader = takeSpare(entry.uri)
            preloadedSession = next
            preloadedQueueIndex = index
            val thread = Thread({ prepareAndStart(next, true) }, "Auralis-preload")
            next.prepareThread = thread
            thread.start()
        }
    }

    private fun cancelPreload() {
        val stale = synchronized(sessionLock) {
            val old = preloadedSession
            preloadedSession = null
            preloadedQueueIndex = -1
            transitionIncoming = null
            old?.running?.set(false)
            old
        }
        if (stale != null) scheduleSessionCleanup(stale)
    }

    private fun remainingFrames(active: PlaybackSession): Long {
        val rate = active.sampleRate.toLong().coerceAtLeast(1L)
        val total = active.durationMs * rate / 1000L
        val start = active.startPositionMs * rate / 1000L
        return total - start - active.framesConsumed
    }

    private fun invalidatePreload() {
        if (transitionIncoming == null && pendingManualTarget < 0) cancelPreload()
    }

    private fun maybePreloadNext(active: PlaybackSession) {
        warmPrevious(active)
        if (stopAtTrackEnd) return
        if (preloadedSession != null || transitionIncoming != null || pendingManualTarget >= 0) return
        if (SystemClock.elapsedRealtime() < preloadBlockedUntil) return
        val fadeMs = transitionSettings.automaticCrossfadeMs(shuffleEnabled)
        val leadMs = max(max(transitionSettings.gaplessPreloadMs, fadeMs + 1500), DEFAULT_PRELOAD_LEAD_MS)
        // The next song is made ready soon after this one starts, so Next takes the same short time whenever it is
        // pressed. The wait first leaves the phone free while the current song settles in.
        val settled = repeatMode != REPEAT_ONE &&
            active.framesConsumed >= active.sampleRate.toLong() * EARLY_PRELOAD_AFTER_MS / 1000L
        if (settled) {
            // Ready early: nothing more to wait for.
        } else if (active.durationMs <= 0L) {
            // Unknown length: preload as soon as the decoder has read the whole file.
            if (!active.decoderDone.get()) return
        } else {
            val remainingMs = remainingFrames(active) * 1000L / active.sampleRate.coerceAtLeast(1)
            if (remainingMs > leadMs) return
        }
        val next = nextQueueIndex(false)
        if (next >= 0) startPreload(next)
    }

    private fun maybeBeginAutomaticCrossfade(active: PlaybackSession) {
        if (transitionIncoming != null || pendingManualTarget >= 0 || transitionMixer != null) return
        val next = preloadedSession ?: return
        if (!next.running.get() || next.engine == null || next.sampleRate != active.sampleRate) return
        val fadeMs = transitionSettings.automaticCrossfadeMs(shuffleEnabled)
        if (fadeMs <= 0 || active.durationMs <= 0L) return
        // Frame-accurate: counted from audio actually handed to the output, not the playback head,
        // so the fade ends exactly when the outgoing song does.
        val fadeFrames = active.sampleRate.toLong() * fadeMs / 1000L
        if (remainingFrames(active) <= fadeFrames) {
            transitionDurationMs = fadeMs
            transitionIncoming = next
        }
    }

    private fun finishTransition(old: PlaybackSession, incoming: PlaybackSession, track: AudioTrack, startFrame: Long) {
        val validIndex = synchronized(queueLock) {
            when {
                preloadedQueueIndex in queue.indices && queue[preloadedQueueIndex].uri == incoming.entry.uri -> preloadedQueueIndex
                else -> queue.indexOfFirst { it.uri == incoming.entry.uri }
            }
        }
        if (validIndex < 0) {
            transitionIncoming = null
            transitionMixer?.close()
            transitionMixer = null
            cancelPreload()
            return
        }
        synchronized(sessionLock) {
            if (session !== old || preloadedSession !== incoming) return
            session = incoming
            queueIndex = validIndex
            preloadedSession = null
            preloadedQueueIndex = -1
            transitionIncoming = null
            incoming.audioTrack = track
            incoming.outputHeadStartFrames = startFrame
            incoming.outputThread = outputPumpThread
            old.audioTrack = null
            old.outputThread = null
        }
        transitionMixer?.close()
        transitionMixer = null
        transitionDurationMs = 0
        endSilenceRemainingFrames = 0L
        endSilenceAppliedForSession = false
        old.running.set(false)
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) acquireWakeLock()
        updateNowPlaying(incoming.entry)
        updatePlaybackState(if (track.playState == AudioTrack.PLAYSTATE_PLAYING) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED)
        updateNotification()
        persistSession(0L)
        countWhenHeard(incoming.entry)
        scheduleSessionCleanup(old)
    }

    private fun requestOutputFade(start: Float, end: Float, durationMs: Int,
                                  pauseAfter: Boolean = false, stopAfter: Boolean = false) {
        val rate = session?.sampleRate ?: outputTrack?.sampleRate ?: return
        outputFadeMixer?.close()
        outputFadeMixer = null
        val fade = NativeTransitionMixer(rate)
        // Started before the output thread can see it, or it would look already finished.
        val started = fade.startSingleFade(start, end, durationMs, 1024)
        pauseAfterFade = pauseAfter
        stopAfterFade = stopAfter
        if (started) {
            outputFadeMixer = fade
        } else {
            fade.close()
            when {
                pauseAfter -> outputTrack?.let { finishPause(it) }
                stopAfter -> {
                    stopCurrent()
                    updatePlaybackState(PlaybackState.STATE_STOPPED)
                    updateNotification()
                }
                pendingSeekAfterFade != null -> {
                    val (position, wasPlaying) = pendingSeekAfterFade!!
                    pendingSeekAfterFade = null
                    val index = synchronized(queueLock) { queueIndex }
                    if (index >= 0) startQueueEntry(index, position, wasPlaying)
                }
            }
        }
    }

    /** The output is being paused from outside: nothing half done may act after it carries on. */
    private fun cancelFades() {
        pauseAfterFade = false
        stopAfterFade = false
        pendingSeekAfterFade = null
        seekTargetMs = -1L
        fadeInOnStartMs = 0
        outputFadeMixer?.close()
        outputFadeMixer = null
    }

    private fun finishPause(track: AudioTrack) {
        try { track.pause() } catch (_: Throwable) { }
        session?.autoPlay = false
        releaseWakeLock()
        persistSession()
        updatePlaybackState(PlaybackState.STATE_PAUSED)
        // Keep the notification, but let the system (and the listener) dismiss it.
        main.post {
            if (!isPlaying() && inForeground) {
                stopForeground(STOP_FOREGROUND_DETACH)
                inForeground = false
            }
            updateNotification()
        }
    }

    private fun onPlaybackEnded(s: PlaybackSession) {
        if (session !== s) return
        retriedUri = null
        advanceQueue(userInitiated = false)
    }

    private fun createMediaSession() {
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        mediaSession = MediaSession(this, "Auralis").apply {
            setSessionActivity(launch)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onSkipToNext() = skipToNext()
                override fun onSkipToPrevious() = skipToPrevious()
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onStop() = pausePlayback()
                override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                    if (action == ACTION_FAVOURITE) toggleCurrentFavourite()
                    if (action == ACTION_SHUFFLE) setShuffle(!shuffleEnabled)
                    if (action == ACTION_CLOSE) closePlayer()
                }
            })
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            isActive = true
        }
        volumeProvider = null  // a new session gets a new volume scale
        publishVolume()
    }

    private fun updateNowPlaying(entry: QueueEntry) {
        publishMetadata(entry, if (notificationArtUri == entry.uri) notificationArt else null)
        changed()
    }

    private fun publishMetadata(entry: QueueEntry, art: Bitmap?) {
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, entry.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, entry.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, entry.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, session?.takeIf { it.entry.uri == entry.uri }?.durationMs?.takeIf { it > 0L } ?: entry.durationMs)
        if (art != null) builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
        mediaSession?.setMetadata(builder.build())
    }

    private fun updatePlaybackState(state: Int) {
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
        val id = currentMediaId()
        val builder = PlaybackState.Builder().setActions(actions)
            .setState(state, playbackPositionMs(), if (state == PlaybackState.STATE_PLAYING) speed else 0.0f)
        if (id >= 0L) {
            val liked = playlistStore.isFavourite(id)
            builder.addCustomAction(ACTION_FAVOURITE, if (liked) "Remove favourite" else "Favourite",
                if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart)
        }
        // Android 13 and later draw the shade and lock screen player from these, not from the notification's buttons.
        // The second one sits in the lower right corner, so the close cross comes second; where there is no heart,
        // shuffle takes the first place. A third one is only shown by other controllers, a watch or a car.
        val shuffleLabel = if (shuffleEnabled) "Shuffle on" else "Shuffle off"
        val shuffleIcon = if (shuffleEnabled) R.drawable.ic_shuffle_on else R.drawable.ic_shuffle
        if (id < 0L) builder.addCustomAction(ACTION_SHUFFLE, shuffleLabel, shuffleIcon)
        builder.addCustomAction(ACTION_CLOSE, "Close", R.drawable.ic_close)
        if (id >= 0L) builder.addCustomAction(ACTION_SHUFFLE, shuffleLabel, shuffleIcon)
        mediaSession?.setPlaybackState(builder.build())
        changed()
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                outputTrack?.setVolume(1.0f)
                if (pausedForFocus) {
                    if (outputTrack != null) acquireWakeLock()
                    outputTrack?.play()
                    pausedForFocus = false
                    updatePlaybackState(PlaybackState.STATE_PLAYING)
                    updateNotification()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                pausedForFocus = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT &&
                    (pausedForFocus || (isPlaying() && !pauseAfterFade))
                cancelFades()
                if (change == AudioManager.AUDIOFOCUS_LOSS) session?.autoPlay = false
                outputTrack?.pause()
                releaseWakeLock()
                persistSession()
                updatePlaybackState(PlaybackState.STATE_PAUSED)
                updateNotification()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> outputTrack?.setVolume(0.2f)
        }
    }

    private fun requestAudioFocus(): Boolean {
        val manager = audioManager ?: return true
        val result = if (Build.VERSION.SDK_INT >= 26) {
            val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(audioFocusListener)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = request
            manager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= 26) audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
        else {
            @Suppress("DEPRECATION")
            manager.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        runCatching { lock.acquire(4 * 60 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) runCatching { lock.release() }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Playback controls", NotificationManager.IMPORTANCE_LOW))
        }
    }

    @Volatile private var notificationArtUri: Uri? = null
    @Volatile private var notificationArt: Bitmap? = null

    private val coverFound = object : MetaListener {
        override fun onArtworkReady(uri: Uri) {
            if (notificationArtUri == uri) loadNotificationArt(uri)
        }
    }

    private fun loadNotificationArt(uri: Uri) {
        notificationArtUri = uri
        notificationArt = null
        runCatching {
            artExecutor.execute {
                // A song with no cover of its own gets its sleeve here too, not a blank lock screen.
                val bitmap = CoverArt.load(this, uri, 512) ?: PlaceholderCover.bitmap(uri.toString(), 512)
                if (notificationArtUri == uri) {
                    notificationArt = bitmap
                    main.post {
                        currentEntry()?.takeIf { it.uri == uri }?.let { publishMetadata(it, bitmap) }
                        updateNotification()
                    }
                }
            }
        }
    }

    private fun buildNotification(): Notification {
        val launch = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val entry = currentEntry()
        fun action(name: String, code: Int): PendingIntent {
            val intent = Intent(this, PlaybackService::class.java).setAction(name)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return if (name == ACTION_PLAY) PendingIntent.getForegroundService(this, code, intent, flags)
            else PendingIntent.getService(this, code, intent, flags)
        }
        val playing = isPlaying()
        if (entry != null && notificationArtUri != entry.uri) loadNotificationArt(entry.uri)
        val art = if (entry != null && notificationArtUri == entry.uri) notificationArt else null
        fun button(icon: Int, label: String, name: String, code: Int) = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), label, action(name, code)).build()
        val liked = currentMediaId().let { it >= 0L && playlistStore.isFavourite(it) }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setLargeIcon(art)
            .setContentTitle(entry?.title ?: "MBS Player")
            .setContentText(entry?.artist ?: "")
            .setContentIntent(launch)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setDeleteIntent(action(ACTION_CLOSE, 9))
            .setOngoing(playing)
            .addAction(button(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart, "Favourite", ACTION_FAVOURITE, 4))
            .addAction(button(R.drawable.ic_previous, "Previous", ACTION_PREVIOUS, 1))
            .addAction(button(if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (playing) "Pause" else "Play", if (playing) ACTION_PAUSE else ACTION_PLAY, 2))
            .addAction(button(R.drawable.ic_next, "Next", ACTION_NEXT, 3))
            .addAction(button(R.drawable.ic_close, "Close", ACTION_CLOSE, 5))
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession?.sessionToken).setShowActionsInCompactView(1, 2, 3))
            .build()
    }

    private fun updateNotification() {
        main.post {
            val entry = currentEntry()
            PlayerWidget.update(this, entry?.title, entry?.artist,
                if (entry != null && entry.uri == notificationArtUri) notificationArt else null, isPlaying())
            // Nothing is shown until the listener has actually started something.
            val manager = getSystemService(NotificationManager::class.java)
            val shown = inForeground || manager.activeNotifications.any { it.id == NOTIFICATION_ID }
            if (shown && entry != null) manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    override fun onDestroy() {
        dropSpares()
        audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        MetaEngine.removeListener(coverFound)
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        if (volumeReceiverRegistered) {
            runCatching { unregisterReceiver(volumeReceiver) }
            volumeReceiverRegistered = false
        }
        persistSession()
        stopCurrent()
        main.removeCallbacksAndMessages(null)
        PlayerWidget.update(this, currentEntry()?.title, currentEntry()?.artist, null, false)
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        cleanupExecutor.shutdown()
        artExecutor.shutdown()
        persistExecutor.shutdown()
        tagExecutor.shutdown()
        super.onDestroy()
    }

    internal data class QueueEntry(val uri: Uri, val title: String, val artist: String, val album: String, val durationMs: Long, val order: Double)

    /** The decoder's first output buffer and the shape of the sound in it. */
    private class DecoderStart(val rate: Int, val channels: Int, val outputIndex: Int,
                               val info: MediaCodec.BufferInfo, val inputEos: Boolean)

    private inner class PlaybackSession(val entry: QueueEntry, requestedStartMs: Long = 0L, autoPlay: Boolean = true) {
        /** Where the listener asked the song to start. */
        val requestedStartMs: Long = requestedStartMs
        /** Where the first sound that plays really is; set again once the decoder has reached it. */
        @Volatile var startPositionMs: Long = requestedStartMs
        @Volatile var autoPlay: Boolean = autoPlay
        val uri: Uri = entry.uri
        @Volatile var sampleRate: Int = 48000
        @Volatile var sourceRate: Int = 0
        @Volatile var targetRate: Int = 0
        @Volatile var framesConsumed: Long = 0L
        @Volatile var durationMs: Long = entry.durationMs
        val running = AtomicBoolean(false)
        val decoderDone = AtomicBoolean(false)
        val dspDone = AtomicBoolean(false)
        val cleanupQueued = AtomicBoolean(false)
        val resourcesReleased = AtomicBoolean(false)
        @Volatile var prepareThread: Thread? = null
        @Volatile var reader: SongReader? = null
        @Volatile var engine: NativeAudioEngine? = null
        @Volatile var audioTrack: AudioTrack? = null
        @Volatile var outputHeadStartFrames: Long = 0L
        @Volatile var decoderThread: Thread? = null
        @Volatile var dspThread: Thread? = null
        @Volatile var outputThread: Thread? = null
    }

    private fun MediaFormat.integerOr(key: String, fallback: Int): Int =
        try { if (containsKey(key)) getInteger(key) else fallback } catch (_: Throwable) { fallback }

    companion object {
        private const val SEEK_HOLD_MAX_MS = 5_000L
        private const val LISTEN_MS = 5_000L
        private const val LISTEN_STEP_MS = 500L
        private const val DRAIN_STALL_MS = 150L
        private const val READER_WAIT_MS = 1_500L
        private const val READER_STEP_MS = 50L
        const val REPEAT_OFF = 0
        const val REPEAT_ALL = 1
        const val REPEAT_ONE = 2
        const val ACTION_TOGGLE = "com.auralis.action.TOGGLE"
        private const val ACTION_FAVOURITE = "com.auralis.action.FAVOURITE"
        private const val ACTION_SHUFFLE = "com.auralis.action.SHUFFLE"
        private const val ACTION_CLOSE = "com.auralis.action.CLOSE"
        const val ACTION_PLAY = "com.auralis.action.PLAY"
        private const val ACTION_PAUSE = "com.auralis.action.PAUSE"
        const val ACTION_NEXT = "com.auralis.action.NEXT"
        const val ACTION_PREVIOUS = "com.auralis.action.PREVIOUS"
        private const val CHANNEL_ID = "auralis-playback"
        private const val NOTIFICATION_ID = 41
        private const val DEFAULT_PRELOAD_LEAD_MS = 3_000
        private const val EARLY_PRELOAD_AFTER_MS = 1_500
    }
}
