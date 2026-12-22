package com.auralis

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// The online Music page: charts per country and genre, artist search and artist pages.
// Everything here is plain Kotlin so it can be tested without a phone. Charts come from Apple Music's
// public "most played" feeds; search, artists and previews from the iTunes API. No account or key.

internal data class OnlineSong(
    val id: Long,
    val title: String,
    val artist: String,
    val artistId: Long,
    val album: String,
    val artUrl: String,
    val previewUrl: String,
    val storeUrl: String,
    val genre: String,
    /** yyyy-MM-dd, or empty when not known. */
    val released: String,
    val genres: Set<Int> = emptySet(),
    /** Apple's id of the album or single this copy of the song sits on, or 0 when not known. */
    val albumId: Long = 0L,
    /** Whose record it is when that is not the song's artist ("Various Artists" on a compilation), else empty. */
    val albumArtist: String = ""
)

internal data class OnlineArtist(val id: Long, val name: String, val genre: String)

internal data class OnlineAlbum(
    val id: Long,
    val title: String,
    val artist: String,
    val artUrl: String,
    val storeUrl: String,
    val released: String,
    val songs: Int
)

/** [pictures] maps an artist's id to the picture of that artist; an artist missing from it has none to show. */
internal class SearchFound(val artists: List<OnlineArtist>, val songs: List<OnlineSong>,
                           val pictures: Map<Long, String> = emptyMap())

internal class ArtistPage(
    val latest: List<OnlineSong>,
    val hits: List<OnlineSong>,
    val more: List<OnlineSong>,
    val albums: List<OnlineAlbum>,
    /** The artist's own photo, or empty when it could not be shown to be theirs. */
    val picture: String = "",
    /** What the artist's own songs mostly are, or empty when they say nothing. */
    val genre: String = "",
    /** Other artists' songs that this artist is a guest on. */
    val features: List<OnlineSong> = emptyList(),
    /** The name on the artist's own record, or empty when not known. */
    val name: String = "",
    /** Singles and EPs that another artist heads and this artist is on ("Shakira & Burna Boy"), kept apart from their own. */
    val collabs: List<OnlineAlbum> = emptyList(),
    /** The latest release with new music on it: not old songs put out again, a concert tape or a remix. */
    val newest: OnlineAlbum? = null
) {
    val isEmpty get() = latest.isEmpty() && hits.isEmpty() && albums.isEmpty() && features.isEmpty()
}

internal enum class OnlineProblem { OFFLINE, BUSY, UNAVAILABLE }

/**
 * [value] is null only when there is a [problem]. [stale] means an older saved copy is being shown
 * because a fresh one could not be fetched. [country] is the store the answer really came from.
 * [sources] is how many countries' charts were combined, or 0 for a single country.
 */
internal class Loaded<T>(val value: T?, val problem: OnlineProblem?, val stale: Boolean, val country: String,
                         val sources: Int = 0,
                         /** Why nothing fresh could be had, also when a saved copy is shown. */
                         val failure: OnlineProblem? = problem,
                         /** Apple publishes no chart for [country]. */
                         val noChart: Boolean = false)

/** Saved answers, so the page opens at once and still works without a connection. */
internal interface PageCache {
    /** The saved text and when it was saved, or null. */
    fun read(key: String): Pair<String, Long>?
    fun write(key: String, body: String)
}

internal class ChartGenre(val id: Int, val name: String)

/** A continent: what to call it and which countries' charts make up its chart. */
internal class Region(val place: String, val adjective: String, val codes: List<String>, members: String) {
    val members: Set<String> = members.split(' ').toSet()
}

internal object Regions {
    private fun list(codes: String) = codes.split(' ')

    private val all = listOf(
        Region("Africa", "African", list("ng za ke gh ug tz eg ci cm sn ma rw"),
            "ao bf bi bj bw cd cf cg ci cm cv dj dz eg eh er et ga gh gm gn gq gw ke km lr ls ly ma mg ml mr mu mw mz " +
                "na ne ng re rw sc sd sh sl sn so ss st sz td tg tn tz ug yt za zm zw"),
        Region("Europe", "European", list("gb de fr it es nl se pl ie pt"),
            "ad al at ax ba be bg by ch cy cz de dk ee es fi fo fr gb gg gi gr hr hu ie im is it je li lt lu lv mc md " +
                "me mk mt nl no pl pt ro rs ru se si sj sk sm ua va xk"),
        Region("Asia", "Asian", list("jp in id ph th my sg vn kr hk ae sa"),
            "ae af am az bd bh bn bt cn ge hk id il in io iq ir jo jp kg kh kp kr kw kz la lb lk mm mn mo mv my np om ph " +
                "pk ps qa sa sg sy th tj tl tm tr tw uz vn ye"),
        Region("North America", "North American", list("us ca mx do gt cr jm"),
            "ag ai aw bb bl bm bq bs bz ca cr cu cw dm do gd gl gp gt hn ht jm kn ky lc mf mq ms mx ni pa pm pr sv sx " +
                "tc tt us vc vg vi"),
        Region("South America", "South American", list("br ar co cl pe ec uy bo py"),
            "ar bo br cl co ec fk gf gy pe py sr uy ve"),
        Region("Oceania", "Oceanian", list("au nz fj pg"),
            "as au cc ck cx fj fm gu ki mh mp nc nf nr nu nz pf pg pn pw sb tk to tv vu wf ws")
    )

    /** The big markets of every continent, for the international chart. */
    val world = list("us gb de fr br mx ng za in jp au ca")

    fun of(country: String): Region? = all.firstOrNull { country.lowercase() in it.members }
}

/** The countries Apple Music keeps a chart for, as checked in December 2026. Others are still asked once. */
internal object ChartStores {
    private val codes = ("ae ag ai al am ao ar at au az ba bb be bf bg bh bj bm bn bo br bs bt bw by bz ca cd cg ch " +
        "ci cl cm cn co cr cv cy cz de dk dm do dz ec ee eg es fi fj fm fr ga gb gd ge gh gm gr gt " +
        "gw gy hk hn hr hu id ie il in iq is it jm jo jp ke kg kh kn kr kw ky kz la lb lc lk lr lt " +
        "lu lv ly ma md me mg mk ml mm mn mo mr ms mt mu mv mw mx my mz na ne ng ni nl no np nz om " +
        "pa pe pg ph pk pl pt py qa ro rs ru rw sa sb sc se sg si sk sl sn sr st sv sz tc td th tj " +
        "tm tn to tr tt tw tz ua ug us uy uz vc ve vg vn vu xk ye za zm zw ").split(' ').filter { it.isNotEmpty() }.toSet()

    fun has(country: String): Boolean = country.lowercase() in codes
}

internal object ChartGenres {
    const val CONTINENT = -1
    const val INTERNATIONAL = -2
    val ALL = ChartGenre(0, "Top hits")
    private val afrobeats = ChartGenre(100051, "Afrobeats")
    private val amapiano = ChartGenre(42, "Amapiano")
    private val pop = ChartGenre(14, "Pop")
    private val hipHop = ChartGenre(18, "Hip-Hop")
    private val rnb = ChartGenre(15, "R&B")
    private val reggae = ChartGenre(24, "Reggae")
    private val gospel = ChartGenre(22, "Gospel")
    private val dance = ChartGenre(17, "Dance")
    private val latin = ChartGenre(12, "Latin")
    private val rock = ChartGenre(21, "Rock")
    private val country = ChartGenre(6, "Country")
    private val kpop = ChartGenre(51, "K-Pop")
    private val electronic = ChartGenre(7, "Electronic")
    private val jazz = ChartGenre(11, "Jazz")
    private val classical = ChartGenre(5, "Classical")

    private val standard = listOf(pop, hipHop, rnb, dance, rock, country, afrobeats, amapiano, latin, reggae, gospel,
        electronic, kpop, jazz, classical)

    private val latinWorld = "ar bo br cl co cr do ec es gt hn mx ni pa pe py sv uy ve".split(' ').toSet()

    /**
     * The country's own top hits, then its continent, then the world, then genres in the order that suits it.
     * When [present] is known, only genres that really have a song in the country's chart are offered.
     */
    fun forCountry(code: String, present: Set<Int>? = null): List<ChartGenre> {
        val region = Regions.of(code)
        val first = when {
            region?.place == "Africa" -> listOf(afrobeats, amapiano, gospel, hipHop, reggae, rnb, pop, dance)
            code.lowercase() in latinWorld -> listOf(latin, pop, hipHop, dance, rock)
            code.lowercase() == "kr" -> listOf(kpop, pop, hipHop, rnb)
            code.lowercase() in listOf("jm", "tt", "bb") -> listOf(reggae, hipHop, rnb, gospel, pop)
            else -> emptyList()
        }
        val wide = listOfNotNull(ALL, region?.let { ChartGenre(CONTINENT, it.adjective) },
            ChartGenre(INTERNATIONAL, "International"))
        return wide + (first + standard).distinct().filter { present == null || it.id in present }
    }
}

internal object ChartCountry {
    /**
     * The first usable two letter code, in this order: the mobile network the phone is on, the SIM,
     * the time zone's country, then the language setting.
     */
    fun pick(network: String?, sim: String?, timeZone: String?, locale: String?): String =
        listOf(network, sim, timeZone, locale)
            .map { it.orEmpty().trim().lowercase() }
            .firstOrNull { code -> code.length == 2 && code.all { it in 'a'..'z' } } ?: "us"

    fun flag(code: String): String {
        if (code.length != 2) return ""
        val upper = code.uppercase()
        if (upper.any { it !in 'A'..'Z' }) return ""
        return upper.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
    }
}

internal object SongNames {
    private val marks = Regex("\\p{Mn}+")
    private val brackets = Regex("[(\\[{][^)\\]}]*[)\\]}]")
    private val featuring = Regex("\\b(feat|ft|featuring)\\b.*")
    private val others = Regex("[^\\p{L}\\p{N}]+")

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase()

    /** A title without versions, guests or punctuation, so the same song is recognised twice. */
    fun title(value: String): String {
        val folded = fold(value)
        val short = folded.replace(brackets, " ").substringBefore(" - ").replace(featuring, " ")
        return short.replace(others, "").ifEmpty { folded.replace(others, "") }
    }

