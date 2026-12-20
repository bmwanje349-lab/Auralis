package com.auralis

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Lets the listener pick songs from the library and put them into one playlist, from inside that
 * playlist. Songs the playlist already has are not offered again.
 */
internal class AddSongsScreen(app: MainActivity, private val playlist: String) : Screen(app) {
    private lateinit var field: EditText
    private lateinit var clear: ImageView
    private lateinit var list: ListView
    private lateinit var note: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var countLabel: TextView
    private lateinit var selectAll: TextView
    private lateinit var bottomBar: LinearLayout

    /** The songs ticked so far, in the order they were ticked; that is the order they join the playlist in. */
    private val chosen = LinkedHashSet<Long>()
    private var shown: List<MusicTrack> = emptyList()
    private var sortedFrom: LibraryData? = null
    private var sorted: List<MusicTrack> = emptyList()

    private val adapter: TrackAdapter by lazy {
        TrackAdapter(app, onClick = { }, onMore = { }, onLong = { }).also { it.selection = chosen }
    }

    override fun create(): View = app.column {
        subtitle = app.text("to “$playlist”", 13f, Theme.c.muted, 500, 1)
        add(app.row {
            setPadding(dp(8), dp(8), dp(16), 0)
            add(app.iconButton(R.drawable.ic_back, "Back") { app.sheets.hideKeyboard(field); app.pop() }, dp(46), dp(46))
            add(app.column {
                add(app.text("Add songs", 22f, Theme.c.text, 780, 1))
                add(subtitle, top = 4)
            }, 0, WRAP, 1f, left = 4)
        })

        field = app.inputField("Search your songs", "", InputType.TYPE_CLASS_TEXT).apply {
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(4), dp(11), dp(4), dp(11))
        }
        clear = app.iconButton(R.drawable.ic_close, "Clear search", Theme.c.muted, 40, 18) { field.setText("") }
        clear.visibility = View.INVISIBLE
        add(app.row {
            background = context.box(Theme.c.surface, 18, Theme.c.line)
            setPadding(dp(16), 0, dp(6), 0)
            add(app.icon(R.drawable.ic_search, Theme.c.muted), dp(20), dp(20), right = 10)
            add(field, 0, WRAP, 1f)
            add(clear, dp(40), dp(40))
        }, left = 20, right = 20, top = 10, bottom = 6)

        countLabel = app.text("", 13f, Theme.c.muted, 600, 1)
        selectAll = app.text("Select all", 13f, Theme.c.accent, 700).apply {
            setPadding(dp(10), dp(6), dp(8), dp(6))
            pressable(null, 10) { toggleAll() }
        }
        add(app.row {
            add(countLabel, 0, WRAP, 1f)
            add(selectAll, WRAP, WRAP)
        }, left = 20, right = 10, top = 4, bottom = 2)

        list = app.plainList()
        list.adapter = adapter
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) app.sheets.hideKeyboard(field)
            }

            override fun onScroll(view: AbsListView?, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) = Unit
        })
        note = app.column { visibility = View.GONE }
        val body = FrameLayout(app)
        body.addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
        body.addView(note, FrameLayout.LayoutParams(MATCH, MATCH))
        add(body, MATCH, 0, 1f)

        bottomBar = app.column {}
        add(bottomBar)

        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
                refresh()
                list.setSelection(0)
            }
        })
        field.setOnEditorActionListener { _, _, _ ->
            app.sheets.hideKeyboard(field)
            true
        }
        refresh()
    }

    override fun refresh() {
        if (!::list.isInitialized) return
        val data = Library.data
        if (sortedFrom !== data) {
            sortedFrom = data
            sorted = data.tracks.sortedBy { nameKey(it.title) }
        }
        val have = app.playlists.trackIds(playlist).toHashSet()
        chosen.removeAll(have)
        val typed = field.text.toString().trim()
        val matches = if (typed.isEmpty()) sorted else searchSongs(data.searchTitles, data.searchDetails, typed)
        shown = matches.filter { it.id !in have }
        adapter.submit(shown)
        val none = shown.isEmpty()
        list.visibility = if (none) View.GONE else View.VISIBLE
        note.visibility = if (none) View.VISIBLE else View.GONE
        if (none) {
            note.removeAllViews()
            note.addView(when {
                typed.isNotEmpty() -> app.emptyState(R.drawable.ic_search, "No match",
                    "No song outside this playlist matches “$typed”.")
                sorted.isEmpty() -> app.emptyState(R.drawable.ic_note, "No songs yet",
                    "Songs on your phone will appear here to choose from.")
                else -> app.emptyState(R.drawable.ic_note, "Every song is already here",
                    "All the songs on your phone are in this playlist.")
            })
        }
        updateBar()
    }

    private fun updateBar() {
        val n = chosen.size
        countLabel.text = when {
            n > 0 -> "$n selected"
            field.text.isNullOrBlank() -> songCount(shown.size)
            else -> "${songCount(shown.size)} found"
        }
        selectAll.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        selectAll.text = if (shown.isNotEmpty() && shown.all { it.id in chosen }) "Clear" else "Select all"
        bottomBar.removeAllViews()
        val label = if (n == 0) "Tap songs to choose them" else "Add ${songCount(n)}"
        bottomBar.add(app.pillButton(label, if (n == 0) null else R.drawable.ic_check, n > 0) { addChosen() },
            MATCH, app.dp(50), left = 20, right = 20, top = 8, bottom = 10)
    }

    private fun toggleAll() {
        val ids = shown.map { it.id }
        if (ids.isEmpty()) return
        if (ids.all { it in chosen }) chosen.removeAll(ids.toSet()) else chosen.addAll(ids)
        adapter.notifyDataSetChanged()
        updateBar()
    }

    private fun addChosen() {
        if (chosen.isEmpty()) {
            app.toast("Tap the songs you want to add")
            return
        }
        val added = app.playlists.addToPlaylist(playlist, chosen.toList())
        app.sheets.hideKeyboard(field)
        app.toast(if (added == 0) "Already in $playlist" else "Added ${songCount(added)} to $playlist")
        app.pop()
    }

    override fun selectionChanged() {
        if (!::list.isInitialized) return
        updateBar()
    }

    override fun playbackChanged() {
        if (!::list.isInitialized) return
        adapter.notifyDataSetChanged()
    }
}
