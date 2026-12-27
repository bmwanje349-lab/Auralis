package com.auralis

import android.annotation.SuppressLint
import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.window.OnBackInvokedDispatcher
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The app's single window: four tabs, pages on top of them, the mini player and the full player. */
class MainActivity : Activity() {
    internal companion object {
        const val TAB_HOME = 0
        const val TAB_LIBRARY = 1
        const val TAB_DISCOVER = 3
        const val TAB_SOUND = 2
        private const val STATE_TAB = "tab"
        private const val STATE_OPEN = "open_pages"
        private const val STATE_SETTINGS = "settings"
        /** The first run looks at the icon this long before the permission is asked. */
        private const val SPLASH_FIRST_MS = 1_300L
        /** On later runs the turning circle appears this long after the icon. */
        private const val SPLASH_SPIN_AFTER_MS = 150L
        /** The icon and motto stay at least this long, so they do not flash by. */
        private const val SPLASH_MIN_MS = 500L
        /** Once the circle is on show it turns at least this long. */
        private const val SPLASH_SPIN_MIN_MS = 250L
        /** Whatever happens to the scan, the cover goes after this long. */
        private const val SPLASH_LIMIT_MS = 8_000L
        private const val EXTRA_DEMO = "auralis.demo"
    }

    /**
     * Every page is laid out by hand for a phone of at least 360 x 560 dp. A smaller phone, or one set to a
     * large display size or font, would cut the pages off, so such a phone gets a slightly smaller dp.
     * A phone that is big enough is left exactly as it was. See [UiScale].
     */
    override fun attachBaseContext(base: Context) = super.attachBaseContext(UiScale.fit(base))

    internal val prefs by lazy { Prefs(this) }
    internal val playlists by lazy { PlaylistStore(this) }
    internal var service: PlaybackService? = null
        private set
    internal lateinit var sheets: Sheets
        private set

    private lateinit var root: FrameLayout
    private lateinit var shell: LinearLayout
    private lateinit var content: PageSwipe
    private lateinit var navigation: LinearLayout
    private lateinit var mini: MiniPlayer
    private lateinit var previewBar: PreviewBar
    /** The 30 second previews of the online Music page. */
    internal val preview: PreviewPlayer by lazy {
        PreviewPlayer(this, { previewChanged() }, { toast("That preview could not be played") })
    }
    private lateinit var nowPlaying: NowPlaying
    private lateinit var snack: TextView
    /** The icon, the motto and the turning circle that cover the app while it opens; null once they are gone. */
    private var splash: SplashViews? = null
    private var splashStart = 0L
    private var splashSpinAt = 0L
    private var splashEnding = false
    private var themeInUse = 0

    private var tab = TAB_HOME
    private val tabScreens = arrayOfNulls<Screen>(4)
    private val navIcons = ArrayList<ImageView>()
    private val navLabels = ArrayList<TextView>()
    /** Pages that are fading out; each one is taken off the screen when it is gone. */
    private val leaving = ArrayList<View>()
    private val stack = ArrayList<Screen>()
    /**
     * The albums, artists, folders and playlists left open while another tab is on show, the one on top last.
     * Library goes back to them; empty once they have been closed.
     */
    private var kept: List<DetailScreen> = emptyList()
    private val pending = ArrayList<(PlaybackService) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var bound = false
    private var resumed = false
    private var topInset = 0
    private var bottomInset = 0
    private var pendingDelete: List<Uri> = emptyList()
    private var retryDelete = false
    private var pendingLyrics: Triple<Uri, String, String>? = null
    private var askedAudio = false
    private var demo: String? = null
    private var immersive = false
    private var lastInsets: WindowInsets? = null
    private lateinit var divider: View
    internal lateinit var ads: Ads
    internal lateinit var premium: Premium
    private var keyboardOpen = false