    /** A title as a person would type it into a search: no brackets, no version after a dash. */
    fun plainTitle(value: String): String =
        value.replace(brackets, " ").substringBefore(" - ").replace(Regex("\\s+"), " ").trim()

    /** The first named artist only. */
    fun artist(value: String): String =
        fold(value).replace(featuring, "").split(',', '&', ';').first().split(" x ").first().replace(others, "")

    fun key(title: String, artist: String): String = title(title) + "|" + artist(artist)
}

internal object ArtUrls {
    private val size = Regex("/\\d+x\\d+(bb)?(-\\d+)?\\.")

    /** Apple's picture addresses carry the size in the last part; ask for the size we need. */
    fun sized(url: String, px: Int): String = if (url.isEmpty()) url else url.replace(size, "/${px}x${px}bb.")
}

private fun day(date: String): String = if (date.length >= 10 && date[4] == '-') date.substring(0, 10) else ""

private fun https(url: String): String = if (url.startsWith("https://")) url else ""

private fun objects(array: JSONArray?): List<JSONObject> =
    if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

internal object AppleMusicParser {
    /** The "most played" feed of one country, best first. Null when the text is not that feed. */
    fun chart(body: String): List<OnlineSong>? = runCatching {
        objects(JSONObject(body).getJSONObject("feed").getJSONArray("results")).mapNotNull { o ->
            val title = o.optString("name", "")
            if (title.isEmpty()) return@mapNotNull null
            // 34 is plain "Music", which every song carries.
            val genres = objects(o.optJSONArray("genres")).filter { it.optString("genreId") != "34" }
            OnlineSong(
                id = o.optString("id").toLongOrNull() ?: 0L,
                title = title,
                artist = o.optString("artistName", ""),
                artistId = o.optString("artistId").toLongOrNull() ?: 0L,
                album = "",
                artUrl = https(o.optString("artworkUrl100", "")),
                previewUrl = "",
                storeUrl = https(o.optString("url", "")),
                genre = genres.firstOrNull()?.optString("name").orEmpty(),
                released = day(o.optString("releaseDate", "")),
                genres = genres.mapNotNull { it.optString("genreId").toIntOrNull() }.toSet()
            )
        }
    }.getOrNull()
}

internal object CombinedChart {
    private class Entry(val song: OnlineSong) {
        var points = 0
        var countries = 0
    }

    /**
     * One chart out of many countries': a song earns more the higher it sits in each, and must be
     * charting in at least two of them, so one country's local favourite does not pass as a wider hit.
     */
    fun merge(charts: List<List<OnlineSong>>, limit: Int = 50): List<OnlineSong> {
        val all = LinkedHashMap<String, Entry>()
        for (chart in charts) {
            val seen = HashSet<String>()
            chart.forEachIndexed { rank, song ->
                val key = SongNames.key(song.title, song.artist)
                if (seen.add(key)) {
                    val entry = all.getOrPut(key) { Entry(song) }
                    entry.points += (101 - rank).coerceAtLeast(1)
                    entry.countries++
                }
            }
        }
        return all.values.filter { it.countries >= 2 }
            .sortedWith(compareByDescending<Entry> { it.points }.thenByDescending { it.countries })
            .take(limit).map { it.song }
    }
}

internal object ItunesParser {
    private fun results(body: String): List<JSONObject>? = runCatching {
        objects(JSONObject(body).getJSONArray("results"))
    }.getOrNull()

    fun songs(body: String): List<OnlineSong>? = results(body)?.mapNotNull { o ->
        if (o.optString("wrapperType") != "track" || o.optString("kind") != "song") return@mapNotNull null
        OnlineSong(
            o.optLong("trackId"), o.optString("trackName", ""), o.optString("artistName", ""), o.optLong("artistId"),
            o.optString("collectionName", ""), https(o.optString("artworkUrl100", "")), https(o.optString("previewUrl", "")),
            https(o.optString("trackViewUrl", "")), o.optString("primaryGenreName", ""), day(o.optString("releaseDate", "")),
            albumId = o.optLong("collectionId"), albumArtist = o.optString("collectionArtistName", "")
        ).takeIf { it.title.isNotEmpty() }
    }

    fun artists(body: String): List<OnlineArtist>? = results(body)?.mapNotNull { o ->
        if (o.optString("wrapperType") != "artist") return@mapNotNull null
        OnlineArtist(o.optLong("artistId"), o.optString("artistName", ""), o.optString("primaryGenreName", ""))
            .takeIf { it.id > 0 && it.name.isNotEmpty() }
    }

    fun albums(body: String): List<OnlineAlbum>? = results(body)?.mapNotNull { o ->
        if (o.optString("wrapperType") != "collection") return@mapNotNull null
        OnlineAlbum(
            o.optLong("collectionId"), o.optString("collectionName", ""), o.optString("artistName", ""),
            https(o.optString("artworkUrl100", "")), https(o.optString("collectionViewUrl", "")),
            day(o.optString("releaseDate", "")), o.optInt("trackCount")
        ).takeIf { it.id > 0 && it.title.isNotEmpty() }
    }
}

/** Artist names compared the way people compare them: accents, capitals, punctuation and "&" against "and" do not matter. */
internal object ArtistNames {
    private val marks = Regex("\\p{Mn}+")
    private val others = Regex("[^\\p{L}\\p{N}]+")

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase().replace("&", " and ")

    /** The whole name as one run of letters and digits. Unlike [SongNames.artist] nothing after a comma or "&" is dropped. */
    fun plain(value: String): String = fold(value).replace(others, "")

    fun words(value: String): List<String> = fold(value).split(others).filter { it.isNotEmpty() }

    fun same(a: String, b: String): Boolean = plain(a).let { it.isNotEmpty() && it == plain(b) }
}

/** Who a song or release belongs to: the artist leading it, or a guest on someone else's. */
internal object ArtistCredits {
    private val marks = Regex("\\p{Mn}+")
    private val guests = Regex("(?:\\bfeat\\.?|\\bft\\.|\\bfeaturing|[(\\[]with)\\s+([^)\\]]+)")
    private const val AFTER = "(?=$|\\s*,|\\s*&|\\s+x\\s|\\s*[(\\[]|\\s+feat\\b|\\s+ft\\b|\\s+featuring\\b)"
    private const val BEFORE = "(?:^|,\\s*|&\\s*|\\sx\\s+|\\bfeat\\.?\\s+|\\bft\\.?\\s+|\\bfeaturing\\s+)"

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase().trim()

    /** True when [name] is one of the artists written in [credit]. */
    fun names(credit: String, name: String): Boolean = ArtistNames.same(credit, name) ||
        (name.isNotBlank() && Regex(BEFORE + Regex.escape(fold(name)) + AFTER).containsMatchIn(fold(credit)))

    /** True when [name] is written first in [credit], or is one half of a duet ("A & B"). */
    fun leads(credit: String, name: String): Boolean {
        if (ArtistNames.same(credit, name)) return true
        if (name.isBlank()) return false
        val all = fold(credit)
        val wanted = fold(name)
        if (Regex("^" + Regex.escape(wanted) + AFTER).containsMatchIn(all)) return true
        val parts = all.split(" & ")
        return parts.size == 2 && ',' !in parts[0] && parts[1] == wanted
    }

    /** True when the credit is [name]'s own: the whole credit, or [name] named first in it. A second billing ("A & name") is A's. */
    fun headlines(credit: String, name: String): Boolean {
        if (ArtistNames.same(credit, name)) return true
        if (name.isBlank()) return false
        return Regex("^" + Regex.escape(fold(name)) + AFTER).containsMatchIn(fold(credit))
    }

    /** True when the song's title says [name] is a guest on it. */
    fun guestInTitle(title: String, name: String): Boolean =
        guests.findAll(fold(title)).any { names(it.groupValues[1], name) }
}

internal object ArtistResults {
    /** 0: the same name, 1: begins the same way, 2: has every word that was typed, 3: has little to do with it. */
    private fun closeness(term: String, name: String): Int {
        val wanted = ArtistNames.plain(term)
        val got = ArtistNames.plain(name)
        if (wanted.isEmpty() || got.isEmpty()) return 3
        if (got == wanted) return 0
        if (got.startsWith(wanted) || (got.length >= 3 && wanted.startsWith(got))) return 1
        val typed = ArtistNames.words(term)
        val has = ArtistNames.words(name)
        if ((wanted.length >= 4 && got.contains(wanted)) || typed.all { word -> has.any { it.startsWith(word) } }) return 2
        if (typed.all { word -> has.any { SearchCorrection.near(word, it) } }) return 2
        return 3
    }

    /**
     * Apple answers an artist search with every name that looks a little like it ("Burna Boy" also brings back
     * "Sidhu Moose Wala"). The names that really answer the search come first, closest first, and the ones with
     * nothing to do with it are left out. Apple's own order is kept among equals. When nothing is close, nothing is dropped.
     */
    fun relevant(term: String, found: List<OnlineArtist>): List<OnlineArtist> {
        val ranked = found.mapIndexed { i, artist -> Triple(closeness(term, artist.name), i, artist) }
        val close = ranked.filter { it.first < 3 }
        return close.ifEmpty { ranked }
            .sortedWith(compareBy<Triple<Int, Int, OnlineArtist>>({ it.first }, { it.second }))
            .map { it.third }
    }

    /**
     * The artists a search really asks for: only names that are, begin like, hold every word of, or are a slip of
     * spelling away from one of the [terms] typed (what was typed, and what was probably meant), closest first.
     * Apple answers a search for a song with every artist that looks a little like it; none of them is shown.
     * When no name answers, there are no artists to show.
     */
    fun answering(terms: List<String>, found: List<OnlineArtist>): List<OnlineArtist> {
        val ranked = found.mapIndexed { i, artist ->
            Triple(terms.minOfOrNull { closeness(it, artist.name) } ?: 3, i, artist)
        }
        return ranked.filter { it.first < 3 }
            .sortedWith(compareBy<Triple<Int, Int, OnlineArtist>>({ it.first }, { it.second }))
            .map { it.third }
    }
}

