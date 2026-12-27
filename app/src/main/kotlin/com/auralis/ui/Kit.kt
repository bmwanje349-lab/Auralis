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
    private val gold = Palette(false, 0xFF100A06.toInt(), 0xFF22170E.toInt(), 0xFF332314.toInt(), 0xFF4A361F.toInt(),
        0xFFEBDFC6.toInt(), 0xFFB9A88B.toInt(), 0xFFDDB366.toInt(), 0xFFB07C32.toInt(), 0xFF2A1B06.toInt())
    var tape = false
        private set
    private val deck = Palette(false, 0xFF161719.toInt(), 0xFF222428.toInt(), 0xFF303338.toInt(), 0xFF3D4046.toInt(),
        0xFFF3EDE0.toInt(), 0xFFA9A59C.toInt(), 0xFFEE9440.toInt(), 0xFFC4552B.toInt(), 0xFF1B1D20.toInt())
    var aurora = false
        private set
    private val north = Palette(false, 0xFF04101C.toInt(), 0xFF0F1E31.toInt(), 0xFF1A2C45.toInt(), 0xFF263A57.toInt(),
        0xFFF1F7FF.toInt(), 0xFFA3B4CF.toInt(), 0xFF63EBC0.toInt(), 0xFF6F8CFF.toInt(), 0xFF052019.toInt())
    val painted: Boolean get() = aurum || tape || aurora
    private var woodFaces: List<Typeface>? = null
    private var labelFace: Typeface? = null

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
        TapeReel.use(context, tape)
        c = if (aurora) north else if (tape) deck else if (aurum) gold else palette(resolved(context), Prefs(context).accent)
        if (regularFace == null) {
            regularFace = face(context, 470)
            mediumFace = face(context, 600)
            boldFace = face(context, 780)
            woodFaces = runCatching {
                listOf(470, 600, 750).map {
                    Typeface.Builder(context.assets, "fonts/vollkorn.ttf").setFontVariationSettings("'wght' $it").build()!!
                }
            }.getOrNull()
            labelFace = runCatching { Typeface.createFromAsset(context.assets, "fonts/barlow.ttf") }.getOrNull()
        }
    }

    private fun face(context: Context, weight: Int): Typeface = runCatching {
        Typeface.Builder(context.assets, "fonts/jakarta.ttf").setFontVariationSettings("'wght' $weight").build()
    }.getOrNull() ?: Typeface.DEFAULT

    fun font(weight: Int): Typeface = when {
        tape && weight >= 700 -> labelFace
        aurum && woodFaces != null -> woodFaces?.get(if (weight >= 700) 2 else if (weight >= 550) 1 else 0)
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

/** Aurum's woods: pale maple for what is chosen, mid and dark walnut for the rest. Null for anything else. */
private fun Context.woodBlock(color: Int, radiusDp: Int): GradientDrawable? {
    if (!Theme.aurum) return null
    val stain = when (color) {
        Theme.c.accent -> 0xFFF6D8
        Theme.c.raised -> 0x8E5C36
        Theme.c.surface -> 0x5C3A22
        else -> return null
    }
    return WoodBlock(this, dpf(radiusDp * 0.66f), stain)
}

internal fun Context.box(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable = woodBlock(color, radiusDp) ?: GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(if (Theme.aurum) radiusDp * 2 / 3 else if (Theme.tape) radiusDp * 3 / 4 else radiusDp).toFloat()
    if (stroke != null) setStroke(dp(1), stroke)
}

internal fun Context.gradient(from: Int, to: Int, radiusDp: Int,
                              direction: GradientDrawable.Orientation = GradientDrawable.Orientation.TL_BR,
                              plain: Boolean = false): GradientDrawable {
    if (Theme.aurum && !plain) return woodBlock(from, radiusDp)
        // Coloured tiles keep their colour as a stain on the wood.
        ?: WoodBlock(this, dpf(radiusDp * 0.66f), blend(from, 0xFF8A5C34.toInt(), 0.6f) and 0xFFFFFF)
    return GradientDrawable(direction, intArrayOf(from, to)).apply {
        cornerRadius = dp(if (Theme.aurum) radiusDp * 2 / 3 else radiusDp).toFloat()
    }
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
                          lines: Int = 0): TextView = (if (Theme.aurum && (size >= 15f || weight >= 600)) WoodText(this)
                          else if (Theme.tape) MetalText(this) else TextView(this)).apply {
    // Small print is only lifted a little, so it stays easy to read.
    if (Theme.aurum && this !is WoodText) setShadowLayer(dpf(1f), 0f, dpf(1.2f), 0xF0080300.toInt())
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
    glyph(res)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.FIT_CENTER
}

internal fun Context.iconButton(res: Int, description: String, tint: Int = Theme.c.text, size: Int = 44,
                                glyph: Int = 22, background: Int? = null, onClick: () -> Unit): ImageView =
    icon(res, if (Theme.tape) METAL_INK else tint).apply {
        contentDescription = description
        val pad = dp((size - glyph) / 2)
        setPadding(pad, pad, pad, pad)
        if (Theme.tape) {
            // Every button is a metal key, kept a little inside its touch area so neighbours stay apart.
            val lift = minOf(pad, dp(2))
            setPadding(pad, pad - lift, pad, pad + lift)
            val inset = dp(if (size >= 56) 3 else if (size >= 44) 4 else if (size >= 34) 2 else 1)
            val chosen = background == Theme.c.accent
            pressable(MetalBlock(context, if (chosen) METAL_COPPER else METAL_STEEL, inset), size / 4, onClick)
            if (!chosen) this.tint(tint)
        } else pressable(background?.let { box(it, size / 2) }, size / 2, onClick)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

/** On a metal key the colour goes into the metal and the mark stays stamped; elsewhere it colours the mark. */
internal fun ImageView.tint(color: Int) {
    val key = if (Theme.tape) metalBlock() else null
    key?.anodise(color)
    imageTintList = ColorStateList.valueOf(if (key != null) METAL_INK else color)
}

internal fun Context.chip(label: String, selected: Boolean, onClick: () -> Unit): TextView =
    text(label, 13f, pillInk(if (selected) Theme.c.onAccent else Theme.c.text), 600).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), 0, dp(16), 0)
        minHeight = dp(if (Theme.tape) 42 else 38)
        seatOnMetal()
        pressable(pillFill(selected, 19), 19, onClick)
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
    val fg = pillInk(if (filled) Theme.c.onAccent else Theme.c.text)
    if (iconRes != null) add(icon(iconRes, fg), dp(18), dp(18), right = 9)
    add(text(label, 14f, fg, 700, 1), WRAP, WRAP)
    seatOnMetal()
    pressable(if (Theme.tape) pillFill(filled, 24) else if (filled) accentFill(24) else box(Theme.c.raised, 24), 24, onClick)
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
    if (iconRes != null) add(icon(iconRes, if (Theme.tape) METAL_INK else Theme.c.accent).apply {
        background = if (Theme.tape) MetalBlock(context, METAL_STEEL) else box(alpha(Theme.c.accent, 30), 36)
        setPadding(dp(20), dp(20), dp(20), dp(20))
        seatOnMetal()
    }, dp(72), dp(72))
    add(text(title, 18f, Theme.c.text, 760).apply { gravity = Gravity.CENTER }, top = if (iconRes != null) 20 else 0)
    if (detail.isNotEmpty()) add(text(detail, 14f, Theme.c.muted).apply { gravity = Gravity.CENTER }, top = 8)
    if (action != null) add(pillButton(action, null, true, onAction), WRAP, WRAP, top = 22)
}

internal fun Context.accentFill(radiusDp: Int): GradientDrawable =
    gradient(Theme.c.accent, blend(Theme.c.accent, Theme.c.accent2, 0.7f), radiusDp,
        GradientDrawable.Orientation.LEFT_RIGHT)
