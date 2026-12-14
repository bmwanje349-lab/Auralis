package com.auralis

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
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
    val genres: Set<Int> = emptySet()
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
    val albums: List<OnlineAlbum>
) {
    val isEmpty get() = latest.isEmpty() && hits.isEmpty() && albums.isEmpty()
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

internal object ArtistPictures {
    /** A real Deezer artist photo has a 32 character hash in its address. Without one Deezer serves a grey default. */
    private val realPhoto = Regex("/artist/[0-9a-f]{32}/")

    /** True when [body] is a Deezer list answer, not an error page or a "quota exceeded" notice. */
    fun valid(body: String): Boolean = runCatching { JSONObject(body).optJSONArray("data") != null }.getOrDefault(false)

    /**
     * The photo of the artist called [name] in a Deezer artist search, or empty. Only an artist whose name is
     * the same is used (the best known one when several share it): a wrong face is worse than none.
     */
    fun fromDeezer(name: String, body: String): String = runCatching {
        val wanted = SongNames.artist(name)
        if (wanted.isEmpty()) return@runCatching ""
        val found = objects(JSONObject(body).optJSONArray("data")).filter { SongNames.artist(it.optString("name", "")) == wanted }
        found.sortedByDescending { it.optInt("nb_fan", 0) }
            .map { o ->
                listOf("picture_big", "picture_xl", "picture_medium").map { o.optString(it, "") }
                    .firstOrNull { it.startsWith("https://") && realPhoto.containsMatchIn(it) }.orEmpty()
            }
            .firstOrNull { it.isNotEmpty() }.orEmpty()
    }.getOrDefault("")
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
    private val base: String = "https://itunes.apple.com",
    private val charts: String = "https://rss.marketingtools.apple.com",
    private val photos: String = "https://api.deezer.com"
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

    /**
     * A picture for every artist found, whatever the songs found beside them. In this order: the artist's own
     * photo (Deezer, only when the name is unambiguous), the cover of one of the songs found by the same search,
     * then the cover of the artist's own newest songs. Everything here is best effort and never fails the search.
     */
    private fun pictures(country: String, artists: List<OnlineArtist>, songs: List<OnlineSong>): Map<Long, String> {
        if (artists.isEmpty()) return emptyMap()
        val sharedNames = artists.groupingBy { SongNames.artist(it.name) }.eachCount()
        val portraits = fanOut.invokeAll(artists.map { artist ->
            Callable {
                if ((sharedNames[SongNames.artist(artist.name)] ?: 0) > 1) artist.id to ""
                else artist.id to deezerPhoto(artist.name)
            }
        }, 4, TimeUnit.SECONDS).mapNotNull { runCatching { it.get() }.getOrNull() }.toMap()
        val found = LinkedHashMap<Long, String>()
        for (artist in artists) {
            val own = songs.firstOrNull { it.artistId == artist.id && it.artUrl.isNotEmpty() }?.artUrl.orEmpty()
            val best = portraits[artist.id].orEmpty().ifEmpty { own }
            if (best.isNotEmpty()) found[artist.id] = best
        }
        // The service allows only a few searches a minute, so only the first few artists may ask for their own cover.
        val missing = artists.filter { it.id !in found }.take(3)
        if (missing.isNotEmpty()) {
            fanOut.invokeAll(missing.map { artist ->
                Callable { artist.id to ownCover(country, artist.id) }
            }, 4, TimeUnit.SECONDS).mapNotNull { runCatching { it.get() }.getOrNull() }
                .forEach { (id, url) -> if (url.isNotEmpty()) found[id] = url }
        }
        return found
    }

    private fun deezerPhoto(name: String): String {
        val url = "$photos/search/artist?" + Urls.query("q" to name, "limit" to "8")
        val answer = page(url, PHOTO_MS, false) { ArtistPictures.valid(it) }
        return answer.body?.let { ArtistPictures.fromDeezer(name, it) }.orEmpty()
    }

    private fun ownCover(country: String, artistId: Long): String =
        list(country, "lookup?id=$artistId&entity=song&limit=5", ARTIST_MS, false, ItunesParser::songs)
            .value?.firstOrNull { it.artUrl.isNotEmpty() }?.artUrl.orEmpty()

    fun search(country: String, term: String, force: Boolean = false): Loaded<SearchFound> {
        val artists = searchArtists(country, term, force = force)
        // With no connection there is no point in asking twice.
        if (artists.problem == OnlineProblem.OFFLINE || artists.problem == OnlineProblem.BUSY)
            return Loaded(null, artists.problem, false, country)
        val songs = list(country, "search?" + Urls.query("term" to term, "media" to "music", "entity" to "song", "limit" to "30"),
            SEARCH_MS, force, ItunesParser::songs)
        if (artists.value == null && songs.value == null) return Loaded(null, songs.problem, false, country)
        val artistList = artists.value.orEmpty()
        val songList = songs.value.orEmpty()
        val shown = SearchFound(artistList, songList, runCatching { pictures(country, artistList, songList) }.getOrDefault(emptyMap()))
        return Loaded(shown, null, artists.stale || songs.stale, songs.country, failure = artists.failure ?: songs.failure)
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
        return Loaded(page, null, popular.stale, store, failure = popular.failure)
    }

    fun albumSongs(country: String, albumId: Long): Loaded<List<OnlineSong>> =
        list(country, "lookup?id=$albumId&entity=song&limit=100", ARTIST_MS, false, ItunesParser::songs)

    private companion object {
        const val FALLBACK = "us"
        /** Not an HTTP answer: this country has no chart. */
        const val NO_CHART = -2
        const val CHART_MS = 3L * 60 * 60 * 1000
        const val SEARCH_MS = 30L * 60 * 1000
        const val PHOTO_MS = 7L * 24 * 60 * 60 * 1000
        const val ARTIST_MS = 6L * 60 * 60 * 1000
        val fanOut = Executors.newFixedThreadPool(6) { r -> Thread(r, "Auralis-charts").apply { isDaemon = true } }
    }
}