/**
 * Which songs a search answers. Apple answers a search with everything that looks a little like it (a search for
 * "sikiwa" brings back 200 songs by other people), so each song is checked against the words that were typed and only
 * the songs that answer them stay, best answer first (ties keep Apple's order). Nothing is cut off by a count:
 * every song that answers stays. The ranks, best first:
 * 0 the title is what was typed (with or without the artist), 1 the title begins with it, 2 the title has every word,
 * 3 the title has them with a slip of spelling, 4 the artist and the title together have every word (a search for an
 * artist), 5 the record's name has the rest, 6 all but one word of three or more, when the title has one of them.
 * Songs that match only with a slip of spelling come after the others, and only when nothing matches properly.
 */
internal object SongRelevance {
    private val marks = Regex("\\p{Mn}+")
    private val others = Regex("[^\\p{L}\\p{N}]+")
    /** Words that only join a title and an artist ("sikiwa by fik"). */
    private val joiners = setOf("by", "feat", "ft", "featuring", "x", "and", "with", "vs")
    /** Words people add to a search that are in no title ("sikiwa lyrics mp3"). */
    private val noise = setOf("lyrics", "lyric", "official", "audio", "video", "mp3", "download", "song", "music", "hd")
    private const val SLIP = 10

    private fun words(text: String): List<String> =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase()
            .replace("ø", "o").replace("æ", "ae").replace("œ", "oe").replace("ß", "ss").replace("đ", "d").replace("ł", "l")
            .replace("&", " and ").split(others).filter { it.isNotEmpty() }

    /** What was asked for: the typed words without the ones that only join or describe. Never empty for a typed word. */
    fun typedWords(term: String): List<String> {
        val all = words(term)
        val spoken = all.filter { it !in joiners }
        return spoken.filter { it !in noise }.ifEmpty { spoken }.ifEmpty { all }
    }

    /** 0: the same word, 1: the start of a longer word (still being typed), 2: a slip or two away; null: not that word. */
    private fun grade(word: String, have: List<String>, slips: Boolean): Int? {
        var best: Int? = null
        for (h in have) {
            val g = if (h == word) 0
            else if (word.length >= 2 && h.startsWith(word)) 1
            else if (slips && SearchCorrection.near(word, h)) 2
            else null
            if (g != null && (best == null || g < best)) best = g
            if (best == 0) break
        }
        return best
    }

    /**
     * The rank of [song] for the [wanted] words, or null when it has little to do with them. [slips] lets a word
     * be a slip of spelling away; [missing] lets one word of three or more be absent.
     */
    fun tier(song: OnlineSong, wanted: List<String>, slips: Boolean = false, missing: Boolean = false): Int? {
        if (wanted.isEmpty()) return null
        val title = words(song.title)
        val core = words(SongNames.plainTitle(song.title))
        val artist = words(song.artist)
        val album = words(song.album)
        fun has(word: String, vararg pools: List<String>) = pools.any { grade(word, it, slips) != null }
        val inTitle = wanted.count { has(it, title) }
        if (inTitle == wanted.size) {
            val typed = wanted.joinToString("")
            val flat = core.joinToString("")
            return when {
                flat == typed -> 0
                flat.startsWith(typed) -> 1
                wanted.all { (grade(it, title, false) ?: 3) <= 1 } -> 2
                else -> 3
            }
        }
        if (wanted.all { has(it, title, artist) }) {
            if (inTitle == 0) return 4
            val spoken = core.isNotEmpty() && core.all { t -> wanted.any { w -> t == w || (slips && SearchCorrection.near(w, t)) } }
            return if (spoken) 0 else 2
        }
        if (wanted.all { has(it, title, artist, album) }) return 5
        val most = wanted.count { has(it, title, artist, album) }
        return if (missing && wanted.size >= 3 && inTitle >= 1 && most >= wanted.size - 1) 6 else null
    }

    /**
     * [songs] cut down to the ones that answer what was [typed] or, when that was misspelt, what was probably [meant],
     * best answers first. A song that answers neither is left out; with nothing answering, the list is empty.
     */
    fun arrange(typed: String, meant: String?, songs: List<OnlineSong>): List<OnlineSong> {
        val asked = listOfNotNull(typedWords(typed) to true, meant?.let { typedWords(it) to false })
            .filter { it.first.isNotEmpty() }
        if (asked.isEmpty() || songs.isEmpty()) return songs
        val best = arrayOfNulls<Int>(songs.size)
        for ((wanted, missing) in asked) {
            val exact = songs.map { tier(it, wanted, false, missing) }
            val tiers = if (exact.any { it != null }) exact else songs.map { tier(it, wanted, true, missing)?.plus(SLIP) }
            tiers.forEachIndexed { i, t ->
                val now = best[i]
                if (t != null && (now == null || t < now)) best[i] = t
            }
        }
        return songs.indices.filter { best[it] != null }
            .sortedWith(compareBy<Int>({ best[it]!! }, { it }))
            .map { songs[it] }
    }
}

/**
 * Spelling help for a typed search, the way YouTube gives it: "blinding lites" finds "Blinding Lights".
 * Apple's search takes the words literally, so a typo finds other songs. The spelling comes from what a
 * suggestion service offers for the typed words, or failing that from the best answer of a fuzzier search.
 */
internal object SearchCorrection {
    /** [text] is what the listener most likely meant; [changed] is false when the typed words were already right. */
    class Meant(val text: String, val changed: Boolean)

    /** The suggestions out of the answer (`["typed",["one","two"]]`), or null when the text is not that answer. */
    fun suggestions(body: String): List<String>? = runCatching {
        val list = JSONArray(body).optJSONArray(1)
        if (list == null) null else (0 until list.length()).map { list.optString(it) }.filter { it.isNotBlank() }
    }.getOrNull()

