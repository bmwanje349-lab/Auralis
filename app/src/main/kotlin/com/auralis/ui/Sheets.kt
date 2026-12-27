package com.auralis

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

internal class MenuItem(val icon: Int, val label: String, val danger: Boolean = false, val checked: Boolean = false,
                        val action: () -> Unit)

internal fun Context.sheetBackground() = GradientDrawable().apply {
    setColor(Theme.c.surface)
    val r = dp(28).toFloat()
    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
}

internal fun Context.inputField(hintText: String, initial: String = "", type: Int = InputType.TYPE_CLASS_TEXT or
    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES): EditText = EditText(this).apply {
    hint = hintText
    setText(initial)
    setSelection(text.length)
    inputType = type
    textSize = 15f
    typeface = Theme.font(500)
    setTextColor(Theme.c.text)
    setHintTextColor(Theme.c.muted)
    background = box(Theme.c.raised, 14)
    setPadding(dp(16), dp(14), dp(16), dp(14))
    if (type and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) {
        setSingleLine()
        imeOptions = EditorInfo.IME_ACTION_DONE
    }
}

/** Slide-up panels used for menus, forms and the queue. */
internal class Sheets(private val context: Context, val host: FrameLayout) {
    private class Open(val view: FrameLayout, val panel: View, val onClose: (() -> Unit)?)
    private val stack = ArrayList<Open>()
    var bottomInset = 0
        set(v) { field = v; stack.forEach { it.panel.setPadding(0, 0, 0, v) } }
    var topInset = 0
    val isOpen get() = stack.isNotEmpty()

    /** [fill] gives the content a tall fixed area (for lists); otherwise the sheet wraps and scrolls. */
    fun show(fill: Boolean = false, onClose: (() -> Unit)? = null, build: LinearLayout.(close: () -> Unit) -> Unit) {
        val overlay = FrameLayout(context)
        val scrim = View(context).apply { setBackgroundColor(Color.argb(165, 0, 0, 0)); alpha = 0f }
        overlay.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        val panel = context.column {
            background = context.sheetBackground()
            isClickable = true
            setPadding(0, 0, 0, bottomInset)
        }
        var entry: Open? = null
        val close: () -> Unit = { entry?.let { remove(it) } }
        val handle = FrameLayout(context).apply {
            addView(View(context).apply { background = context.box(Theme.c.line, 3) },
                FrameLayout.LayoutParams(context.dp(40), context.dp(5), Gravity.CENTER))
            contentDescription = "Close"
            setOnClickListener { close() }
        }
        dragToClose(handle, panel, close)
        panel.addView(handle, LinearLayout.LayoutParams(MATCH, context.dp(30)))
        val content = context.column()
        content.build(close)
        val screen = context.resources.displayMetrics.heightPixels
        if (fill) {
            panel.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        } else {
            val scroll = object : ScrollView(context) {
                override fun onMeasure(w: Int, h: Int) {
                    val limit = MeasureSpec.getSize(h).coerceAtMost((screen * 0.82f).toInt())
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
                }
            }
            scroll.isVerticalScrollBarEnabled = false
            scroll.addView(content)
            content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight,
                content.paddingBottom.coerceAtLeast(context.dp(14)))
            panel.addView(scroll, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        overlay.addView(panel, FrameLayout.LayoutParams(MATCH, if (fill) MATCH else WRAP, Gravity.BOTTOM).apply {
            if (fill) topMargin = topInset + context.dp(36)
        })
        val opened = Open(overlay, panel, onClose)
        entry = opened
        scrim.setOnClickListener { close() }
        stack.add(opened)
        host.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
        scrim.animate().alpha(1f).setDuration(180).start()
        panel.translationY = screen.toFloat() * 0.5f
        panel.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
    }

    private fun dragToClose(handle: View, panel: View, close: () -> Unit) {
        var start = 0f
        var moved = false
        handle.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { start = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val d = (e.rawY - start).coerceAtLeast(0f)
                    if (d > context.dp(6)) moved = true
                    panel.translationY = d
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) v.performClick()
                    else if (panel.translationY > context.dp(90)) close()
                    else panel.animate().translationY(0f).setDuration(150).start()
                }
                MotionEvent.ACTION_CANCEL -> panel.animate().translationY(0f).setDuration(150).start()
            }
            true
        }
    }

    private fun remove(entry: Open) {
        if (!stack.remove(entry)) return
        hideKeyboard(entry.view)
        entry.view.animate().alpha(0f).setDuration(150).withEndAction { host.removeView(entry.view) }.start()
        entry.onClose?.invoke()
    }

    fun closeTop(): Boolean {
        val top = stack.lastOrNull() ?: return false
        remove(top)
        return true
    }

    fun closeAll() { while (closeTop()) Unit }

    fun hideKeyboard(view: View) {
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun menu(title: String, subtitle: String?, header: View?, items: List<MenuItem>) = show { close ->
        add(context.row {
            setPadding(dp(22), dp(2), dp(22), dp(14))
            if (header != null) add(header, dp(52), dp(52), right = 14)
            add(context.column {
                add(context.text(title, 17f, Theme.c.text, 760, 2))
                if (!subtitle.isNullOrBlank()) add(context.text(subtitle, 13f, Theme.c.muted, 400, 2), top = 4)
            }, 0, WRAP, 1f)
        })
        for (item in items) {
            val color = if (item.danger) 0xFFFF6B6B.toInt() else Theme.c.text
            add(context.row {
                setPadding(dp(22), 0, dp(22), 0)
                minimumHeight = dp(52)
                if (Theme.tape) add(context.metalBadge(item.icon, if (item.danger) color else null), dp(36), dp(36), right = 14)
                else add(context.icon(item.icon, if (item.danger) color else Theme.c.muted), dp(22), dp(22), right = 18)
                add(context.text(item.label, 15f, color, 550, 2), 0, WRAP, 1f)
                if (item.checked) add(context.icon(R.drawable.ic_check, Theme.c.accent), dp(20), dp(20))
                pressable(null, 0) { close(); item.action() }
            })
        }
    }

    fun confirm(title: String, message: String, action: String, onConfirm: () -> Unit) = show { close ->
        setPadding(dp(22), 0, dp(22), dp(14))
        add(context.text(title, 19f, Theme.c.text, 760))
        add(context.text(message, 14f, Theme.c.muted), top = 10)
        add(context.row {
            add(context.pillButton("Cancel", null, false) { close() }, 0, dp(48), 1f, right = 6)
            add(context.pillButton(action, null, true) { close(); onConfirm() }, 0, dp(48), 1f, left = 6)
        }, top = 22)
    }

    /** Asks for one line of text. [onDone] returns false to keep the sheet open. */
    fun prompt(title: String, hint: String, initial: String, action: String, onDone: (String) -> Boolean) = show { close ->
        setPadding(dp(22), 0, dp(22), dp(14))
        add(context.text(title, 19f, Theme.c.text, 760))
        val field = context.inputField(hint, initial)
        add(field, top = 16)
        val submit = { if (onDone(field.text.toString().trim())) close() }
        field.setOnEditorActionListener { _, _, _ -> submit(); true }
        add(context.pillButton(action, null, true) { submit() }, MATCH, dp(48), top = 14)
        field.postDelayed({
            field.requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }, 260)
    }
}
