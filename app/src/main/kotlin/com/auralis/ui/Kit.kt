package com.auralis

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// Auralis' own small design kit: colours, type and building blocks shared by every screen.

internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

internal class Palette(
    val light: Boolean, val bg: Int, val surface: Int, val raised: Int, val line: Int,
    val text: Int, val muted: Int, val accent: Int, val accent2: Int, val onAccent: Int
)

internal object Theme {
    const val LIGHT = 0
    const val DARK = 1
    const val BLACK = 2
    const val AUTO = 3
    val themeNames = arrayOf("Light", "Dark", "Black", "Match phone")
    val accentNames = arrayOf("Sunset", "Grape", "Ocean", "Tangerine", "Berry", "Forest")
    // Each colour has a partner for the gradients.
    private val accents = intArrayOf(0xFFF5356E.toInt(), 0xFF7650F6.toInt(), 0xFF1573F2.toInt(),
        0xFFF2620F.toInt(), 0xFFC32BD0.toInt(), 0xFF0A8F63.toInt())
    private val partners = intArrayOf(0xFF8B45F5.toInt(), 0xFFD83FC8.toInt(), 0xFF12B5CF.toInt(),
        0xFFF53B62.toInt(), 0xFF6D45E8.toInt(), 0xFF1397B8.toInt())

    val styleNames = arrayOf("Auralis", "Aurum", "Cassette", "Aurora")
    var aurum = false
        private set
    private val gold = Palette(false, 0xFF0E0B08.toInt(), 0xFF19140E.toInt(), 0xFF262017.toInt(), 0xFF6B5630.toInt(),
        0xFFF6EBD3.toInt(), 0xFFB3A383.toInt(), 0xFFE2B65C.toInt(), 0xFFA8742A.toInt(), 0xFF1A1206.toInt())
    var tape = false
        private set
    private val deck = Palette(true, 0xFFF1E7D3.toInt(), 0xFFFBF5E8.toInt(), 0xFFE8DABF.toInt(), 0xFF2B2622.toInt(),
        0xFF2B2622.toInt(), 0xFF6F6353.toInt(), 0xFFC93F17.toInt(), 0xFF1F7A74.toInt(), Color.WHITE)
    private val tapeIcons = mapOf(R.drawable.ic_play to R.drawable.ic_cs_play, R.drawable.ic_pause to R.drawable.ic_cs_pause, R.drawable.ic_next to R.drawable.ic_cs_next, R.drawable.ic_previous to R.drawable.ic_cs_previous, R.drawable.ic_home to R.drawable.ic_cs_home, R.drawable.ic_library to R.drawable.ic_cs_library, R.drawable.ic_search to R.drawable.ic_cs_search, R.drawable.ic_settings to R.drawable.ic_cs_settings, R.drawable.ic_heart to R.drawable.ic_cs_heart, R.drawable.ic_back to R.drawable.ic_cs_back)
    var aurora = false
        private set
    private val north = Palette(false, 0xFF060A1C.toInt(), 0x2EFFFFFF, 0x3DFFFFFF, 0x38FFFFFF,
        0xFFF2F6FF.toInt(), 0xFFAEB9DA.toInt(), 0xFF5CF2C4.toInt(), 0xFF9B7CFF.toInt(), 0xFF04121A.toInt())
    private val northIcons = mapOf(R.drawable.ic_play to R.drawable.ic_ar_play, R.drawable.ic_pause to R.drawable.ic_ar_pause, R.drawable.ic_next to R.drawable.ic_ar_next, R.drawable.ic_previous to R.drawable.ic_ar_previous, R.drawable.ic_home to R.drawable.ic_ar_home, R.drawable.ic_library to R.drawable.ic_ar_library, R.drawable.ic_search to R.drawable.ic_ar_search, R.drawable.ic_settings to R.drawable.ic_ar_settings, R.drawable.ic_heart to R.drawable.ic_ar_heart, R.drawable.ic_back to R.drawable.ic_ar_back)
    private val goldIcons = mapOf(
        R.drawable.ic_play to R.drawable.ic_au_play, R.drawable.ic_pause to R.drawable.ic_au_pause,
        R.drawable.ic_next to R.drawable.ic_au_next, R.drawable.ic_previous to R.drawable.ic_au_previous,
        R.drawable.ic_home to R.drawable.ic_au_home, R.drawable.ic_library to R.drawable.ic_au_library,
        R.drawable.ic_search to R.drawable.ic_au_search, R.drawable.ic_settings to R.drawable.ic_au_settings,
        R.drawable.ic_heart to R.drawable.ic_au_heart, R.drawable.ic_back to R.drawable.ic_au_back)
    fun icon(res: Int): Int = if (aurum) goldIcons[res] ?: res else if (tape) tapeIcons[res] ?: res else if (aurora) northIcons[res] ?: res else res