    private fun distance(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            row[0] = i
            for (j in 1..b.length) {
                row[j] = minOf(previous[j] + 1, row[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = row
        }
        return previous[b.length]
    }

    /** True when [typed] is [wanted] with a slip or two: short words must be exact, long ones may be a letter or two off. */
    fun near(typed: String, wanted: String): Boolean {
        if (typed == wanted) return true
        val limit = when {
            typed.length <= 3 -> 0
            typed.length <= 6 -> 1
            else -> 2
        }
        return limit > 0 && distance(typed, wanted, limit) <= limit
    }

    /**
     * How far [typed] is from [wanted] as a spelling, or null when they are not the same word. A suggestion has already
     * been judged a likely meaning, so a word may be well off ("lites" for "lights") as long as it starts the same way.
     * Short words must be exact. The last word may also be the start of a longer one, being still typed.
     */
    private fun gap(typed: String, wanted: String, last: Boolean): Int? {
        if (typed == wanted) return 0
        if (last && typed.length >= 3 && wanted.startsWith(typed)) return 1
        if (typed.length <= 3 || typed.first() != wanted.first()) return null
        val limit = (typed.length + 1) / 2
        val d = distance(typed, wanted, limit)
        return if (d <= limit) d else null
    }

    /**
     * The typed words as the first suggestion that fits them spells them. A suggestion fits when each typed word
     * is found in it, in order, as that word or a near spelling of it. Extra words in the suggestion are not taken
     * over: "ojuelegba wizkd" becomes "ojuelegba wizkid", not "ojuelegba by wizkid". Null when no suggestion fits,
     * so nobody can say what was meant.
     */
    fun fix(term: String, suggestions: List<String>): Meant? {
        val typed = ArtistNames.words(term)
        if (typed.isEmpty()) return null
        for (suggestion in suggestions.take(3)) {
            val offered = ArtistNames.words(suggestion)
            val spelled = ArrayList<String>()
            var at = 0
            for ((n, word) in typed.withIndex()) {
                var best = -1
                var bestGap = Int.MAX_VALUE
                for (k in at until offered.size) {
                    val d = gap(word, offered[k], n == typed.lastIndex) ?: continue
                    if (d < bestGap) { best = k; bestGap = d }
                    if (d == 0) break
                }
                if (best < 0) break
                spelled.add(offered[best])
                at = best + 1
            }
            if (spelled.size == typed.size) return Meant(spelled.joinToString(" "), spelled != typed)
        }
        return null
    }

    /** True when some song answers every word typed (a slip or two allowed), so that the search needs no help. */
    fun matches(term: String, songs: List<OnlineSong>): Boolean {
        val typed = ArtistNames.words(term)
        if (typed.isEmpty()) return true
        return songs.any { song ->
            val has = ArtistNames.words(song.title + " " + song.artist)
            typed.all { word -> has.any { near(word, it) || it.startsWith(word) } }
        }
    }

    /**
     * Deezer's own fuzzy search, as a second opinion: the first of its songs that answers every typed word
     * (a slip or two allowed) gives the right spelling as "title artist". Null when there is none or nothing to correct.
     */
    fun fromTracks(term: String, body: String): Meant? = runCatching {
        val typed = ArtistNames.words(term)
        val data = JSONObject(body).getJSONArray("data")
        var found: Meant? = null
        for (i in 0 until minOf(data.length(), 5)) {
            if (found != null) break
            val track = data.optJSONObject(i) ?: continue
            val title = track.optString("title_short", "").ifEmpty { track.optString("title", "") }
            val artist = track.optJSONObject("artist")?.optString("name", "").orEmpty()
            val has = ArtistNames.words("$title $artist")
            if (typed.isNotEmpty() && typed.all { word -> has.any { near(word, it) || it.startsWith(word) } }) {
                val text = (SongNames.plainTitle(title) + " " + artist).trim()
                found = Meant(text, ArtistNames.words(text) != typed)
            }
        }
        found
    }.getOrNull()
}

/** Apple keeps several records for one real artist; a search must show each artist once. */
internal object ArtistRecords {
    /** An artist with at least this many songs of their own is the one the search is about; stray records beside them are not. */
    const val ESTABLISHED = 4

    /** [artists] left after the clean-up, and for each the songs of every record that was folded into it. */
    class Distinct(val artists: List<OnlineArtist>, val own: Map<Long, List<OnlineSong>>)

    /**
     * Each artist once, however many records Apple holds for them.
     * - Records with the same name (capitals, accents, spaces and punctuation aside) are shown once. The one Apple puts
     *   first among those with a real body of songs stands for them (Apple ranks by popularity), else the one with the
     *   most. A count cannot choose between them: only a few songs are asked for, and a star's are often credited with
     *   guests under other ids, so a stranger of the same name would win and the page would show the stranger's releases.
     *   It takes the songs of the stray records, never those of another established one, which is another person.
     * - A record named for a collaboration ("A & B", "A, B", "A feat. B") is not the artist [A] who is also in the
     *   list, unless it is what was typed or it has as many songs as A. Apple makes such a record for a song or two.
     * - Once one artist clearly answers the search, records with a single song to their name are noise and go.
     * [own] holds the songs each record recorded itself. [candidates] arrive best answer first, and that order is kept.
     */
    fun distinct(term: String, candidates: List<OnlineArtist>, own: Map<Long, List<OnlineSong>>): Distinct {
        val groups = LinkedHashMap<String, MutableList<OnlineArtist>>()
        for (artist in candidates) {
            groups.getOrPut(ArtistNames.plain(artist.name).ifEmpty { "#" + artist.id }) { mutableListOf() }.add(artist)
        }
        val songs = LinkedHashMap<Long, List<OnlineSong>>()
        val one = groups.values.map { group ->
            val chosen = group.firstOrNull { own[it.id].orEmpty().size >= ESTABLISHED }
                ?: group.maxByOrNull { own[it.id].orEmpty().size } ?: group.first()
            songs[chosen.id] = group.filter { it.id == chosen.id || own[it.id].orEmpty().size < ESTABLISHED }
                .flatMap { own[it.id].orEmpty() }.distinctBy { it.id to it.title }
            chosen
        }
        fun size(artist: OnlineArtist) = songs[artist.id].orEmpty().size
        val typed = ArtistNames.plain(term)
        fun asked(artist: OnlineArtist) = typed.isNotEmpty() && ArtistNames.plain(artist.name) == typed
        val solo = one.filter { c ->
            asked(c) || one.none { p ->
                p !== c && !ArtistNames.same(p.name, c.name) && ArtistCredits.names(c.name, p.name) && size(p) > size(c)
            }
        }
        val best = solo.maxOfOrNull { size(it) } ?: 0
        val kept = if (best >= ESTABLISHED) solo.filter { size(it) > 1 || asked(it) } else solo
        val ids = kept.map { it.id }.toSet()
        return Distinct(kept, songs.filterKeys { it in ids })
    }
}

internal object ArtistGenres {
    /** Labels Apple puts on songs that say nothing about the music. */
    private val vague = setOf("music", "worldwide")

    private fun usable(genre: String) = genre.isNotBlank() && genre.trim().lowercase() !in vague

    /**
     * The genre most of the artist's own [songs] carry. Apple's label on the artist record ([recorded]) is often a
     * guess, or belongs to another artist of the same name, so it only decides when the songs tie or say nothing.
     * Empty when nothing useful is known.
     */
    fun pick(songs: List<OnlineSong>, recorded: String): String {
        val counts = LinkedHashMap<String, Int>()
        for (song in songs) {
            val genre = song.genre.trim()
            if (usable(genre)) counts[genre] = (counts[genre] ?: 0) + 1
        }
        val most = counts.values.maxOrNull()
        if (most != null) {
            val top = counts.filterValues { it == most }.keys
            return top.firstOrNull { it.equals(recorded.trim(), ignoreCase = true) } ?: top.first()
        }
        return recorded.trim().takeIf { usable(it) }.orEmpty()
    }
}

internal object ArtistPictures {
    /** A real Deezer artist photo has a 32 character hash in its address. Without one Deezer serves a grey default. */
    private val realPhoto = Regex("/artist/[0-9a-f]{32}/")

    /** A Deezer artist with exactly the name asked for and a real photo. Many people share a name, so this is only a suspect. */
    class Candidate(val id: Long, val fans: Int, val picture: String)

    /** True when [body] is a Deezer list answer, not an error page or a "quota exceeded" notice. */
    fun valid(body: String): Boolean = runCatching { JSONObject(body).optJSONArray("data") != null }.getOrDefault(false)

    /** The Deezer artists in a search answer whose whole name is [name] (not just its first word), best known first. */
    fun candidates(name: String, body: String): List<Candidate> = runCatching {
        if (ArtistNames.plain(name).isEmpty()) return@runCatching emptyList<Candidate>()
        objects(JSONObject(body).optJSONArray("data"))
            .filter { ArtistNames.same(it.optString("name", ""), name) }
            .mapNotNull { o ->
                val picture = listOf("picture_big", "picture_xl", "picture_medium").map { o.optString(it, "") }
                    .firstOrNull { it.startsWith("https://") && realPhoto.containsMatchIn(it) }
                if (picture == null || o.optLong("id") <= 0L) null
                else Candidate(o.optLong("id"), o.optInt("nb_fan", 0), picture)
            }
            .sortedByDescending { it.fans }
    }.getOrDefault(emptyList())

    /** How popular each song in a Deezer top songs answer is, by [SongNames.title]; higher is more popular. */
    fun ranks(body: String): Map<String, Int> = runCatching {
        val found = HashMap<String, Int>()
        for (track in objects(JSONObject(body).optJSONArray("data"))) {
            val title = SongNames.title(track.optString("title", ""))
            if (title.isNotEmpty()) found[title] = maxOf(found[title] ?: 0, track.optInt("rank", 0))
        }
        found
    }.getOrDefault(emptyMap<String, Int>())

    /** The record each song in a Deezer top songs answer is on, by [SongNames.title]. Deezer names the original record. */
    fun albums(body: String): Map<String, String> = runCatching {
        val found = HashMap<String, String>()
        for (track in objects(JSONObject(body).optJSONArray("data"))) {
            val title = SongNames.title(track.optString("title", ""))
            val album = track.optJSONObject("album")?.optString("title", "").orEmpty()
            if (title.isNotEmpty() && album.isNotEmpty()) found.putIfAbsent(title, album)
        }
        found
    }.getOrDefault(emptyMap<String, String>())

    /**
     * True when a Deezer top songs answer holds one of the songs in [titles] (as [SongNames.title] writes them).
     * Two people with one name do not share a song, so this is what shows that the photo is of the right one.
     */
    fun sharesASong(titles: Set<String>, body: String): Boolean = runCatching {
        objects(JSONObject(body).optJSONArray("data")).any { track ->
            listOf("title", "title_short").any { key ->
                SongNames.title(track.optString(key, "")).let { it.length >= 3 && it in titles }
            }
        }
    }.getOrDefault(false)
}

/**
 * Which copy of a song is the real one. Apple lists the same song once for every record it sits on: the album it
 * came out on, its single, and any playlist or compilation that was made of it years later. The compilation must
 * not lend the song its cover, its record name or its year.
 */
internal object SongVersions {
    private val otherVersion = Regex("\\b(instrumental|a ?cappella|sped[- ]?up|slowed|karaoke)\\b", RegexOption.IGNORE_CASE)
    private val remix = Regex("\\b(remix|live|version)\\b", RegexOption.IGNORE_CASE)
    private val single = Regex("\\s+-\\s+(single|ep)$", RegexOption.IGNORE_CASE)
    private val collection = Regex(
        "\\b(hits|best of|greatest|essentials|playlist|compilation|anthology|collection|throwback|workout|tribute|now that'?s|karaoke)\\b",
        RegexOption.IGNORE_CASE)
    private val mixed = Regex("[(\\[]\\s*(dj\\s+)?(mixed|mix)\\s*[)\\]]|\\bdj\\s+(mix|set)\\b|\\bmegamix\\b", RegexOption.IGNORE_CASE)
    private val marks = Regex("\\p{Mn}+")
    private val reissue = Regex("\\b(remaster|remastered|anniversary|reissue)\\b", RegexOption.IGNORE_CASE)

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase().trim()

    /**
     * True for a track of a DJ mix ("Update (Mixed)" on "Africa Now: December 2026 (DJ Mix)"). Apple files each under the
     * artist and dates it by the mix, so it is neither a song of theirs nor a sign of when anything came out.
     */
    fun isMix(song: OnlineSong): Boolean = mixed.containsMatchIn(song.title) || mixed.containsMatchIn(song.album)

    /** 0: the song as it is, 1: a remix or a live take, 2: an instrumental or another altered version. */
    fun kind(title: String): Int = if (otherVersion.containsMatchIn(title)) 2 else if (remix.containsMatchIn(title)) 1 else 0

    fun isSingle(album: String): Boolean = single.containsMatchIn(album)

    /** True for a remaster or an anniversary copy, whose date is that of the new pressing. */
    fun isReissue(song: OnlineSong): Boolean = reissue.containsMatchIn(song.title) || reissue.containsMatchIn(song.album)

    /** True when two record names are the same record: a deluxe edition or a "- Single" suffix does not make another. */
    fun sameAlbum(a: String, b: String): Boolean = SongNames.title(a).let { it.isNotEmpty() && it == SongNames.title(b) }

    /** True when this copy sits on a compilation, a playlist or someone else's record, not on a record of [name]'s own. */
    fun onCompilation(song: OnlineSong, name: String = ""): Boolean {
        val by = fold(song.albumArtist)
        if (by.contains("various")) return true
        if (by.isNotEmpty() && name.isNotBlank() && !ArtistCredits.leads(song.albumArtist, name)) return true
        return collection.containsMatchIn(song.album)
    }

    /**
     * True when this copy may well be the wrong one, so that a search for the song itself is worth making.
     * [ownAlbums] are the ids of the artist's own records, and [album] is the record Deezer says the song is on.
     */
    fun doubtful(song: OnlineSong, name: String, ownAlbums: Set<Long>, album: String?): Boolean =
        kind(song.title) == 0 && (onCompilation(song, name) || isReissue(song) ||
            (song.albumId != 0L && ownAlbums.isNotEmpty() && song.albumId !in ownAlbums) ||
            (album != null && song.album.isNotEmpty() && !sameAlbum(song.album, album)))

    /**
     * The copy that stands for the song: the plain version, from the record Deezer names, else from a record that
     * is the artist's own and not a compilation, else the earliest. It is dated when the song first came out.
     */
    fun original(versions: List<OnlineSong>, name: String = "", ownAlbums: Set<Long> = emptySet(), album: String? = null): OnlineSong {
        val best = versions.minWithOrNull(compareBy<OnlineSong>(
            { kind(it.title) },
            { if (album != null && sameAlbum(it.album, album)) 0 else 1 },
            { if (onCompilation(it, name)) 1 else 0 },
            { if (ownAlbums.isNotEmpty() && it.albumId !in ownAlbums) 1 else 0 },
            { if (isSingle(it.album)) 1 else 0 },
            { it.released.ifEmpty { "9999-99-99" } }
        ))!!
        // A compilation or reissue must not make an old song look new.
        val plain = versions.filter { kind(it.title) == 0 && !onCompilation(it, name) }.map { it.released }.filter { it.isNotEmpty() }
        val any = versions.map { it.released }.filter { it.isNotEmpty() }
        return best.copy(released = plain.ifEmpty { any }.minOrNull().orEmpty())
    }

    /** Search answers repeat a song for every record it sits on; each is shown once, from its real record. Remixes stay apart. */
    fun collapse(songs: List<OnlineSong>): List<OnlineSong> =
        songs.groupBy { fold(it.title) + "|" + SongNames.artist(it.artist) }.values.map { original(it) }
}

/**
 * Tells new music from old music put out again. Apple dates a record by the day that copy of it went on sale, so a
 * concert tape from 1976, a remix, a film soundtrack of old hits or an anniversary box all carry a date of this year.
 */
internal object Repackages {
    private const val ALTERED = "live|remix|remixed|remixes|demo|remaster|remastered|mix|mash-?up|medley|acoustic|" +
        "instrumental|a ?cappella|sped[- ]?up|slowed|karaoke|track by track|commentary"
    /** Said in brackets or after a dash, so that a song called "Live Your Life" is not taken for a concert. */
    private val tag = Regex("[(\\[][^)\\]]*\\b($ALTERED)\\b[^)\\]]*[)\\]]|\\s-\\s.*\\b($ALTERED)\\b", RegexOption.IGNORE_CASE)
    private val record = Regex(
        "\\blive (at|from|in|on)\\b|\\bapple music live\\b|\\b(remixes|greatest hits|best of|essentials|anthology|anniversary|re-?issue|remaster(ed)?)\\b",
        RegexOption.IGNORE_CASE)
    private val filler = setOf("intro", "outro", "interlude", "skit")

    /** True for a remix, a live take, a demo, a remaster and the like. */
    fun altered(title: String): Boolean = tag.containsMatchIn(title)

    /** True when the name of the record already says that it is not new music. */
    fun named(album: String): Boolean = record.containsMatchIn(album) || altered(album)

    /**
     * True when most songs in [tracks] are old: there only as altered takes, or first out more than a year before
     * [released]. A year is allowed so that the singles sent ahead of a new album do not count against it, and a
     * song is counted once, so that its sped up copy does not. [first] is the earliest date known for each title.
     */
    fun mostlyOld(released: String, tracks: List<OnlineSong>, first: Map<String, String>): Boolean {
        if (tracks.isEmpty() || released.length < 10) return false
        val before = (released.take(4).toIntOrNull() ?: return false).minus(1).toString() + released.substring(4)
        val songs = tracks.groupBy { SongNames.title(it.title) }
        val old = songs.count { (title, copies) ->
            val known = (copies.map { it.released } + listOfNotNull(first[title].takeIf { title !in filler }))
                .filter { it.isNotEmpty() }.minOrNull()
            copies.all { altered(it.title) } || (known != null && known < before)
        }
        return old * 2 > songs.size
    }
}

/** Joins the answers of two stores to one search: what the listener's store sold, and what the wider US store knows. */
internal object StoreMerge {
    /**
     * [wider] sets the order, since it holds the most and Apple has ranked it by how well each song matches; a song also
     * in [home] is taken from [home], and a song only [home] has comes last. A song is the same in every store (same id).
     */
    fun songs(home: List<OnlineSong>, wider: List<OnlineSong>): List<OnlineSong> {
        if (wider.isEmpty()) return home
        val mine = home.filter { it.id != 0L }.associateBy { it.id }
        val seen = HashSet<Long>()
        val merged = ArrayList<OnlineSong>(wider.size + home.size)
        wider.forEach { if (it.id == 0L || seen.add(it.id)) merged.add(mine[it.id] ?: it) }
        home.forEach { if (it.id == 0L || seen.add(it.id)) merged.add(it) }
        return merged
    }
}

/**
 * Songs from Deezer's search, for what Apple's catalogue does not hold: a lot of East African music (a Ugandan song such
 * as "Sikiwa") is on Deezer and nowhere in Apple's. Deezer's search is loose, so only a song that answers every word the
 * listener typed (in its title, artist or record) is taken, and never one Apple already has.
 * These songs have no Apple artist id or store page; the artist is found by name and the preview is Deezer's.
 */
internal object DeezerSongs {
    /** The words that were typed, without the ones that only join a title and an artist ("sikiwa by fik") or describe the search ("lyrics"). */
    fun words(term: String): List<String> = SongRelevance.typedWords(term)

    /** True when the song answers every one of [wanted] in its title, artist or record (see [SongRelevance.tier]). */
    fun matches(song: OnlineSong, wanted: List<String>): Boolean = SongRelevance.tier(song, wanted) != null

    /** The songs of a Deezer search answer. Their ids are negative, so that none is taken for an Apple song. */
    fun songs(body: String): List<OnlineSong> = runCatching {
        objects(JSONObject(body).optJSONArray("data")).mapNotNull { o ->
            if (o.optString("type", "track") != "track") return@mapNotNull null
            val id = o.optLong("id")
            val title = o.optString("title", "")
            val artist = o.optJSONObject("artist")?.optString("name", "").orEmpty()
            if (id <= 0L || title.isEmpty() || artist.isEmpty()) return@mapNotNull null
            val record = o.optJSONObject("album")
            OnlineSong(-id, title, artist, 0L, record?.optString("title", "").orEmpty(),
                https(record?.optString("cover_medium", "").orEmpty()), https(o.optString("preview", "")), "", "", "")
        }
    }.getOrDefault(emptyList())

    /**
     * [apple] with the [deezer] songs that answer one of the typed [terms] and that Apple lacks put in after the Apple
     * songs that answer it, so that the song looked for is not buried under 200 loose matches. Unchanged when there are none.
     */
    fun place(apple: List<OnlineSong>, deezer: List<OnlineSong>, terms: List<String>): List<OnlineSong> {
        val wanted = terms.map { words(it) }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return apple
        fun answers(song: OnlineSong) = wanted.any { matches(song, it) }
        val known = apple.map { SongNames.key(it.title, it.artist) }.toSet()
        val extra = deezer.filter { answers(it) && SongNames.key(it.title, it.artist) !in known }
            .distinctBy { SongNames.key(it.title, it.artist) }
        if (extra.isEmpty()) return apple
        val (close, rest) = apple.partition { answers(it) }
        return close + extra + rest
    }
}

internal object ArtistShelves {
    private val otherVersion = Regex("\\b(instrumental|a ?cappella|sped[- ]?up|slowed|karaoke)\\b", RegexOption.IGNORE_CASE)
    private val single = Regex("\\s+-\\s+(single|ep)$", RegexOption.IGNORE_CASE)

    /** A single or an EP: Apple writes so in the name, but a record of one to three songs is one even when it does not. */
    fun isSingle(album: OnlineAlbum): Boolean = single.containsMatchIn(album.title) || album.songs in 1..3

    /** "single", "ep", or empty for an album: a single and an EP of the same name are two releases. */
    private fun kind(album: OnlineAlbum): String =
        single.find(album.title)?.groupValues?.get(1)?.lowercase() ?: if (album.songs in 1..3) "single" else ""

    /** True when [day] (yyyy-MM-dd) has come, or when there is no [today] to tell by. */
    private fun isOut(day: String, today: String) = today.isEmpty() || day.isEmpty() || day <= today

    /**
     * One entry per release, newest first. The editions of a release (a deluxe, a re-issue, "Song - Single" put out
     * again with more tracks) are one release and are dated when the first of them came out, under that edition's name.
     * A release that is still to come is not shown.
     */
    private fun shelf(albums: List<OnlineAlbum>, today: String): List<OnlineAlbum> =
        albums.groupBy { SongNames.title(it.title.replace(single, "")) to kind(it) }.values
            .map { editions ->
                val plain = editions.filter { !otherVersion.containsMatchIn(it.title) }.ifEmpty { editions }
                plain.filter { it.released.isNotEmpty() }.minByOrNull { it.released } ?: plain.first()
            }
            .filter { isOut(it.released, today) }
            .sortedByDescending { it.released }

    /** The ids of the records that are the artist's own, reissues and deluxe editions included. */
    fun ownAlbumIds(albums: List<OnlineAlbum>, name: String): Set<Long> =
        albums.filter { name.isBlank() || it.artist.isBlank() || ArtistCredits.leads(it.artist, name) }.map { it.id }.toSet()

    private fun isOwn(song: OnlineSong, artistId: Long, name: String): Boolean = when {
        name.isBlank() -> artistId <= 0L || song.artistId == artistId
        ArtistCredits.guestInTitle(song.title, name) -> false
        // Apple files a song under every artist on it; "Kool & The Gang & Burna Boy" is not Burna Boy's own song.
        // A page named for a whole credit ("A & B") owns the songs of A alone and of B alone that carry its record's id.
        else -> ArtistCredits.leads(song.artist, name) || (song.artistId == artistId && ArtistCredits.names(name, song.artist))
    }

    /** One entry per song, from its real record and dated when the song first came out. */
    private fun unique(songs: List<OnlineSong>, name: String, ownAlbums: Set<Long>, albumOf: Map<String, String>): List<OnlineSong> =
        songs.groupBy { SongNames.title(it.title) }.map { (title, versions) ->
            SongVersions.original(versions, name, ownAlbums, albumOf[title])
        }

    /**
     * [popular] arrives in Apple's order and [recent] adds new songs that are not popular yet. [ranks] is how
     * popular each title really is; songs it does not know keep their order after the ones it does. Only songs
     * the artist leads are hits, latest or more; songs they are a guest on are listed apart. [albumOf] is the record
     * each title is really on (Deezer's word), which tells the album from a compilation that holds the same song.
     */
    fun arrange(popular: List<OnlineSong>, recent: List<OnlineSong>, albums: List<OnlineAlbum>,
                artistId: Long = 0L, name: String = "", ranks: Map<String, Int> = emptyMap(),
                albumOf: Map<String, String> = emptyMap(), today: String = "",
                tracks: Map<Long, List<OnlineSong>> = emptyMap(), thisYear: String = ""): ArtistPage {
        // The tracks of a DJ mix are not songs of the artist, whatever Apple files them under.
        val (mine, guest) = (popular + recent).filterNot { SongVersions.isMix(it) }.partition { isOwn(it, artistId, name) }
        val named = albums.filter { name.isBlank() || it.artist.isBlank() || ArtistCredits.leads(it.artist, name) }
        // A song came out when its single did: an album copy of it can carry the later date of the album.
        val singled = named.filter { isSingle(it) && !otherVersion.containsMatchIn(it.title) && it.released.isNotEmpty() }
            .groupBy { SongNames.title(it.title.replace(single, "")) }.mapValues { entry -> entry.value.minOf { it.released } }
        val all = unique(mine, name, ownAlbumIds(albums, name), albumOf).map { song ->
            val first = singled[SongNames.title(song.title)]
            // Apple sometimes dates the track of a new single a few weeks before the single itself; the single is right.
            if (first != null && (song.released.isEmpty() || first < song.released || shortlyAfter(first, song.released)))
                song.copy(released = first) else song
        }
        // Latest means the newest songs that really came out: not a copy that only sits on a compilation (its date is
        // the compilation's), not an instrumental, and not one still to come.
        // New music only: old songs put out again keep their place in the lists below, under the day they first came out.
        val first = HashMap<String, String>()
        (mine.map { SongNames.title(it.title) to it.released } + singled.map { it.key to it.value })
            .filter { it.second.isNotEmpty() }
            .forEach { (title, day) -> first[title] = minOf(day, first[title] ?: day) }
        val again = albums.filter { album ->
            Repackages.named(album.title) || Repackages.mostlyOld(album.released, tracks[album.id].orEmpty(), first)
        }.map { it.id }.toSet()
        val out = all.filter {
            it.released.isNotEmpty() && isOut(it.released, today) && SongVersions.kind(it.title) < 2 &&
                (!SongVersions.onCompilation(it, name) || SongNames.title(it.title) in singled)
        }
        val genuine = out.filter {
            !Repackages.altered(it.title) && !Repackages.named(it.album) && !SongVersions.isReissue(it) &&
                (it.albumId !in again || SongNames.title(it.title) in singled)
        }
        // With [thisYear] (the app always gives it), "latest" is the artist's real new songs of this year, or nothing:
        // an artist with none this year has no latest songs, and falling back to the unfiltered list would show old
        // songs that were only put out again, dated by the day that copy went on sale. Without it (no clock) the
        // newest songs of any year are shown.
        val latest = (if (thisYear.isEmpty()) genuine.ifEmpty { out } else genuine.filter { it.released.startsWith(thisYear) })
            .sortedByDescending { it.released }.take(8)
        val hits = all.sortedByDescending { ranks[SongNames.title(it.title)] ?: -1 }.take(10)
        val shown = (latest + hits).map { SongNames.title(it.title) }.toSet()
        // A single or EP that another artist heads ("Shakira & Burna Boy") is that artist's; it is shown apart, not as the artist's own.
        val (collabs, own) = named.partition {
            name.isNotBlank() && it.artist.isNotBlank() && isSingle(it) && !ArtistCredits.headlines(it.artist, name)
        }
        val releases = shelf(own, today)
        val together = shelf(collabs, today)
        // A long record whose tracks were asked for and not given cannot be judged, nor opened, so it is passed over.
        // Apple gives no track list for some new singles, which still are new.
        // A single made with someone who is billed first is a release of this artist's too: without it the "newest"
        // shown can be months older than the songs listed right under it. Their own comes first on the same day.
        val fresh = (releases + together).sortedByDescending { it.released }
            .firstOrNull { it.id !in again && (it.songs <= 3 || tracks[it.id]?.isEmpty() != true) }
        // The newest song listed may sit on a record that the shelf dates earlier (songs added by a deluxe edition), or on
        // a single Apple leaves out of the artist's records. "Newest release" must never be older than the songs under it.
        val top = latest.firstOrNull()?.takeIf { it.albumId > 0 && it.albumId !in again }
        val behind = top?.takeIf { it.released > fresh?.released.orEmpty() }?.let { song ->
            named.firstOrNull { it.id == song.albumId }?.copy(released = song.released)
                ?: OnlineAlbum(song.albumId, song.album, song.artist, song.artUrl, "", song.released, 1)
                    .takeIf { SongVersions.isSingle(song.album) }
        }
        val real = behind ?: fresh
        // The newest release is the artist's latest real release, and it is shown only when it came out this year.
        val newest = if (thisYear.isEmpty()) real ?: releases.firstOrNull() else real?.takeIf { it.released.startsWith(thisYear) }
        return ArtistPage(
            latest, hits,
            all.filter { SongNames.title(it.title) !in shown }.take(40),
            releases,
            features = unique(guest, "", emptySet(), emptyMap()).take(20),
            collabs = together,
            newest = newest
        )
    }

    /** True when [later] (yyyy-MM-dd) is within six weeks after [day]. */
    private fun shortlyAfter(later: String, day: String): Boolean = runCatching {
        LocalDate.parse(later).toEpochDay() - LocalDate.parse(day).toEpochDay() in 1..45
    }.getOrDefault(false)

    /** The search result that is the artist called [name]: the same whole name first, then the same first name. */
    fun match(name: String, found: List<OnlineArtist>): OnlineArtist? {
        val wanted = SongNames.artist(name)
        return found.firstOrNull { ArtistNames.same(it.name, name) }
            ?: found.firstOrNull { SongNames.artist(it.name) == wanted }
            ?: found.firstOrNull()
    }
}

internal class OnlineMusic(
    private val http: HttpFetcher,
    private val cache: PageCache,
    private val now: () -> Long = System::currentTimeMillis,
    private val base: String = "https://itunes.apple.com",
    private val charts: String = "https://rss.marketingtools.apple.com",
    private val photos: String = "https://api.deezer.com",
    private val suggest: String = "https://suggestqueries.google.com"
) {
    private class Page(val body: String?, val code: Int, val stale: Boolean)

    /** A fresh saved answer, else a new one, else an old saved one. */
    private fun page(url: String, keepMs: Long, force: Boolean, valid: (String) -> Boolean): Page {
        val saved = cache.read(url)
        if (!force && saved != null && now() - saved.second in 0..keepMs) return Page(saved.first, 200, false)
        val answer = http.get(url)
        if (answer.code == 200 && valid(answer.body)) {
            cache.write(url, answer.body)
            return Page(answer.body, 200, false)
        }
        if (saved != null) return Page(saved.first, answer.code, true)
        return Page(null, answer.code, false)
    }

    private fun problem(code: Int): OnlineProblem = when (code) {
        -1 -> OnlineProblem.OFFLINE
        403, 429, 503 -> OnlineProblem.BUSY
        else -> OnlineProblem.UNAVAILABLE
    }

    private fun <T> failed(code: Int, country: String) = Loaded<T>(null, problem(code), false, country)

    /** Some countries have no store; those answer with 400 or 404 and get the US one instead. */
    private fun noStore(code: Int) = code == 400 || code == 404

    private class Chart(val songs: List<OnlineSong>?, val stale: Boolean, val code: Int)

    /** What one country is playing most. Never another country's list. */
    private fun mostPlayed(country: String, force: Boolean): Chart {
        val key = "most-played:$country"
        val saved = cache.read(key)
        val old = saved?.let { AppleMusicParser.chart(it.first) }
        if (!force && saved != null && old != null && now() - saved.second in 0..CHART_MS) return Chart(old, false, 200)
        var code = -1
        var empty = false
        // The long list sometimes times out on Apple's side while a shorter one answers at once.
        for (limit in intArrayOf(100, 50, 25)) {
            val answer = http.get("$charts/api/v2/${Urls.segment(country)}/music/most-played/$limit/songs.json")
            code = answer.code
            val songs = if (code == 200) AppleMusicParser.chart(answer.body) else null
            if (!songs.isNullOrEmpty()) {
                cache.write(key, answer.body)
                return Chart(songs, false, 200)
            }
            if (songs != null) empty = true
            // Apple answers 500, not 404, for most countries it keeps no chart for.
            if (noStore(code) || code == 429 || (code == 500 && !ChartStores.has(country))) break
        }
        if (old == null && (empty || noStore(code) || (code == 500 && !ChartStores.has(country))))
            return Chart(null, false, NO_CHART)
        return Chart(old, old != null, code)
    }

    /** The chart feed has no previews; the iTunes lookup adds them. Songs stay as they are if it fails. */
    private fun withPreviews(country: String, songs: List<OnlineSong>): List<OnlineSong> {
        val found = HashMap<Long, OnlineSong>()
        for (store in listOf(country, FALLBACK).distinct()) {
            val missing = songs.map { it.id }.filter { it > 0 && it !in found }
            if (missing.isEmpty()) break
            val url = "$base/lookup?id=${missing.joinToString(",")}&country=${Urls.encode(store)}"
            val answer = page(url, ARTIST_MS, false) { ItunesParser.songs(it) != null }
            // With no connection the second store would not answer either.
            if (answer.body == null && answer.code == -1) break
            val body = answer.body ?: continue
            ItunesParser.songs(body)?.forEach { found[it.id] = it }
        }
        return songs.map { s -> found[s.id]?.let { s.copy(previewUrl = it.previewUrl, album = it.album) } ?: s }
    }

    private fun combined(country: String, codes: List<String>, force: Boolean): Loaded<List<OnlineSong>> {
        val answers = fanOut.invokeAll(codes.map { code -> Callable { mostPlayed(code, force) } }, 30, TimeUnit.SECONDS)
            .mapNotNull { runCatching { it.get() }.getOrNull() }
        val got = answers.filter { it.songs != null }
        val codesFailed = answers.filter { it.songs == null || it.stale }.map { it.code }.filter { it != NO_CHART }
        // No connection explains the rest, whatever else went wrong.
        val worst = if (-1 in codesFailed) -1 else codesFailed.firstOrNull()
        // Too few countries would not be a fair picture of a continent or of the world.
        if (got.size < (codes.size / 3).coerceAtLeast(2))
            return failed(worst ?: -1, country)
        val songs = CombinedChart.merge(got.map { it.songs.orEmpty() })
        val stale = got.any { it.stale }
        return Loaded(withPreviews(country, songs), null, stale, country, got.size,
            if (stale) worst?.let(::problem) else null)
    }

    /** [genre] is Top hits, [ChartGenres.CONTINENT], [ChartGenres.INTERNATIONAL] or a genre number. */
    fun chart(country: String, genre: Int, force: Boolean = false): Loaded<List<OnlineSong>> {
        if (genre == ChartGenres.CONTINENT) {
            val region = Regions.of(country) ?: return Loaded(emptyList(), null, false, country)
            return combined(country, (listOf(country) + region.codes).distinct(), force)
        }
        if (genre == ChartGenres.INTERNATIONAL) return combined(country, Regions.world, force)
        val top = mostPlayed(country, force)
        val songs = top.songs
            ?: return if (top.code == NO_CHART) Loaded(emptyList(), null, false, country, noChart = true)
            else failed(top.code, country)
        val wanted = if (genre == ChartGenres.ALL.id) songs else songs.filter { genre in it.genres }
        return Loaded(withPreviews(country, wanted), null, top.stale, country,
            failure = if (top.stale) problem(top.code) else null)
    }

    private fun <T> list(country: String, path: String, keepMs: Long, force: Boolean,
                         parse: (String) -> List<T>?): Loaded<List<T>> {
        val url = "$base/$path&country=${Urls.encode(country)}"
        val page = page(url, keepMs, force) { parse(it) != null }
        val items = page.body?.let(parse)
        if (items == null && country != FALLBACK && noStore(page.code)) return list(FALLBACK, path, keepMs, force, parse)
        if (items == null) return failed(page.code, country)
        return Loaded(items, null, page.stale, country, failure = if (page.stale) problem(page.code) else null)
    }

    fun searchArtists(country: String, term: String, limit: Int = 6, force: Boolean = false): Loaded<List<OnlineArtist>> = list(
        country, "search?" + Urls.query("term" to term, "media" to "music", "entity" to "musicArtist", "limit" to "$limit"),
        SEARCH_MS, force, ItunesParser::artists)

    private class Profiles(val artists: List<OnlineArtist>, val own: Map<Long, List<OnlineSong>>)

    /**
     * Who the artists found really are, from the songs each recorded themselves (one question for all of them).
     * An artist record with no song of its own is dropped, unless that would leave nobody: Apple keeps many empty
     * records with the name of a real artist and a made up genre. Records of one artist are folded into one
     * ([ArtistRecords.distinct]). The genre of each is what its own songs mostly are.
     * A song that only features the artist is someone else's and says nothing about them.
     */
    private fun profiles(country: String, term: String, candidates: List<OnlineArtist>, found: List<OnlineSong>): Profiles {
        if (candidates.isEmpty()) return Profiles(emptyList(), emptyMap())
        val ids = candidates.map { it.id }.toSet()
        val asked = list(country, "lookup?id=${candidates.joinToString(",") { it.id.toString() }}&entity=song&limit=$OWN_SONGS",
            ARTIST_MS, false, ItunesParser::songs)
        val own = (asked.value.orEmpty() + found).filter { it.artistId in ids }
            .distinctBy { it.id to it.title }.groupBy { it.artistId }
        // When Apple could not be asked nobody can be ruled out.
        val real = if (asked.value != null) candidates.filter { own[it.id].orEmpty().isNotEmpty() } else emptyList()
        // Apple holds several records for one artist (same name, or a record per collaboration): each artist is shown once.
        val distinct = ArtistRecords.distinct(term, real.ifEmpty { candidates }, own)
        val kept = distinct.artists.take(ARTISTS_SHOWN)
        return Profiles(kept.map { it.copy(genre = ArtistGenres.pick(distinct.own[it.id].orEmpty(), it.genre)) }, distinct.own)
    }

    /**
     * A picture for every artist found. In this order: the artist's own photo (Deezer, and only when that Deezer
     * artist is shown to be the same person), then the cover of one of the artist's own songs. A song the artist
     * only features in is never used: it carries somebody else's cover. Best effort; it never fails the search.
     */
    private fun pictures(artists: List<OnlineArtist>, own: Map<Long, List<OnlineSong>>): Map<Long, String> {
        if (artists.isEmpty()) return emptyMap()
        val portraits = fanOut.invokeAll(artists.map { artist ->
            Callable { artist.id to deezerPhoto(artist.name, own[artist.id].orEmpty()) }
        }, 6, TimeUnit.SECONDS).mapNotNull { runCatching { it.get() }.getOrNull() }.toMap()
        val found = LinkedHashMap<Long, String>()
        for (artist in artists) {
            val cover = own[artist.id].orEmpty().firstOrNull { it.artUrl.isNotEmpty() }?.artUrl.orEmpty()
            val best = portraits[artist.id].orEmpty().ifEmpty { cover }
            if (best.isNotEmpty()) found[artist.id] = best
        }
        return found
    }

    /**
     * The Deezer photo of the artist called [name], or empty. Names are shared by many people, so a Deezer artist
     * is used only when its top songs include one of the artist's own songs [own]: a wrong face is worse than none.
     */
    private fun deezerPhoto(name: String, own: List<OnlineSong>): String = deezerMatch(name, own)?.first.orEmpty()

    /** The photo and top songs answer of the Deezer artist shown to be this one, or null. */
    private fun deezerMatch(name: String, own: List<OnlineSong>): Pair<String, String>? {
        val titles = own.map { SongNames.title(it.title) }.filter { it.length >= 3 }.toSet()
        if (titles.isEmpty()) return null
        val search = page("$photos/search/artist?" + Urls.query("q" to name, "limit" to "8"), PHOTO_MS, false) { ArtistPictures.valid(it) }
        val candidates = search.body?.let { ArtistPictures.candidates(name, it) }.orEmpty().take(3)
        for (candidate in candidates) {
            val top = page("$photos/artist/${candidate.id}/top?limit=50", PHOTO_MS, false) { ArtistPictures.valid(it) }
            val body = top.body ?: continue
            if (ArtistPictures.sharesASong(titles, body)) return candidate.picture to body
        }
        return null
    }

    /** Other copies of [song] by the same artist, from a search for the song itself. [by] is the artist as written on the page. */
    private fun copiesOf(store: String, song: OnlineSong, by: String): List<OnlineSong> {
        val term = SongNames.plainTitle(song.title) + " " + by.ifEmpty { song.artist }
        val found = list(store, "search?" + Urls.query("term" to term, "media" to "music", "entity" to "song", "limit" to "25"),
            ARTIST_MS, false, ItunesParser::songs).value.orEmpty()
        val title = SongNames.title(song.title)
        return found.filter { SongNames.title(it.title) == title && (it.artistId == song.artistId || ArtistNames.same(it.artist, song.artist)) }
    }

    /** The other copies of each of [songs], so that the one on the real record can be told. Best effort: a failure changes nothing. */
    private fun moreCopies(store: String, songs: List<OnlineSong>, by: String): List<OnlineSong> {
        if (songs.isEmpty()) return emptyList()
        return fanOut.invokeAll(songs.map { song -> Callable { copiesOf(store, song, by) } }, 8, TimeUnit.SECONDS)
            .mapNotNull { runCatching { it.get() }.getOrNull() }.flatten()
    }

    /**
     * The songs that match [term]. Apple takes the best matches of its whole catalogue first and only then leaves out
     * the ones not sold in [country], so a short answer from a small store (Uganda's gives 6 of 30 for "burna boy")
     * loses songs that exist. Ask for the most Apple gives, and add what the US store has that this store does not:
     * a preview and a cover work the same wherever the song is sold.
     */
    private fun songSearch(country: String, term: String, force: Boolean): Loaded<List<OnlineSong>> {
        val path = "search?" + Urls.query("term" to term, "media" to "music", "entity" to "song", "limit" to "$SEARCH_SONGS")
        val home = list(country, path, SEARCH_MS, force, ItunesParser::songs)
        val mine = home.value ?: return home
        if (country == FALLBACK) return home
        val wider = runCatching { list(FALLBACK, path, SEARCH_MS, force, ItunesParser::songs) }.getOrNull()?.value
            ?: return home
        return Loaded(StoreMerge.songs(mine, wider), home.problem, home.stale, home.country, failure = home.failure)
    }

    /**
     * What the listener most likely meant when what they typed is misspelt ("blinding lites"), or null when it needs no
     * correction or none can be told. Apple takes the words literally; YouTube does not, and this is how it feels to type
     * into it. The suggestion service is asked first; when it cannot say and nothing Apple found answers the typed words,
     * Deezer's fuzzier search is the second opinion. Best effort: a failure here only means the search goes on as typed.
     */
    private fun meant(term: String, found: List<OnlineSong>): String? {
        if (term.trim().length < 3) return null
        val url = "$suggest/complete/search?" + Urls.query("client" to "firefox", "ds" to "yt", "hl" to "en", "q" to term)
        val said = page(url, SEARCH_MS, false) { SearchCorrection.suggestions(it) != null }.body
            ?.let { SearchCorrection.suggestions(it) }?.let { SearchCorrection.fix(term, it) }
        if (said != null) return said.text.takeIf { said.changed }
        if (SearchCorrection.matches(term, found)) return null
        val tracks = page("$photos/search?" + Urls.query("q" to term, "limit" to "5"), SEARCH_MS, false) { ArtistPictures.valid(it) }
        val guess = tracks.body?.let { SearchCorrection.fromTracks(term, it) } ?: return null
        return guess.text.takeIf { guess.changed }
    }

    /** Songs matching [term] on Deezer, which holds music Apple does not. Best effort: a failure only means there are none. */
    private fun deezerSongs(term: String, force: Boolean): List<OnlineSong> {
        val wanted = DeezerSongs.words(term)
        if (wanted.isEmpty()) return emptyList()
        val answer = page("$photos/search?" + Urls.query("q" to wanted.joinToString(" "), "limit" to "50"),
            SEARCH_MS, force) { ArtistPictures.valid(it) }
        return answer.body?.let(DeezerSongs::songs).orEmpty()
    }

    fun search(country: String, term: String, force: Boolean = false): Loaded<SearchFound> {
        val artists = searchArtists(country, term, ARTIST_CANDIDATES, force)
        // With no connection there is no point in asking twice.
        if (artists.problem == OnlineProblem.OFFLINE || artists.problem == OnlineProblem.BUSY)
            return Loaded(null, artists.problem, false, country)
        val songs = songSearch(country, term, force)
        if (artists.value == null && songs.value == null) return Loaded(null, songs.problem, false, country)
        // What was typed may be misspelt. What the listener meant is searched as well and answers first.
        val meant = runCatching { meant(term, songs.value.orEmpty()) }.getOrNull()
        val meantSongs = meant?.let { songSearch(country, it, force) }
        val meantArtists = meant?.let { searchArtists(country, it, ARTIST_CANDIDATES, force) }
        val effective = meant ?: term
        val typed = listOfNotNull(term, meant).distinct()
        val abroad = runCatching { typed.flatMap { deezerSongs(it, force) } }.getOrDefault(emptyList())
        val found = DeezerSongs.place(meantSongs?.value.orEmpty() + songs.value.orEmpty(), abroad, typed)
        // The same song comes back once for every record it sits on; show it once, from its real record.
        var songList = SongRelevance.arrange(term, meant, SongVersions.collapse(found))
        val onCompilations = songList.filter {
            SongVersions.kind(it.title) == 0 && (SongVersions.onCompilation(it) || SongVersions.isReissue(it))
        }.take(SEARCH_COPIES)
        if (onCompilations.isNotEmpty()) {
            val extra = runCatching { moreCopies(songs.country, onCompilations, "") }.getOrDefault(emptyList())
            if (extra.isNotEmpty()) songList = SongRelevance.arrange(term, meant, SongVersions.collapse(found + extra))
        }
        val candidates = (meantArtists?.value.orEmpty() + artists.value.orEmpty()).distinctBy { it.id }
        // An artist called exactly what was typed comes before one found by guessing at the spelling: "Rema" is not "Remain".
        val asked = ArtistResults.answering(typed, candidates)
            .sortedByDescending { ArtistNames.same(it.name, term) }.take(ARTISTS_ASKED)
        val profile = runCatching { profiles(country, effective, asked, songList) }.getOrNull()
        val artistList = profile?.artists ?: asked.take(ARTISTS_SHOWN)
        val shown = SearchFound(artistList, songList,
            runCatching { pictures(artistList, profile?.own ?: emptyMap()) }.getOrDefault(emptyMap()))
        return Loaded(shown, null, artists.stale || songs.stale, songs.country, failure = artists.failure ?: songs.failure)
    }

    /** The artist called [name], from the records that have songs of their own; never just the first answer. */
    fun findArtist(country: String, name: String): Loaded<OnlineArtist> {
        val found = searchArtists(country, name, ARTIST_CANDIDATES)
        val all = found.value ?: return Loaded(null, found.problem, false, country)
        val asked = ArtistResults.relevant(name, all).take(ARTISTS_ASKED)
        val real = runCatching { profiles(country, name, asked, emptyList()) }.getOrNull()?.artists ?: asked
        val match = ArtistShelves.match(name, real)
            ?: return Loaded(null, OnlineProblem.UNAVAILABLE, false, found.country)
        return Loaded(match, null, found.stale, found.country)
    }

    fun artist(country: String, id: Long, force: Boolean = false, name: String = ""): Loaded<ArtistPage> {
        val lookup = "lookup?id=$id&entity=song&limit=200"
        val popular = list(country, lookup, ARTIST_MS, force, ItunesParser::songs)
        if (popular.value == null) return Loaded(null, popular.problem, false, popular.country)
        // Not sold in this country: the artist's page is still worth showing from the US store.
        if (popular.value.isEmpty() && popular.country != FALLBACK) return artist(FALLBACK, id, force, name)
        val store = popular.country
        // A name from a chart can be a whole credit ("A & B"); the artist's own record, in the same answer, is exact.
        val known = list(store, lookup, ARTIST_MS, false, ItunesParser::artists).value
            ?.firstOrNull { it.id == id }?.name ?: name
        // DJ mixes and compilations crowd Apple's newest list, so ask for plenty: the real new songs are among them.
        val recent = list(store, "lookup?id=$id&entity=song&limit=200&sort=recent", ARTIST_MS, force, ItunesParser::songs)
        val albums = list(store, "lookup?id=$id&entity=album&limit=200&sort=recent", ARTIST_MS, force, ItunesParser::albums)
        // A search by artist name comes back roughly most popular first, which a lookup by id does not.
        val searched = if (known.isEmpty()) emptyList() else {
            val ids = popular.value.map { it.id }.toSet()
            list(store, "search?" + Urls.query("term" to known, "media" to "music", "entity" to "song",
                "attribute" to "artistTerm", "limit" to "200"), ARTIST_MS, force, ItunesParser::songs)
                .value.orEmpty()
                // Someone else with the same name is not this artist.
                .filter {
                    it.artistId == id || it.id in ids ||
                        (!ArtistNames.same(it.artist, known) && ArtistCredits.names(it.artist, known))
                }
        }
        // Only the songs the artist recorded say who they are; a song that features them wears someone else's cover and genre.
        val own = (searched + popular.value + recent.value.orEmpty()).filter { it.artistId == id }.distinct()
        val match = if (known.isEmpty()) null else runCatching { deezerMatch(known, own) }.getOrNull()
        val ranks = match?.let { ArtistPictures.ranks(it.second) }.orEmpty()
        // The record Deezer says each song is on, which tells an album from a compilation of the same song.
        val onRecord = match?.let { ArtistPictures.albums(it.second) }.orEmpty()
        val today = today()
        val thisYear = year()
        var arranged = ArtistShelves.arrange(searched + popular.value, recent.value.orEmpty(), albums.value.orEmpty(),
            id, known, ranks, onRecord, today, thisYear = thisYear)
        // A song Apple only lists on a compilation is looked up by name, so that its real record, cover and year are found.
        val ownIds = ArtistShelves.ownAlbumIds(albums.value.orEmpty(), known)
        val doubtful = (arranged.hits + arranged.latest + arranged.more).distinctBy { it.id }
            .filter { SongVersions.doubtful(it, known, ownIds, onRecord[SongNames.title(it.title)]) }.take(COPIES_CHECKED)
        var extra = emptyList<OnlineSong>()
        if (doubtful.isNotEmpty()) {
            extra = runCatching { moreCopies(store, doubtful, known) }.getOrDefault(emptyList())
            if (extra.isNotEmpty()) arranged = ArtistShelves.arrange(searched + popular.value + extra, recent.value.orEmpty(),
                albums.value.orEmpty(), id, known, ranks, onRecord, today, thisYear = thisYear)
        }
        // The tracks of the newest releases show which of them are new music and which are old songs put out again.
        val check = ((arranged.albums.filterNot { Repackages.named(it.title) }.take(RELEASES_CHECKED) +
            arranged.collabs.filterNot { Repackages.named(it.title) }.take(COLLABS_CHECKED)).map { it.id } +
            arranged.latest.map { it.albumId }).filter { it > 0 }.distinct()
        val inside = if (check.isEmpty()) null else list(store,
            "lookup?id=${check.joinToString(",")}&entity=song&limit=200", ARTIST_MS, force, ItunesParser::songs).value
        if (inside != null) {
            val byRecord = inside.groupBy { it.albumId }
            arranged = ArtistShelves.arrange(searched + popular.value + extra, recent.value.orEmpty(), albums.value.orEmpty(),
                id, known, ranks, onRecord, today, check.associateWith { byRecord[it].orEmpty() }, thisYear)
        }
        val page = ArtistPage(arranged.latest, arranged.hits, arranged.more, arranged.albums,
            match?.first.orEmpty(), ArtistGenres.pick(own, ""), arranged.features, known, arranged.collabs, arranged.newest)
        return Loaded(page, null, popular.stale, store, failure = popular.failure)
    }

    /** Today as yyyy-MM-dd, with a day in hand so that a release dated today is not "still to come" in a time zone behind Apple's. */
    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() + 86_400_000L))