    private val listener: () -> Unit = { playbackChanged() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val connected = (binder as? PlaybackService.LocalBinder)?.service() ?: return
            service = connected
            connected.addListener(listener)
            if (pending.isEmpty()) connected.restoreSession()
            else pending.toList().also { pending.clear() }.forEach { it(connected) }
            current()?.refresh()
            playbackChanged()
            runDemo()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!resumed) return
            mini.tick()
            previewBar.tick()
            nowPlaying.tick()
            (current() as? HomeScreen)?.tick()
            syncVolume()
            main.postDelayed(this, 200L)
        }
    }

    private var scanPending = false
    private val autoScan = Runnable {
        scanPending = false
        if (hasAudioPermission()) rescan(false)
    }

    /** While the app is open, looks for new song files that Android has not been told about. */
    private var freshLook = true
    private val finder = object : Runnable {
        override fun run() {
            if (!resumed) return
            if (hasAudioPermission()) {
                SongFinder.look(this@MainActivity, freshLook)
                freshLook = false
            }
            main.postDelayed(this, 15_000L)
        }
    }
    private val mediaObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            // Not pushed back by later changes, so a long run of copies cannot keep the list from updating.
            if (scanPending) return
            scanPending = true
            main.postDelayed(autoScan, 1_500L)
        }
    }

    /** Titles and artists read from untagged songs arrive after the scan; the screens are drawn again with them. */
    private val metaListener = object : MetaListener {
        override fun onMetadataChanged() {
            if (isDestroyed) return
            listsChanged()
            mini.update()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Theme.init(this)
        themeInUse = Theme.resolved(this)
        setTheme(when (themeInUse) {
            Theme.LIGHT -> R.style.AppTheme_Light
            Theme.BLACK -> R.style.AppTheme_Black
            else -> R.style.AppTheme
        })
        super.onCreate(savedInstanceState)
        Artwork.prepare(this)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
        EffectsPass.swipedAway = false
        buildWindow()
        val serviceIntent = Intent(this, PlaybackService::class.java)
        runCatching { startService(serviceIntent) }
        bound = bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)
        runCatching { contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, mediaObserver) }
        MetaEngine.addListener(metaListener)
        LyricsStore.onChanged = {
            if (!isDestroyed) {
                current()?.lyricsFound()
                nowPlaying.lyricsArrived()
            }
        }
        GameQueue.onFinished = { made, failed ->
            if (!isDestroyed) toast(when {
                made > 0 && failed == 0 -> if (made == 1) "Game level ready in Songs with game" else "$made game levels ready in Songs with game"
                made > 0 -> "$made game levels ready, $failed could not be made"
                else -> "That song could not be made into a game level"
            })
        }

        // The very first run begins on Home; every fresh start after it opens the library.
        val returning = prefs.welcomed
        if (hasAudioPermission()) prefs.welcomed = true
        tab = savedInstanceState?.getInt(STATE_TAB) ?: if (returning) TAB_LIBRARY else TAB_HOME
        kept = savedInstanceState?.getStringArrayList(STATE_OPEN).orEmpty().mapNotNull { restoredPage(it) }
        // Closing a restored page lands on the part of the library it belongs to.
        kept.firstOrNull()?.let { (screenFor(TAB_LIBRARY) as LibraryScreen).showTab(sectionOf(it)) }
        selectTab(tab)
        if (savedInstanceState?.getBoolean(STATE_SETTINGS) == true) openSettings()
        if (savedInstanceState == null) handleIntent(intent)
        val firstVisit = !prefs.welcomed && !hasAudioPermission()
        if (savedInstanceState == null) showSplash(firstVisit)
        if (hasAudioPermission()) rescan(false)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
    }

    private fun buildWindow() {
        root = FrameLayout(this).apply {
            background = Art.backdrop(context, 0x66000000) ?: android.graphics.drawable.ColorDrawable(Theme.c.bg)
            // Somewhere for the focus to go when typing is over, see stopTyping().
            isFocusableInTouchMode = true
        }
        content = PageSwipe(this).apply {
            canSwipe = { swipeAllowed() }
            onSwipe = { step -> swipeTab(step) }
            onDrag = { dx -> (tabScreens[TAB_LIBRARY] as? LibraryScreen)?.dragPill(dx) }
            onSettle = { (tabScreens[TAB_LIBRARY] as? LibraryScreen)?.settlePill() }
        }
        mini = MiniPlayer(this)
        previewBar = PreviewBar(this)
        premium = Premium(this) {
            ads.update()
            service?.refreshEffects()
            val screen = current()
            if (screen is GamePlayScreen) screen.premiumChanged() else screen?.refresh()
        }
        ads = Ads(this)
        navigation = row {
            gravity = Gravity.TOP
            setBackgroundColor(Theme.c.surface)
        }
        shell = column {
            add(content, MATCH, 0, 1f)
            add(ads.view, MATCH, WRAP, top = 4, bottom = 4)
            add(previewBar.view, MATCH, WRAP, left = 10, right = 10, top = 4)
            add(mini.view, MATCH, WRAP, left = 10, right = 10, top = 4, bottom = 8)
            divider = View(context).apply { setBackgroundColor(Theme.c.line) }
            add(divider, MATCH, dp(1))
            add(navigation)
        }
        root.addView(shell, FrameLayout.LayoutParams(MATCH, MATCH))
        nowPlaying = NowPlaying(this)
        root.addView(nowPlaying.view, FrameLayout.LayoutParams(MATCH, MATCH))
        val sheetHost = FrameLayout(this)
        root.addView(sheetHost, FrameLayout.LayoutParams(MATCH, MATCH))
        sheets = Sheets(this, sheetHost)
        snack = text("", 13.5f, Theme.c.bg, 700, 2).apply {
            gravity = Gravity.CENTER
            background = box(Theme.c.text, 22)
            setPadding(dp(20), dp(13), dp(20), dp(13))
            elevation = dpf(12f)
            visibility = View.GONE
        }
        root.addView(snack, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(dp(24), 0, dp(24), dp(150))
        })
        setContentView(root)
        styleSystemBars()
        root.setOnApplyWindowInsetsListener { _, insets ->
            readInsets(insets)
            insets
        }
        // After recreate() the window is kept, so the new views are already on screen and are not sent the
        // insets unless they ask.
        root.requestApplyInsets()
        buildNavigation()
        ads.start()
        premium.connect()
    }

    /**
     * The banner is for the listener's own music only: not over typing, the game, the full player or Discover.
     * It also stays away for the first [UseDays.BANNER_FREE_DAYS] days of use.
     */
    private fun updateAds(screen: Screen? = current()) {
        if (!::ads.isInitialized || !::nowPlaying.isInitialized) return
        ads.show(UseDays.bannerDue(prefs.useDays) && resumed && !immersive && !keyboardOpen && !nowPlaying.isOpen &&
            (screen is HomeScreen || screen is LibraryScreen || screen is DetailScreen))
    }

    @Suppress("DEPRECATION")
    private fun styleSystemBars(forceDark: Boolean = false) {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val light = Theme.c.light && !forceDark
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        } else {
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (light) {
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                if (Build.VERSION.SDK_INT >= 27) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                else window.navigationBarColor = Color.BLACK
            }
            window.decorView.systemUiVisibility = flags
        }
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }

    @Suppress("DEPRECATION")
    private fun readInsets(insets: WindowInsets) {
        lastInsets = insets
        val top: Int
        val bottom: Int
        val keyboard: Int
        val left: Int
        val right: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            top = bars.top
            bottom = bars.bottom
            left = bars.left
            right = bars.right
            keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom.let { if (it > bottom + dp(80)) it else 0 }
        } else {
            top = insets.systemWindowInsetTop
            val low = insets.systemWindowInsetBottom
            val open = low > dp(180)
            bottom = if (open) insets.stableInsetBottom else low
            keyboard = if (open) low else 0
            left = insets.systemWindowInsetLeft
            right = insets.systemWindowInsetRight
        }
        topInset = top
        bottomInset = bottom
        keyboardOpen = keyboard > 0
        updateAds()
        shell.setPadding(left, 0, right, keyboard)
        content.setPadding(0, if (immersive) 0 else top, 0, 0)
        navigation.setPadding(0, dp(6), 0, dp(6) + if (keyboard > 0) 0 else bottom)
        showBars()
        sheets.topInset = top
        sheets.bottomInset = if (keyboard > 0) keyboard else bottom
        nowPlaying.insets(top, bottom)
        (snack.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(150) + maxOf(bottom, keyboard)
    }

    /** The tab bar and mini player make way for the keyboard and for a game. */
    private fun showBars() {
        val hide = keyboardOpen || immersive
        navigation.visibility = if (hide) View.GONE else View.VISIBLE
        mini.suppress(hide)
    }

    private fun chosenIcon() = if (Theme.tape) METAL_INK else if (Theme.aurum) Theme.c.onAccent else Color.WHITE

    private fun buildNavigation() {
        navigation.removeAllViews()
        navIcons.clear()
        navLabels.clear()
        val items = listOf(R.drawable.ic_home to "Home", R.drawable.ic_library to "Library",
            R.drawable.ic_equalizer to "Sound", R.drawable.ic_discover to "Discover")
        items.forEachIndexed { i, (iconRes, name) ->
            val chosen = i == tab
            val image: ImageView = icon(iconRes, if (chosen) chosenIcon() else pillInk(Theme.c.muted)).apply {
                // In Cassette the whole tab is one block, so the mark has no plate of its own.
                if (!Theme.tape) {
                    if (chosen) background = accentFill(16)
                    setPadding(dp(18), dp(5), dp(18), dp(5))
                }
            }
            val label = text(name, 11.5f, pillInk(if (chosen) Theme.c.text else Theme.c.muted), if (chosen) 780 else 600, 1)
                .apply { gravity = Gravity.CENTER }
            navIcons.add(image)
            navLabels.add(label)
            navigation.add(column {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(if (Theme.tape) 7 else 3), 0, dp(if (Theme.tape) 11 else 3))
                add(image, dp(60), dp(if (Theme.tape) 22 else 32))
                add(label, MATCH, WRAP, top = if (Theme.tape) 4 else 5)
                contentDescription = name
                val block = if (Theme.tape) MetalBlock(context, if (chosen) METAL_COPPER else METAL_STEEL) else null
                pressable(block, 18) { selectTab(i) }
            }, 0, WRAP, 1f, left = if (!Theme.tape) 0 else if (i == 0) 8 else 3,
                right = if (!Theme.tape) 0 else if (i == items.lastIndex) 8 else 3)
        }
    }

    /** Marks the chosen tab without rebuilding the bar, so the tap's ripple is not cut off. */
    private fun styleNavigation() {
        if (navIcons.size != 4 || navLabels.size != 4) {
            buildNavigation()
            return
        }
        navIcons.forEachIndexed { i, image ->
            val chosen = i == tab
            image.tint(if (chosen) chosenIcon() else pillInk(Theme.c.muted))
            image.background = if (chosen && !Theme.tape) accentFill(16) else null
            (image.parent as View).metalBlock()?.metal = if (chosen) METAL_COPPER else METAL_STEEL
        }
        navLabels.forEachIndexed { i, label ->
            val chosen = i == tab
            label.setTextColor(pillInk(if (chosen) Theme.c.text else Theme.c.muted))
            label.typeface = Theme.font(if (chosen) 780 else 600)
        }
    }

    // Pages ------------------------------------------------------------------

    private fun screenFor(index: Int): Screen = tabScreens[index] ?: when (index) {
        TAB_LIBRARY -> LibraryScreen(this)
        TAB_DISCOVER -> MusicScreen(this, isTab = true)
        TAB_SOUND -> SoundScreen(this)
        else -> HomeScreen(this)
    }.also { tabScreens[index] = it }

    private fun current(): Screen? = stack.lastOrNull() ?: tabScreens[tab]

    private fun dropLeaving(view: View) {
        if (!leaving.remove(view)) return
        view.animate().cancel()
        content.removeView(view)
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
    }

    /**
     * Shows a page. The page that was on show stays until the new one has faded in over it, so the window is
     * never empty for a frame (that gap was the blink when changing tabs or opening a page).
     */
    private fun present(screen: Screen, animate: Boolean) {
        sheets.hideKeyboard(content)
        val view = screen.view
        updateAds(screen)
        if (view.parent === content && view !in leaving) {
            screen.refresh()
            return
        }
        val outgoing = ArrayList<View>()
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child !== view && child !in leaving) outgoing.add(child)
        }
        for (old in leaving.toList()) if (old !== view) dropLeaving(old)
        val from: Float
        if (view.parent === content) {
            // Back to a page that was still fading out from a moment ago.
            view.animate().cancel()
            leaving.remove(view)
            from = view.alpha
        } else {
            content.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
            from = 0f
        }
        screen.arrived()
        screen.refresh()
        if (!animate || outgoing.isEmpty()) {
            view.animate().cancel()
            view.alpha = 1f
            view.translationY = 0f
            outgoing.forEach { content.removeView(it) }
            return
        }
        view.alpha = from
        view.translationY = dpf(10f) * (1f - from)
        view.animate().alpha(1f).translationY(0f).setStartDelay(30).setDuration(190)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        for (old in outgoing) {
            leaving.add(old)
            old.animate().cancel()
            old.animate().alpha(0f).translationY(0f).setStartDelay(0).setDuration(130)
                .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction { dropLeaving(old) }.start()
        }
    }

    internal fun selectTab(index: Int) {
        val from = tab
        // Leaving a tab keeps the pages open on it. Tapping Library while inside the library closes them.
        val open = stack.filterIsInstance<DetailScreen>()
        if (from == TAB_LIBRARY && index == TAB_LIBRARY) {
            if (stack.isNotEmpty()) kept = emptyList()
        } else if (index != from) {
            if (open.isNotEmpty()) kept = open
            else if (from == TAB_LIBRARY) kept = emptyList()
        }
        tab = index
        stack.clear()
        styleNavigation()
        val screen = screenFor(index)
        // Coming to Sound while a song is loaded opens the Effects page, not whichever page was left open.
        if (index == TAB_SOUND && from != TAB_SOUND && service?.currentEntry() != null) {
            (screen as? SoundScreen)?.showTab(SOUND_EFFECTS)
        }
        if (index == TAB_LIBRARY && kept.isNotEmpty()) {
            stack.addAll(kept)
            kept = emptyList()
            val top = stack.last() as DetailScreen
            top.showPlayingSong()
            present(top, true)
            return
        }
        // With nothing left open, the library opens on Songs, whatever was showing when it was left.
        (screen as? LibraryScreen)?.showTab(LibraryScreen.SONGS)
        present(screen, true)
    }

    /** Only the Library itself is swiped, from one of its pills to the next. */
    private fun swipeAllowed(): Boolean {
        if (immersive || splash != null || stack.isNotEmpty() || tab != TAB_LIBRARY) return false
        return (tabScreens[TAB_LIBRARY] as? LibraryScreen)?.canSwipePills == true
    }

    private fun swipeTab(step: Int) {
        (tabScreens[TAB_LIBRARY] as? LibraryScreen)?.swipePill(step)
    }

    /** Opens Sound on its Effects page, whichever page it was left on. */
    internal fun openEffects() {
        (screenFor(TAB_SOUND) as? SoundScreen)?.showTab(SOUND_EFFECTS)
        selectTab(TAB_SOUND)
    }

    internal fun push(screen: Screen) {
        stack.add(screen)
        present(screen, true)
    }

    internal fun pop() {
        if (stack.isEmpty()) return
        val closed = stack.removeAt(stack.lastIndex)
        // Closing the last open page leaves nothing for Library to go back to.
        if (closed is DetailScreen && stack.none { it is DetailScreen }) kept = emptyList()
        present(stack.lastOrNull() ?: screenFor(tab), true)
    }

    internal fun openGroup(group: TrackGroup, kind: GroupKind) = push(DetailScreen(this, DetailSource.Group(kind, group.key)))
    internal fun openSmartList(list: SmartList) = push(DetailScreen(this, DetailSource.Smart(list)))
    internal fun openPlaylist(name: String) = push(DetailScreen(this, DetailSource.Playlist(name)))
    internal fun openSettings() = push(SettingsScreen(this))
    internal fun openMusic(query: String = "") = push(MusicScreen(this, query))
    internal fun openOnlineArtist(id: Long, name: String) {
        sheets.closeAll()
        push(OnlineArtistScreen(this, id, name))
    }

    private fun previewChanged() {
        previewBar.update()
        current()?.previewChanged()
    }

    internal fun openLibrary(section: Int) {
        // Asking for one part of the library by name goes there, not back into an open page.
        stack.clear()
        kept = emptyList()
        selectTab(TAB_LIBRARY)
        (tabScreens[TAB_LIBRARY] as? LibraryScreen)?.showTab(section)
    }

    internal fun openLibrarySearch() {
        stack.clear()
        kept = emptyList()
        selectTab(TAB_LIBRARY)
        (tabScreens[TAB_LIBRARY] as? LibraryScreen)?.openSearch()
    }

    /**
     * Puts the keyboard away and takes the focus off the search box. A box that keeps the focus gets its
     * keyboard back when the app is reopened, even with the player on top of it.
     */
    internal fun stopTyping() {
        sheets.hideKeyboard(content)
        if (currentFocus is android.widget.EditText) root.requestFocus()
    }

    internal fun openNowPlaying() {
        stopTyping()
        nowPlaying.open()
        applyScreenOn()
    }

    internal fun insetTop() = topInset
    internal fun insetBottom() = bottomInset

    internal fun openGameFolder() = push(GameFolderScreen(this))

    /** Lands on "Songs with game" from wherever the listener is, the full player or a menu included. */
    internal fun showGameSongs() {
        sheets.closeAll()
        if (nowPlaying.isOpen) nowPlaying.close()
        if (stack.lastOrNull() !is GameFolderScreen) openGameFolder()
    }
    internal fun openGame(track: MusicTrack, chart: GameChart) = push(GamePlayScreen(this, track, chart))

    /** Leaves the game and lands on "Songs with game". */
    internal fun backToGameSongs() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
        val top = stack.lastOrNull()
        if (top is GameFolderScreen) present(top, true)
        else push(GameFolderScreen(this))
    }

    /** Hides the tab bar and mini player, darkens the bars and keeps the screen on while a game is shown. */
    internal fun setGameMode(on: Boolean) {
        if (immersive == on) return
        immersive = on
        divider.visibility = if (on) View.GONE else View.VISIBLE
        root.background = if (on) android.graphics.drawable.ColorDrawable(Color.BLACK)
            else Art.backdrop(this, 0x66000000) ?: android.graphics.drawable.ColorDrawable(Theme.c.bg)
        styleSystemBars(on)
        showBars()  // not left to the insets, which may not have arrived
        lastInsets?.let { readInsets(it) }
        applyScreenOn()
    }

    internal fun closePlayer() = nowPlaying.close()
    internal fun nowPlayingClosed() {
        applyScreenOn()
        current()?.arrived()
    }

    private fun applyScreenOn() {
        updateAds()
        if (immersive || (prefs.keepScreenOn && nowPlaying.isOpen)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Redraws the whole app after the theme or colour changed. */
    internal fun restyle() {
        recreate()
    }

    /**
     * The cover shown while the app opens: the icon with the motto under it. The very first run is short: the
     * icon, then the permission is asked. Later runs add a turning circle just before the songs show up.
     */
    private fun showSplash(firstVisit: Boolean) {
        if (splash != null) return
        val views = splashViews()
        splash = views
        // The cover is dark whatever the theme, so the status and navigation icons are light while it shows.
        styleSystemBars(true)
        splashEnding = false
        splashStart = SystemClock.uptimeMillis()
        splashSpinAt = 0L
        root.addView(views.root, FrameLayout.LayoutParams(MATCH, MATCH))
        when {
            firstVisit -> main.postDelayed({
                if (splash != null) {
                    prefs.welcomed = true
                    requestAudioPermission()
                }
            }, SPLASH_FIRST_MS)
            hasAudioPermission() -> main.postDelayed({ splashSpin() }, SPLASH_SPIN_AFTER_MS)
            else -> finishSplash()
        }
    }

    /** Shows the turning circle on the cover: the songs are being read. */
    private fun splashSpin() {
        val views = splash ?: return
        if (splashSpinAt != 0L) return
        splashSpinAt = SystemClock.uptimeMillis()
        views.loader.animate().alpha(1f).setDuration(200L).start()
        main.postDelayed({ finishSplash(true) }, SPLASH_LIMIT_MS)
    }

    /** Takes the cover away once it has been on show long enough (at once when [force] is set). */
    private fun finishSplash(force: Boolean = false) {
        val views = splash ?: return
        if (splashEnding) return
        splashEnding = true
        val now = SystemClock.uptimeMillis()
        val earliest = if (force) now else maxOf(splashStart + SPLASH_MIN_MS,
            if (splashSpinAt == 0L) 0L else splashSpinAt + SPLASH_SPIN_MIN_MS)
        main.postDelayed({
            styleSystemBars(immersive)
            // The cover lifts away: it fades while growing a little, as if the mark moves toward the listener.
            views.root.animate().alpha(0f).scaleX(1.04f).scaleY(1.04f).setDuration(300L)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).withEndAction {
                    root.removeView(views.root)
                    if (splash === views) splash = null
                }.start()
        }, (earliest - now).coerceAtLeast(0L))
    }

    // Playback ----------------------------------------------------------------

    internal fun withService(action: (PlaybackService) -> Unit) {
        val connected = service
        if (connected != null) action(connected) else pending.add(action)
    }

    internal fun currentUri(): Uri? = service?.currentEntry()?.uri
    internal fun isPlaying(): Boolean = service?.isPlaying() == true
    internal fun nowPlayingOpen(): Boolean = ::nowPlaying.isInitialized && nowPlaying.isOpen

    internal fun togglePlayback() = withService {
        when {
            it.isPlaying() -> it.pausePlayback()
            it.queueSize() == 0 -> if (!it.restoreSession(true)) it.shuffleAll(Library.data.tracks)
            else -> it.resumePlayback()
        }
    }

    private var lyricsAsked: Uri? = null

    internal fun playbackChanged() {
        val playing = currentUri()
        if (playing != null && playing != lyricsAsked) {
            lyricsAsked = playing
            LyricsEngine.request(this, playing)
        }
        mini.update()
        nowPlaying.update()
        current()?.playbackChanged()
    }

    /** Playlists, favourites, history or the library changed. */
    internal fun listsChanged() {
        current()?.refresh()
        nowPlaying.update()
    }

    internal fun selectionChanged() {
        current()?.selectionChanged()
    }

    internal fun lyricsChanged() = nowPlaying.reloadLyrics()

    /** Asks the online services again, even where an earlier search found nothing. */
    internal fun lyricsSearchOnline() {
        openNowPlaying()
        nowPlaying.searchLyrics()
    }

    // Library ---------------------------------------------------------------

    private fun audioPermission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

    internal fun hasAudioPermission() = checkSelfPermission(audioPermission()) == PackageManager.PERMISSION_GRANTED

    internal fun requestAudioPermission() {
        if (hasAudioPermission()) {
            rescan(false)
            return
        }
        if (askedAudio && !shouldShowRequestPermissionRationale(audioPermission())) {
            sheets.confirm("Music access is off", "Open the app settings, choose Permissions and allow Music and audio.",
                "Open settings") {
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
            return
        }
        askedAudio = true
        requestPermissions(arrayOf(audioPermission()), REQUEST_AUDIO_PERMISSION)
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATION_PERMISSION)
        }
    }

    internal fun rescan(byListener: Boolean) {
        if (!hasAudioPermission()) {
            if (byListener) requestAudioPermission()
            return
        }
        if (byListener) SongFinder.look(this, true, byHand = true)
        val first = !Library.scanned
        Library.refresh(this) { changed ->
            if (isDestroyed) return@refresh
            finishSplash()
            if (changed || first) {
                if (byListener) Artwork.forget()
                listsChanged()
                mini.update()
            }
            if (byListener) toast("${songCount(Library.data.tracks.size)} in your library")
            runDemo()
        }
    }

    /** The pull-down scan: looks for new files first, then reads the library. [done] gets the number of new songs. */
    internal fun pullScan(done: (Int) -> Unit) {
        val before = Library.data.tracks.mapTo(HashSet()) { it.id }
        var read = false
        val reload = Runnable {
            if (read || isDestroyed) return@Runnable
            read = true
            Library.refresh(this) { changed ->
                if (isDestroyed) return@refresh
                if (changed) {
                    listsChanged()
                    mini.update()
                }
                done(Library.data.tracks.count { it.id !in before })
            }
        }
        SongFinder.look(this, true, byHand = true) { main.post(reload) }
        main.postDelayed(reload, 8_000L)  // a very long system scan finishes in the background
    }

    internal fun openFile() = pickDocument("audio/*", REQUEST_OPEN)

    internal fun importLyrics(uri: Uri, title: String, artist: String) {
        pendingLyrics = Triple(uri, title, artist)
        pickDocument("*/*", REQUEST_LYRICS)
    }

    internal fun startDeletion(sender: android.content.IntentSender, uris: List<Uri>, retry: Boolean) {
        pendingDelete = uris
        retryDelete = retry
        startIntentSenderForResult(sender, REQUEST_DELETE, null, 0, 0, 0)
    }

    internal fun requestDeletePermission(uris: List<Uri>) {
        pendingDelete = uris
        requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_DELETE_PERMISSION)
    }

    internal fun versionName(): String = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }
        .getOrNull() ?: ""

    /** Set while the volume sheet is open, so that it follows the volume wherever it is changed. */
    internal var volumeListener: ((Int) -> Unit)? = null
    private var volumeShown = -1

    /** Shows the new volume wherever it is on screen. */
    internal fun volumeChanged() {
        val now = volumePercent()
        volumeShown = now
        if (::nowPlaying.isInitialized) nowPlaying.updateVolume()
        volumeListener?.invoke(now)
    }

    /**
     * The volume can change from anywhere: the phone's buttons or its volume panel, another app, the boost. Every tick
     * looks at the real volume, so the volume button on the playback page and the volume sheet always show what is
     * playing. The boost is also taken off here when the phone volume is below full, in case that change was not
     * announced.
     */
    private fun syncVolume() {
        service?.dropBoostBelowFullVolume()
        if (volumePercent() != volumeShown) volumeChanged()
    }

    private var volumeKeyUsed = false

    // The phone's volume buttons carry on past 100% into the boost (see VolumeScale).
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            volumeKeyUsed = volumeKey(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            main.postDelayed({ volumeChanged() }, 120L)
            if (volumeKeyUsed) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && volumeKeyUsed) {
            volumeKeyUsed = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    internal fun toast(message: String) {
        snack.text = message
        snack.animate().cancel()
        snack.visibility = View.VISIBLE
        snack.alpha = 1f
        main.removeCallbacks(hideSnack)
        main.postDelayed(hideSnack, 2_000L)
    }

    private val hideSnack = Runnable {
        snack.animate().alpha(0f).setDuration(220).withEndAction { snack.visibility = View.GONE }.start()
    }

    // System callbacks ----------------------------------------------------------

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQUEST_AUDIO_PERMISSION -> {
                if (granted) {
                    splashSpin()
                    rescan(false)
                    askNotificationPermission()
                } else finishSplash()
                listsChanged()
            }
            REQUEST_DELETE_PERMISSION -> if (granted) removeFiles(pendingDelete) else toast("Delete was not allowed")
        }
    }

    @Deprecated("Plain activity results keep the app free of extra libraries")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_DELETE -> if (retryDelete) removeFiles(pendingDelete) else deleted(pendingDelete)
            REQUEST_OPEN -> data?.data?.let { uri ->
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                playFile(uri)
            }
            REQUEST_LYRICS_FOLDER -> data?.data?.let { uri ->
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                prefs.lyricsFolders = prefs.lyricsFolders + uri.toString()
                LyricsEngine.kick(this, again = true)
                lyricsChanged()
                current()?.refresh()
            }
            REQUEST_LYRICS -> {
                val uri = data?.data ?: return
                val song = pendingLyrics ?: return
                val words = runCatching { readText(uri, 200_000) }.getOrNull()
                if (words != null && LyricsStore.save(this, song.first, song.second, song.third, words)) {
                    lyricsChanged()
                } else toast("That file has no readable lyrics")
            }
        }
    }

    /** Reads a text file in whatever encoding it was saved in, or null when it is too large. */
    private fun readText(uri: Uri, limit: Int): String? = contentResolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() <= limit * 4) {
            val n = input.read(buffer)
            if (n < 0) return@use LyricsText.decode(out.toByteArray()).take(limit)
            out.write(buffer, 0, n)
        }
        null
    }

    private fun playFile(uri: Uri) = withService {
        it.load(uri)
        main.post { openNowPlaying() }
    }

    private fun handleIntent(incoming: Intent?) {
        if (incoming == null) return
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            incoming.getStringExtra(EXTRA_DEMO)?.let { demo = it }
        }
        if (incoming.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: return
        incoming.action = null
        playFile(uri)
    }

    /** Debug builds only: opens a given page, so automated screenshots can reach every screen. */
    private fun runDemo() {
        val wanted = demo ?: return
        val connected = service ?: return
        if (!Library.scanned) return
        demo = null
        main.postDelayed({
            val parts = wanted.split(':')
            val argument = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val songs = Library.data.tracks
            when (parts[0]) {
                "home" -> selectTab(TAB_HOME)
                "library" -> openLibrary(argument)
                "discover", "music" -> selectTab(TAB_DISCOVER)
                "librarysearch" -> openLibrarySearch()
                "sound" -> { selectTab(TAB_SOUND); (tabScreens[TAB_SOUND] as? SoundScreen)?.showTab(argument) }
                "settings" -> { selectTab(TAB_HOME); openSettings() }
                "musicfind" -> { selectTab(TAB_DISCOVER); openMusic(parts.getOrNull(1).orEmpty()) }
                "artist" -> { selectTab(TAB_DISCOVER); openOnlineArtist(0L, parts.getOrNull(1).orEmpty()) }
                "album" -> Library.data.albums.getOrNull(argument)?.let { openGroup(it, GroupKind.ALBUM) }
                "play" -> { connected.playQueue(songs, argument, false); main.postDelayed({ openNowPlaying() }, 900L) }
                "queue" -> { connected.playQueue(songs, argument, false); main.postDelayed({ queueSheet() }, 900L) }
                "mini" -> { connected.playQueue(songs, argument, false); selectTab(TAB_HOME) }
                "menu" -> songs.getOrNull(argument)?.let { trackMenu(it) }
            }
        }, 600L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        runDemo()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        prefs.recordUse(java.time.LocalDate.now().toEpochDay())
        service?.refreshEffects()  // a new day of use may have ended the free days
        premium.restore()  // a subscription may have started, ended or been cancelled in Google Play meanwhile
        if (Theme.resolved(this) != themeInUse) {
            recreate()
            return
        }
        volumeShown = -1  // the first tick shows the volume as it is now, whatever changed while the app was away
        main.removeCallbacks(ticker)
        main.post(ticker)
        freshLook = true
        main.removeCallbacks(finder)
        main.postDelayed(finder, 2_500L)  // after the first screen is up
        // The media observer only lives as long as this activity. Songs added while it was gone (the music kept
        // playing, the process stayed alive, so the list still counted as scanned) are found here.
        if (hasAudioPermission() && !Library.scanning && Library.olderThan(5_000L)) rescan(false)
        current()?.refresh()
        playbackChanged()
        nowPlaying.startVisuals()
        updateAds()
    }

    override fun onPause() {
        resumed = false
        updateAds()
        main.removeCallbacks(ticker)
        main.removeCallbacks(finder)
        preview.stop()
        current()?.paused()
        nowPlaying.stopVisuals()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab)
        val open = stack.filterIsInstance<DetailScreen>().ifEmpty { kept }
        outState.putStringArrayList(STATE_OPEN, ArrayList(open.map { pageKey(it) }))
        outState.putBoolean(STATE_SETTINGS, stack.lastOrNull() is SettingsScreen)
    }

    override fun onDestroy() {
        MetaEngine.removeListener(metaListener)
        LyricsStore.onChanged = null
        GameQueue.onFinished = null
        preview.stop()
        ads.destroy()
        premium.destroy()
        runCatching { contentResolver.unregisterContentObserver(mediaObserver) }
        main.removeCallbacksAndMessages(null)
        service?.removeListener(listener)
        service = null
        if (bound) runCatching { unbindService(connection) }
        super.onDestroy()
    }

    private fun pageKey(screen: DetailScreen): String = when (val s = screen.source) {
        is DetailSource.Playlist -> "P:" + s.name
        is DetailSource.Smart -> "S:" + s.list.name
        is DetailSource.Group -> "G:" + s.kind.name + ":" + s.key
    }

    private fun restoredPage(saved: String): DetailScreen? {
        val name = saved.substring(2)
        val source = when (saved.first()) {
            'S' -> SmartList.values().firstOrNull { it.name == name }?.let { DetailSource.Smart(it) }
            'G' -> GroupKind.values().firstOrNull { it.name == name.substringBefore(':') }
                ?.let { DetailSource.Group(it, name.substringAfter(':')) }
            else -> name.takeIf { it in playlists.playlists() }?.let { DetailSource.Playlist(it) }
        }
        return source?.let { DetailScreen(this, it) }
    }

    private fun sectionOf(screen: DetailScreen): Int = when (val s = screen.source) {
        is DetailSource.Group -> when (s.kind) {
            GroupKind.ALBUM -> LibraryScreen.ALBUMS
            GroupKind.ARTIST -> LibraryScreen.ARTISTS
            GroupKind.FOLDER -> LibraryScreen.FOLDERS
        }
        else -> LibraryScreen.PLAYLISTS
    }

    /** Android 12 and older. Newer phones use the callback registered in onCreate. */
    @Deprecated("Replaced by OnBackInvokedCallback on Android 13 and newer")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() = handleBack()

    private fun handleBack() {
        when {
            sheets.closeTop() -> Unit
            splash != null -> moveTaskToBack(true)
            nowPlaying.back() -> Unit
            current()?.back() == true -> Unit
            stack.isNotEmpty() -> pop()
            // Back walks Sound or Discover -> Library -> Home, then leaves the app.
            tab == TAB_SOUND || tab == TAB_DISCOVER -> selectTab(TAB_LIBRARY)
            tab != TAB_HOME -> selectTab(TAB_HOME)
            else -> moveTaskToBack(true)
        }
    }
}