    var c = palette(LIGHT, 0)
        private set
    private var regularFace: Typeface? = null
    private var mediumFace: Typeface? = null
    private var boldFace: Typeface? = null

    fun swatch(index: Int): Int = accents[index.coerceIn(0, accents.lastIndex)]
    fun partner(index: Int): Int = partners[index.coerceIn(0, partners.lastIndex)]

    private fun palette(theme: Int, accent: Int): Palette {
        val i = accent.coerceIn(0, accents.lastIndex)
        // Dark themes use a lighter shade of the same colour so it stays easy to read.
        val a = accents[i]
        val bright = blend(a, Color.WHITE, 0.16f)
        return when (theme) {
            DARK -> Palette(false, 0xFF140F1F.toInt(), 0xFF1E182D.toInt(), 0xFF2A2240.toInt(), 0xFF362D50.toInt(),
                0xFFF8F5FF.toInt(), 0xFFAFA5C7.toInt(), bright, partners[i], Color.WHITE)
            BLACK -> Palette(false, Color.BLACK, 0xFF100D17.toInt(), 0xFF1B1726.toInt(), 0xFF2A2538.toInt(),
                0xFFF8F5FF.toInt(), 0xFFA49DB6.toInt(), bright, partners[i], Color.WHITE)
            else -> Palette(true, 0xFFFCFAFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFF2EDFA.toInt(), 0xFFE9E3F4.toInt(),
                0xFF1B1429.toInt(), 0xFF6E6684.toInt(), a, partners[i], Color.WHITE)
        }
    }

    /** The theme in use once "Match phone" has been resolved. */
    fun resolved(context: Context): Int {
        val chosen = Prefs(context).theme
        if (chosen != AUTO) return chosen
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return if (night == Configuration.UI_MODE_NIGHT_YES) DARK else LIGHT
    }

    fun init(context: Context) {
        aurum = Prefs(context).style == 1
        tape = Prefs(context).style == 2
        aurora = Prefs(context).style == 3
        c = if (aurora) north else if (tape) deck else if (aurum) gold else palette(resolved(context), Prefs(context).accent)
        if (regularFace == null) {
            regularFace = face(context, 470)
            mediumFace = face(context, 600)
            boldFace = face(context, 780)
        }
    }

    private fun face(context: Context, weight: Int): Typeface = runCatching {
        Typeface.Builder(context.assets, "fonts/jakarta.ttf").setFontVariationSettings("'wght' $weight").build()
    }.getOrNull() ?: Typeface.DEFAULT

    fun font(weight: Int): Typeface = when {
        tape && weight >= 700 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        aurum && weight >= 700 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        weight >= 700 -> boldFace
        weight >= 550 -> mediumFace
        else -> regularFace
    } ?: Typeface.DEFAULT
}

internal fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
internal fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density
internal fun View.dp(v: Int): Int = context.dp(v)
internal fun View.dpf(v: Float): Float = context.dpf(v)

internal fun alpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a shl 24)

internal fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
    (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

internal fun Context.box(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(if (Theme.aurum) (radiusDp / 3).coerceAtLeast(2) else if (Theme.tape) radiusDp.coerceAtMost(8) else if (Theme.aurora) radiusDp * 2 else radiusDp).toFloat()
    if (stroke != null) setStroke(dp(if (Theme.tape) 2 else 1), stroke)
}

internal fun Context.gradient(from: Int, to: Int, radiusDp: Int,
                              direction: GradientDrawable.Orientation = GradientDrawable.Orientation.TL_BR) =
    GradientDrawable(direction, intArrayOf(from, to)).apply {
        cornerRadius = dp(if (Theme.aurum) (radiusDp / 3).coerceAtLeast(2) else radiusDp).toFloat()
    }

/** Gives a view a touch ripple on top of an optional background. */
internal fun View.pressable(background: Drawable? = null, radiusDp: Int = 14, onClick: () -> Unit) {
    val mask = context.box(Color.WHITE, radiusDp)
    this.background = RippleDrawable(ColorStateList.valueOf(alpha(Theme.c.text, 34)), background, mask)
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}

internal fun Context.text(value: CharSequence, size: Float = 14f, color: Int = Theme.c.text, weight: Int = 400,
                          lines: Int = 0): TextView = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    typeface = Theme.font(weight)
    includeFontPadding = false
    setLineSpacing(0f, 1.12f)
    if (lines > 0) {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }
}

internal fun Context.column(build: LinearLayout.() -> Unit = {}) =
    LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; build() }

internal fun Context.row(build: LinearLayout.() -> Unit = {}) =
    LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; build() }

internal fun LinearLayout.add(view: View, width: Int = MATCH, height: Int = WRAP, weight: Float = 0f,
                              left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0): View {
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply {
        setMargins(dp(left), dp(top), dp(right), dp(bottom))
    })
    return view
}

