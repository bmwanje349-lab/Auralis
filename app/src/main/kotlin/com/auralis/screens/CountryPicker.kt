package com.auralis

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout

/**
 * A box to type in and every country under it, narrowing with each letter. [selected] is ticked;
 * [focus] opens the keyboard by itself each time the box comes on screen.
 */
internal fun MainActivity.countryPicker(selected: String, focus: Boolean, onPick: (String) -> Unit): LinearLayout {
    var shown = Countries.all
    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val country = shown[position]
            return row {
                setPadding(dp(20), dp(9), dp(20), dp(9))
                minimumHeight = dp(60)
                add(text(ChartCountry.flag(country.code), 24f), dp(40), WRAP, right = 12)
                add(column {
                    add(text(country.name, 15.5f, Theme.c.text, 600, 2))
                    val about = listOf(country.continent, if (ChartStores.has(country.code)) "" else "no chart of its own")
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                    if (about.isNotEmpty()) add(text(about, 12f, Theme.c.muted, 500, 1), top = 4)
                }, 0, WRAP, 1f)
                if (country.code == selected) add(icon(R.drawable.ic_check, Theme.c.accent), dp(20), dp(20))
            }
        }
    }
    lateinit var field: EditText
    val nothing = text("", 13.5f, Theme.c.muted, 500).apply {
        setPadding(dp(20), dp(16), dp(20), dp(8))
        visibility = View.GONE
    }
    val list = plainList()
    list.adapter = adapter
    fun pick(country: Country) {
        sheets.hideKeyboard(field)
        onPick(country.code)
    }
    list.setOnItemClickListener { _, _, position, _ -> shown.getOrNull(position)?.let(::pick) }

    field = inputField("Type your country", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS).apply {
        background = null
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(dp(4), dp(13), dp(4), dp(13))
    }
    val clear = iconButton(R.drawable.ic_close, "Clear search", Theme.c.muted, 40, 18) { field.setText("") }
    clear.visibility = View.INVISIBLE
    field.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val typed = s?.toString().orEmpty()
            clear.visibility = if (typed.isEmpty()) View.INVISIBLE else View.VISIBLE
            shown = Countries.search(typed)
            adapter.notifyDataSetChanged()
            list.setSelection(0)
            nothing.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            nothing.text = "No country matches “${typed.trim()}”. Check the spelling."
        }
    })
    // The keyboard's search key takes the best match.
    field.setOnEditorActionListener { _, _, _ ->
        if (field.text.isNotBlank() && shown.isNotEmpty()) pick(shown[0]) else sheets.hideKeyboard(field)
        true
    }
    if (focus) {
        val openKeyboard = Runnable {
            field.requestFocus()
            getSystemService(InputMethodManager::class.java).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
        // On each attach, not only the first: leaving the page before choosing and coming back asks again.
        field.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { field.postDelayed(openKeyboard, 260L) }
            override fun onViewDetachedFromWindow(v: View) { field.removeCallbacks(openKeyboard) }
        })
    }

    return column {
        add(row {
            background = context.box(Theme.c.surface, 18, Theme.c.line)
            setPadding(dp(16), 0, dp(6), 0)
            gravity = Gravity.CENTER_VERTICAL
            add(icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 10)
            add(field, 0, WRAP, 1f)
            add(clear, dp(40), dp(40))
        }, left = 20, right = 20, top = 8, bottom = 8)
        add(nothing)
        add(list, MATCH, 0, 1f)
    }
}
