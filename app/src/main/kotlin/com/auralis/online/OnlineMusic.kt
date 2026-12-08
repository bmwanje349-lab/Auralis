package com.auralis

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

// The online Music page: charts per country and genre, artist search and artist pages.
// Everything here is plain Kotlin so it can be tested without a phone. Data comes from Apple's
// public iTunes chart feeds and Search API, which need no account and no key.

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
    val released: String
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

internal class SearchFound(val artists: List<OnlineArtist>, val songs: List<OnlineSong>)

internal class ArtistPage(
    val latest: List<OnlineSong>,
    val hits: List<OnlineSong>,
    val more: List<OnlineSong>,
    val albums: List<OnlineAlbum>
) {
    val isEmpty get() = latest.isEmpty() && hits.isEmpty() && albums.isEmpty()
}

internal enum class OnlineProblem { OFFLINE, BUSY, UNAVAILABLE }

/**
 * [value] is null only when there is a [problem]. [stale] means an older saved copy is being shown
 * because a fresh one could not be fetched. [country] is the store the answer really came from.
 */
internal class Loaded<T>(val value: T?, val problem: OnlineProblem?, val stale: Boolean, val country: String)

/** Saved answers, so the page opens at once and still works without a connection. */
internal interface PageCache {
    /** The saved text and when it was saved, or null. */
    fun read(key: String): Pair<String, Long>?
    fun write(key: String, body: String)
}

internal class ChartGenre(val id: Int, val name: String)

internal object ChartGenres {
    val ALL = ChartGenre(0, "Top hits")
    private val african = ChartGenre(1203, "African")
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

    private val standard = listOf(pop, hipHop, rnb, dance, rock, country, african, latin, reggae, gospel, electronic, kpop, jazz, classical)

    private val africa = ("ao bf bj bw cd cg ci cm cv dz eg et ga gh gm gn gw ke lr ly ma mg ml mr mu mw mz na ne ng rw sc sl " +
        "sn st sz td tn tz ug za zm zw").split(' ').toSet()
    private val latinWorld = "ar bo br cl co cr do ec es gt hn mx ni pa pe py sv uy ve".split(' ').toSet()