/** A flexible gap inside a row or column. */
internal fun LinearLayout.space(weight: Float = 1f) = addView(View(context), LinearLayout.LayoutParams(
    if (orientation == LinearLayout.HORIZONTAL) 0 else 1, if (orientation == LinearLayout.HORIZONTAL) 1 else 0, weight))

internal fun Context.icon(res: Int, tint: Int = Theme.c.text): ImageView = ImageView(this).apply {
    setImageResource(Theme.icon(res))
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.FIT_CENTER
}

internal fun Context.iconButton(res: Int, description: String, tint: Int = Theme.c.text, size: Int = 44,
                                glyph: Int = 22, background: Int? = null, onClick: () -> Unit): ImageView =
    icon(res, tint).apply {
        contentDescription = description
        val pad = dp((size - glyph) / 2)
        setPadding(pad, pad, pad, pad)
        pressable(background?.let { box(it, size / 2) }, size / 2, onClick)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

internal fun ImageView.tint(color: Int) { imageTintList = ColorStateList.valueOf(color) }

internal fun Context.chip(label: String, selected: Boolean, onClick: () -> Unit): TextView =
    text(label, 13f, if (selected) Theme.c.onAccent else Theme.c.text, 600).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), 0, dp(16), 0)
        minHeight = dp(38)
        pressable(box(if (selected) Theme.c.accent else Theme.c.raised, 19), 19, onClick)
    }

/** A horizontally scrolling strip of chips or cards. */
internal fun Context.strip(padding: Int = 20, gap: Int = 8, views: List<View>): HorizontalScrollView {
    val inner = row { setPadding(dp(padding), 0, dp(padding), 0); gravity = Gravity.TOP }
    views.forEachIndexed { i, v ->
        val lp = v.layoutParams ?: LinearLayout.LayoutParams(WRAP, WRAP)
        inner.addView(v, LinearLayout.LayoutParams(lp.width, lp.height).apply { marginStart = if (i == 0) 0 else dp(gap) })
    }
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(inner)
    }
}

internal fun Context.pillButton(label: String, iconRes: Int?, filled: Boolean, onClick: () -> Unit): LinearLayout = row {
    gravity = Gravity.CENTER
    setPadding(dp(18), 0, dp(20), 0)
    minimumHeight = dp(48)
    val fg = if (filled) Theme.c.onAccent else Theme.c.text
    if (iconRes != null) add(icon(iconRes, fg), dp(18), dp(18), right = 9)
    add(text(label, 14f, fg, 700, 1), WRAP, WRAP)
    pressable(if (filled) accentFill(24) else box(Theme.c.raised, 24), 24, onClick)
}

internal fun Context.scroller(content: LinearLayout): ScrollView = ScrollView(this).apply {
    isVerticalScrollBarEnabled = false
    clipToPadding = false
    addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
}

internal fun Context.sectionTitle(title: String, action: String? = null, onAction: () -> Unit = {}): LinearLayout = row {
    setPadding(dp(20), dp(26), dp(12), dp(12))
    if (Theme.aurum) {
        add(text(title, 20f, Theme.c.accent, 760, 1), WRAP, WRAP)
        add(View(context).apply { setBackgroundColor(Theme.c.line) }, 0, dp(1), 1f, left = 14, right = 6)
    } else add(text(title, 19f, Theme.c.text, 760, 1), 0, WRAP, 1f)
    if (action != null) add(text(action, 13f, Theme.c.accent, 700).apply {
        setPadding(dp(10), dp(6), dp(8), dp(6))
        pressable(null, 10, onAction)
    }, WRAP, WRAP)
}

/** [iconRes] may be null for a plain empty state: just the words, with no symbol above them. */
internal fun Context.emptyState(iconRes: Int?, title: String, detail: String, action: String? = null,
                                onAction: () -> Unit = {}): LinearLayout = column {
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(dp(36), dp(if (iconRes != null) 56 else 32), dp(36), dp(40))
    if (iconRes != null) add(icon(iconRes, Theme.c.accent).apply {
        background = box(alpha(Theme.c.accent, 30), 36)
        setPadding(dp(20), dp(20), dp(20), dp(20))
    }, dp(72), dp(72))
    add(text(title, 18f, Theme.c.text, 760).apply { gravity = Gravity.CENTER }, top = if (iconRes != null) 20 else 0)
    if (detail.isNotEmpty()) add(text(detail, 14f, Theme.c.muted).apply { gravity = Gravity.CENTER }, top = 8)
    if (action != null) add(pillButton(action, null, true, onAction), WRAP, WRAP, top = 22)
}

internal fun Context.accentFill(radiusDp: Int): GradientDrawable =
    gradient(Theme.c.accent, blend(Theme.c.accent, Theme.c.accent2, 0.7f), radiusDp,
        GradientDrawable.Orientation.LEFT_RIGHT)