    /** This calendar year (yyyy): the newest release and the latest songs are shown only for music that came out in it. */
    private fun year(): String = SimpleDateFormat("yyyy", Locale.US).format(Date(System.currentTimeMillis()))

    fun albumSongs(country: String, albumId: Long): Loaded<List<OnlineSong>> =
        list(country, "lookup?id=$albumId&entity=song&limit=100", ARTIST_MS, false, ItunesParser::songs)

    private companion object {
        const val FALLBACK = "us"
        /** Artists asked for, so that dropping the ones with nothing to do with the search still leaves enough. */
        const val ARTIST_CANDIDATES = 10
        /** Artists whose songs are looked up, and the most that are shown. */
        const val ARTISTS_ASKED = 8
        const val ARTISTS_SHOWN = 6
        /** Songs asked for per artist when finding out what they play. */
        const val OWN_SONGS = 12
        /** Songs per artist page, and per search, that are looked up by name when they seem to sit on the wrong record. */
        const val COPIES_CHECKED = 8
        const val SEARCH_COPIES = 4
        /** Songs asked for in a search: the most Apple's search gives. Fewer lose songs that its own ranking puts below the first few dozen. */
        const val SEARCH_SONGS = 200
        /** Newest releases whose tracks are looked at (in one question) to tell new music from old. */
        const val RELEASES_CHECKED = 20
        /** Newest singles made with others that are looked at the same way. */
        const val COLLABS_CHECKED = 5
        /** Not an HTTP answer: this country has no chart. */
        const val NO_CHART = -2
        const val CHART_MS = 3L * 60 * 60 * 1000
        const val SEARCH_MS = 30L * 60 * 1000
        const val PHOTO_MS = 7L * 24 * 60 * 60 * 1000
        const val ARTIST_MS = 6L * 60 * 60 * 1000
        val fanOut = Executors.newFixedThreadPool(6, backgroundThreads("Auralis-charts"))
    }
}