    /** The genres in the order that suits listeners in [code]. "Top hits" is always first. */
    fun forCountry(code: String): List<ChartGenre> {
        val first = when (code.lowercase()) {
            in africa -> listOf(african, gospel, hipHop, reggae, rnb, pop, dance)
            in latinWorld -> listOf(latin, pop, hipHop, dance, rock)
            "kr" -> listOf(kpop, pop, hipHop, rnb)
            "jm", "tt", "bb" -> listOf(reggae, hipHop, rnb, gospel, pop)
            else -> emptyList()
        }
        return listOf(ALL) + (first + standard).distinct()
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

    /** Countries offered when someone wants to look at another chart. */
    val choices = ("ae ar at au be br ca cd ch ci cl cm co cz de dk dz eg es et fi fr gb gh gr hk hu id ie il in it jm jp " +
        "ke kr ma mx my mz ng nl no nz pe ph pk pl pt ro rw sa se sg sn th tr tz ua ug us vn za zm zw").split(' ')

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

internal object ItunesParser {
    private fun JSONObject.label(name: String): String = optJSONObject(name)?.optString("label", "").orEmpty()

    /** A value that is an array when there are several and a plain object when there is one. */
    private fun many(value: Any?): List<JSONObject> = when (value) {
        is JSONArray -> (0 until value.length()).mapNotNull { value.optJSONObject(it) }
        is JSONObject -> listOf(value)
        else -> emptyList()
    }

    private val trailingId = Regex("/(?:id)?(\\d{3,})(?:\\?|$)")

    private fun day(date: String): String = if (date.length >= 10 && date[4] == '-') date.substring(0, 10) else ""

    private fun https(url: String): String = if (url.startsWith("https://")) url else ""

    /** The "top songs" feed of one country, best first. Null when the text is not that feed. */
    fun chart(body: String): List<OnlineSong>? = runCatching {
        val feed = JSONObject(body).getJSONObject("feed")
        many(feed.opt("entry")).mapNotNull { entry ->
            val title = entry.label("im:name")
            if (title.isEmpty()) return@mapNotNull null
            var preview = ""
            var page = ""
            for (link in many(entry.opt("link"))) {
                val a = link.optJSONObject("attributes") ?: continue
                val href = https(a.optString("href", ""))
                if (a.optString("rel") == "enclosure" || a.optString("im:assetType") == "preview") preview = href
                else if (page.isEmpty()) page = href
            }
            val artistLink = entry.optJSONObject("im:artist")?.optJSONObject("attributes")?.optString("href", "").orEmpty()
            val pictures = many(entry.opt("im:image"))
            OnlineSong(
                id = entry.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id")?.toLongOrNull() ?: 0L,
                title = title,
                artist = entry.label("im:artist"),
                artistId = trailingId.find(artistLink)?.groupValues?.get(1)?.toLongOrNull() ?: 0L,
                album = entry.optJSONObject("im:collection")?.label("im:name").orEmpty(),
                artUrl = https(pictures.lastOrNull()?.optString("label", "").orEmpty()),
                previewUrl = preview,
                storeUrl = page,
                genre = entry.optJSONObject("category")?.optJSONObject("attributes")?.optString("label", "").orEmpty(),
                released = day(entry.label("im:releaseDate"))
            )
        }
    }.getOrNull()

    private fun results(body: String): List<JSONObject>? = runCatching {
        many(JSONObject(body).getJSONArray("results"))
    }.getOrNull()

    fun songs(body: String): List<OnlineSong>? = results(body)?.mapNotNull { o ->
        if (o.optString("wrapperType") != "track" || o.optString("kind") != "song") return@mapNotNull null
        OnlineSong(
            o.optLong("trackId"), o.optString("trackName", ""), o.optString("artistName", ""), o.optLong("artistId"),
            o.optString("collectionName", ""), https(o.optString("artworkUrl100", "")), https(o.optString("previewUrl", "")),
            https(o.optString("trackViewUrl", "")), o.optString("primaryGenreName", ""), day(o.optString("releaseDate", ""))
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

internal object ArtistShelves {
    /**
     * [popular] arrives in Apple's popularity order and gives the greatest hits; [recent] adds new songs
     * that are not popular yet. The same song released twice is shown once.
     */
    fun arrange(popular: List<OnlineSong>, recent: List<OnlineSong>, albums: List<OnlineAlbum>): ArtistPage {
        val unique = LinkedHashMap<String, OnlineSong>()
        for (song in popular + recent) unique.putIfAbsent(SongNames.title(song.title), song)
        val all = unique.values.toList()
        val latest = all.filter { it.released.isNotEmpty() }.sortedByDescending { it.released }.take(8)
        val hits = all.take(10)
        val shown = (latest + hits).map { SongNames.title(it.title) }.toSet()
        return ArtistPage(
            latest, hits,
            all.filter { SongNames.title(it.title) !in shown }.take(40),
            albums.distinctBy { it.title.lowercase() }.sortedByDescending { it.released }
        )
    }

    /** The search result that is the artist called [name]. */
    fun match(name: String, found: List<OnlineArtist>): OnlineArtist? {
        val wanted = SongNames.artist(name)
        return found.firstOrNull { SongNames.artist(it.name) == wanted } ?: found.firstOrNull()
    }
}

internal class OnlineMusic(
    private val http: HttpFetcher,
    private val cache: PageCache,
    private val now: () -> Long = System::currentTimeMillis,
    private val base: String = "https://itunes.apple.com"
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

    fun chart(country: String, genre: Int, force: Boolean = false): Loaded<List<OnlineSong>> {
        val filter = if (genre > 0) "genre=$genre/" else ""
        val url = "$base/${Urls.segment(country)}/rss/topsongs/limit=50/${filter}json"
        val page = page(url, CHART_MS, force) { ItunesParser.chart(it) != null }
        val songs = page.body?.let { ItunesParser.chart(it) }
        val empty = songs != null && songs.isEmpty() && genre == 0
        if (country != FALLBACK && (empty || (songs == null && noStore(page.code)))) return chart(FALLBACK, genre, force)
        if (songs == null) return failed(page.code, country)
        return Loaded(songs, null, page.stale, country)
    }

    private fun <T> list(country: String, path: String, keepMs: Long, force: Boolean,
                         parse: (String) -> List<T>?): Loaded<List<T>> {
        val url = "$base/$path&country=${Urls.encode(country)}"
        val page = page(url, keepMs, force) { parse(it) != null }
        val items = page.body?.let(parse)
        if (items == null && country != FALLBACK && noStore(page.code)) return list(FALLBACK, path, keepMs, force, parse)
        if (items == null) return failed(page.code, country)
        return Loaded(items, null, page.stale, country)
    }

    fun searchArtists(country: String, term: String, limit: Int = 6): Loaded<List<OnlineArtist>> = list(
        country, "search?" + Urls.query("term" to term, "media" to "music", "entity" to "musicArtist", "limit" to "$limit"),
        SEARCH_MS, false, ItunesParser::artists)

    fun search(country: String, term: String): Loaded<SearchFound> {
        val artists = searchArtists(country, term)
        // With no connection there is no point in asking twice.
        if (artists.problem == OnlineProblem.OFFLINE || artists.problem == OnlineProblem.BUSY)
            return Loaded(null, artists.problem, false, country)
        val songs = list(country, "search?" + Urls.query("term" to term, "media" to "music", "entity" to "song", "limit" to "30"),
            SEARCH_MS, false, ItunesParser::songs)
        if (artists.value == null && songs.value == null) return Loaded(null, songs.problem, false, country)
        return Loaded(SearchFound(artists.value.orEmpty(), songs.value.orEmpty()), null, artists.stale || songs.stale, songs.country)
    }

    fun artist(country: String, id: Long, force: Boolean = false): Loaded<ArtistPage> {
        val popular = list(country, "lookup?id=$id&entity=song&limit=100", ARTIST_MS, force, ItunesParser::songs)
        if (popular.value == null) return Loaded(null, popular.problem, false, popular.country)
        // Not sold in this country: the artist's page is still worth showing from the US store.
        if (popular.value.isEmpty() && popular.country != FALLBACK) return artist(FALLBACK, id, force)
        val store = popular.country
        val recent = list(store, "lookup?id=$id&entity=song&limit=40&sort=recent", ARTIST_MS, force, ItunesParser::songs)
        val albums = list(store, "lookup?id=$id&entity=album&limit=60&sort=recent", ARTIST_MS, force, ItunesParser::albums)
        val page = ArtistShelves.arrange(popular.value, recent.value.orEmpty(), albums.value.orEmpty())
        return Loaded(page, null, popular.stale, store)
    }

    fun albumSongs(country: String, albumId: Long): Loaded<List<OnlineSong>> =
        list(country, "lookup?id=$albumId&entity=song&limit=100", ARTIST_MS, false, ItunesParser::songs)

    private companion object {
        const val FALLBACK = "us"
        const val CHART_MS = 3L * 60 * 60 * 1000
        const val SEARCH_MS = 30L * 60 * 1000
        const val ARTIST_MS = 6L * 60 * 60 * 1000
    }
}
