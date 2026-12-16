package dev.aperture.launcher.data

import android.content.Context
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import dev.aperture.launcher.BuildConfig
import java.net.URLEncoder
import java.time.LocalDate
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject

/** Looks up artwork (backdrop, title logo, poster), runtimes and ids from TMDB, cached in memory. */
class Tmdb(private val key: String, private val context: Context) {
    data class Art(
        val backdrop: String?,
        val thumb: String?,
        val logo: String?,
        val poster: String?,
        val runtime: Int?,
        val overview: String? = null,
    )

    private val artCache = LruCache<String, Art>(128)
    private val episodeRuntimeCache = LruCache<String, Int>(256)
    private val findCache = LruCache<String, Int>(512)
    private val titleSearchCache = LruCache<String, Int>(256)

    val enabled: Boolean get() = key.isNotBlank()

    /** A v4 read-access token (starts with "eyJ") is sent as a header; a v3 api key goes in the URL. */
    private val isV4Token: Boolean get() = key.startsWith("eyJ")

    /** GETs a TMDB endpoint. [params] are already URL-encoded "name=value" pairs. Null unless TMDB answers 200. */
    private fun get(path: String, vararg params: String): JSONObject? {
        if (!enabled) return null
        val query = (params.toList() + if (isV4Token) emptyList() else listOf("api_key=$key")).joinToString("&")
        val url = "$API/$path" + if (query.isEmpty()) "" else "?$query"
        val headers = if (isV4Token) mapOf("Authorization" to "Bearer $key") else emptyMap()
        val (code, text) = runCatching { Http.call("GET", url, headers) }.getOrNull() ?: return null
        if (code != 200) return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    // Only store public release metadata. Rebuild cards from the current Simkl list.
    private val releases by lazy {
        context.getSharedPreferences("tmdb_releases_v1", Context.MODE_PRIVATE)
    }

    private data class Availability(val checked: Long, val id: Int, val imdb: String, val day: Long?) {
        fun encode() = "$checked|$id|$imdb|${day ?: "-"}"

        fun applyTo(card: WatchItem): WatchItem? {
            val date = day ?: return null
            if (imdb.isBlank() || date > LocalDate.now().toEpochDay()) return null
            return card.copy(tmdb = id, imdb = imdb, sortTime = date,
                season = if (card.isMovie) 0 else 1, episode = if (card.isMovie) 0 else 1)
        }

        companion object {
            fun read(value: Any?, now: Long): Availability? {
                val fields = (value as? String)?.split('|') ?: return null
                if (fields.size != 4) return null
                val checked = fields[0].toLongOrNull() ?: return null
                if (now - checked !in 0L until 21_600_000L) return null
                val id = fields[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
                val day = if (fields[3] == "-") null else fields[3].toLongOrNull() ?: return null
                return Availability(checked, id, fields[2], day)
            }
        }
    }

    private fun releaseKey(card: WatchItem, region: String): String {
        val type = if (card.isMovie) "movie" else "tv"
        return "$region/$type/${card.tmdb}/${card.imdb}/${card.tvdb}"
    }

    private fun fetchRelease(card: WatchItem, region: String): Availability? {
        val id = card.tmdb ?: find(card.isMovie, card.imdb, card.tvdb) ?: return null
        val type = if (card.isMovie) "movie" else "tv"
        val extras = if (card.isMovie) "release_dates,external_ids" else "external_ids"
        val info = get("$type/$id", "append_to_response=$extras,watch/providers") ?: return null
        val offers = info.obj("watch/providers")?.obj("results")?.obj(region)
        val streaming = listOf("flatrate", "ads", "free").any {
            (offers?.optJSONArray(it)?.length() ?: 0) > 0
        }
        fun date(raw: String?) = raw?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
        val released = if (card.isMovie) {
            val countries = info.obj("release_dates")?.optJSONArray("results") ?: JSONArray()
            val dates = mutableListOf<LocalDate>()
            for (i in 0 until countries.length()) {
                val country = countries.optJSONObject(i) ?: continue
                if (country.str("iso_3166_1") != region) continue
                val releases = country.optJSONArray("release_dates") ?: continue
                for (j in 0 until releases.length()) {
                    val r = releases.optJSONObject(j) ?: continue
                    if (r.optInt("type") == 4) date(r.str("release_date"))?.let { dates.add(it) }
                }
            }
            dates.minOrNull() ?: date(info.str("release_date"))?.takeIf { streaming }
        } else date(info.str("first_air_date"))?.takeIf { streaming }
        val imdb = card.imdb ?: info.obj("external_ids")?.str("imdb_id")
        return Availability(System.currentTimeMillis(), id, imdb.orEmpty(), released?.toEpochDay())
    }

    suspend fun releasedRow(candidates: List<WatchItem>, existing: List<WatchItem>, limit: Int): List<WatchItem> = coroutineScope {
        val region = if (java.util.TimeZone.getDefault().id == "America/Toronto") "CA"
            else java.util.Locale.getDefault().country.takeIf { it.length == 2 } ?: "CA"
        val found = mutableListOf<WatchItem>()
        val now = System.currentTimeMillis()
        val saved = releases.all
        val fresh = saved.mapNotNull { (k, v) -> Availability.read(v, now)?.let { k to it } }.toMap()
        val pending = candidates.filter { card ->
            val hit = fresh[releaseKey(card, region)]
            hit?.applyTo(card)?.let { found.add(it) }
            hit == null
        }
        val updates = mutableMapOf<String, Availability>()
        for ((index, batch) in pending.chunked(5).withIndex()) {
            if (index > 0 && batch.any { it.tmdb == null }) delay(100)
            batch.map { card -> async(kotlinx.coroutines.Dispatchers.IO) {
                fetchRelease(card, region)?.let { card to it }
            } }.awaitAll().filterNotNull().forEach { (card, entry) ->
                updates[releaseKey(card, region)] = entry
                entry.applyTo(card)?.let { found.add(it) }
            }
        }
        if (updates.isNotEmpty() || fresh.size != saved.size) {
            val keep = (fresh + updates).entries.sortedByDescending { it.value.checked }
                .take(1000).mapTo(mutableSetOf()) { it.key }
            val editor = releases.edit()
            for (k in saved.keys) if (k !in keep) editor.remove(k)
            for ((k, entry) in updates) if (k in keep) editor.putString(k, entry.encode())
            editor.apply()
        }
        val additions = found.filterNot { candidate ->
            existing.any { current ->
                current.isMovie == candidate.isMovie && (
                    current.key == candidate.key ||
                    (current.imdb != null && current.imdb == candidate.imdb) ||
                    (current.tmdb != null && current.tmdb == candidate.tmdb) ||
                    (current.imdb == null && current.tmdb == null &&
                        current.title.trim().equals(candidate.title.trim(), ignoreCase = true))
                )
            }
        }
        ContinueWatching.withArt(additions.sortedByDescending { it.sortTime }
            .distinctBy { it.isMovie to it.imdb }.take(limit), this@Tmdb)
    }

    fun art(isMovie: Boolean, id: Int): Art? {
        val type = if (isMovie) "movie" else "tv"
        artCache["$type:$id"]?.let { return it }
        val j = get("$type/$id", "append_to_response=images", "include_image_language=en,null") ?: return null
        val logo = bestLogo(j.obj("images")?.optJSONArray("logos"))
        val art = Art(
            // "original" is typically 3840x2160; Coil decodes it at the hero's size, so it stays sharp when the
            // 1080p UI is scaled up to the 4K panel.
            backdrop = j.str("backdrop_path")?.let { "$IMG/original$it" },
            thumb = j.str("backdrop_path")?.let { "$IMG/w780$it" },
            logo = logo?.let { "$IMG/original$it" }, // small PNGs; sharp on the 4K panel
            overview = j.str("overview"),
            poster = j.str("poster_path")?.let { "$IMG/w342$it" },
            runtime = typicalRuntime(isMovie, j),
        )
        artCache.put("$type:$id", art)
        return art
    }

    /** Top daily or weekly trending titles with backdrops, suitable for Home and Ambient backgrounds. */
    fun ambientTrending(window: String, movieCount: Int, showCount: Int): List<WatchItem> =
        trending(isMovie = true, limit = movieCount, window = window) +
            trending(
                isMovie = false,
                limit = showCount,
                excludedGenres = setOf(TV_NEWS, TV_REALITY, TV_TALK),
                window = window,
            )

    private fun trending(
        isMovie: Boolean,
        limit: Int,
        excludedGenres: Set<Int> = emptySet(),
        window: String = "day",
    ): List<WatchItem> {
        if (!enabled || limit <= 0) return emptyList()
        val media = if (isMovie) "movie" else "tv"
        val period = if (window == "week") "week" else "day"
        val found = ArrayList<WatchItem>(limit)
        val gameShowText = Regex("\\b(game show|quiz show|trivia show|late[- ]night)\\b", RegexOption.IGNORE_CASE)
        for (page in 1..4) {
            val results = get("trending/$media/$period", "language=en-US", "page=$page")
                ?.optJSONArray("results") ?: break
            for (i in 0 until results.length()) {
                val result = results.optJSONObject(i) ?: continue
                if (result.optBoolean("adult")) continue
                val genres = result.optJSONArray("genre_ids")
                if (genres != null && (0 until genres.length()).any { genres.optInt(it) in excludedGenres }) continue
                val title = result.str(if (isMovie) "title" else "name")?.takeIf { it.isNotBlank() } ?: continue
                if (!isMovie && gameShowText.containsMatchIn("$title ${result.str("overview").orEmpty()}")) continue
                val releaseDate = result.str(if (isMovie) "release_date" else "first_air_date")
                    ?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: continue
                if (releaseDate.isAfter(LocalDate.now())) continue
                val id = result.optInt("id", 0).takeIf { it > 0 } ?: continue
                val backdropPath = result.str("backdrop_path") ?: continue
                val posterPath = result.str("poster_path")
                found += WatchItem(
                    isMovie = isMovie,
                    title = title,
                    traktId = null,
                    imdb = null,
                    tmdb = id,
                    backdrop = "$IMG/original$backdropPath",
                    thumb = "$IMG/w780$backdropPath",
                    poster = posterPath?.let { "$IMG/w342$it" },
                    isTrending = true,
                    overview = result.str("overview")?.takeIf { it.isNotBlank() },
                    releaseYear = releaseDate.year.toString(),
                )
                if (found.size == limit) return found
            }
        }
        return found
    }

    /** Minutes for one episode of [season]/[episode] of the show [tvId], or null if TMDB has none. */
    fun episodeRuntime(tvId: Int, season: Int, episode: Int): Int? {
        if (season <= 0 || episode <= 0) return null
        val cacheKey = "$tvId:$season:$episode"
        episodeRuntimeCache[cacheKey]?.let { return it }
        val runtime = get("tv/$tvId/season/$season/episode/$episode")
            ?.optInt("runtime", 0)?.takeIf { it > 0 } ?: return null
        episodeRuntimeCache.put(cacheKey, runtime)
        return runtime
    }

    /** TMDB id for an IMDb (or TVDB) id, via TMDB's /find. Cached; null when TMDB doesn't know it. */
    fun find(isMovie: Boolean, imdb: String?, tvdb: Int?): Int? {
        val (source, ext) = when {
            imdb != null -> "imdb_id" to imdb
            tvdb != null && !isMovie -> "tvdb_id" to tvdb.toString()
            else -> return null
        }
        val cacheKey = "$isMovie:$source:$ext"
        findCache[cacheKey]?.let { return it }
        val results = get("find/$ext", "external_source=$source")
            ?.optJSONArray(if (isMovie) "movie_results" else "tv_results") ?: return null
        val id = results.optJSONObject(0)?.int("id") ?: return null
        findCache.put(cacheKey, id)
        return id
    }

    /** Finds a TMDB movie or TV id by exact title match (ignoring case and punctuation). Cached. */
    fun search(isMovie: Boolean, title: String): Int? {
        if (title.isBlank()) return null
        val type = if (isMovie) "movie" else "tv"
        val cacheKey = "$type:${title.trim().lowercase()}"
        titleSearchCache[cacheKey]?.let { return it }
        val query = URLEncoder.encode(title.trim(), "UTF-8")
        val results = get("search/$type", "query=$query")?.optJSONArray("results") ?: return null
        val wanted = normalize(title)
        for (i in 0 until results.length()) {
            val hit = results.optJSONObject(i) ?: continue
            val hitTitle = hit.str(if (isMovie) "title" else "name") ?: continue
            if (normalize(hitTitle) != wanted) continue
            val id = hit.int("id") ?: continue
            titleSearchCache.put(cacheKey, id)
            return id
        }
        return null
    }

    private fun normalize(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }

    /** Best-rated English PNG logo (SVGs can't be drawn without an extra decoder), else any PNG. */
    private fun bestLogo(logos: JSONArray?): String? {
        if (logos == null) return null
        for (englishOnly in listOf(true, false)) {
            var best = -1.0
            var path: String? = null
            for (i in 0 until logos.length()) {
                val l = logos.getJSONObject(i)
                val file = l.str("file_path") ?: continue
                if (!file.endsWith(".png")) continue
                if (englishOnly && l.str("iso_639_1") != "en") continue
                val score = l.optDouble("vote_average", 0.0) + l.optInt("vote_count", 0) * 0.01
                if (score > best) { best = score; path = file }
            }
            if (path != null) return path
        }
        return null
    }

    /** A movie's runtime, or a show's usual episode length, in minutes. */
    private fun typicalRuntime(isMovie: Boolean, j: JSONObject): Int? =
        if (isMovie) {
            j.optInt("runtime", 0).takeIf { it > 0 }
        } else {
            j.optJSONArray("episode_run_time")?.let { minutes ->
                (0 until minutes.length()).map { minutes.optInt(it) }.firstOrNull { it > 0 }
            }
        }

    companion object {
        private var current: Tmdb? = null

        @Synchronized
        fun forDevice(context: Context): Tmdb {
            val prefs = context.getSharedPreferences("veil", Context.MODE_PRIVATE)
            val key = prefs.getString("tmdb_device_key", null) ?: BuildConfig.TMDB_KEY
            return current?.takeIf { it.key == key } ?: Tmdb(key, context.applicationContext).also { current = it }
        }

        private const val API = "https://api.themoviedb.org/3"
        private const val IMG = "https://image.tmdb.org/t/p"
        private const val TV_NEWS = 10763
        private const val TV_REALITY = 10764
        private const val TV_TALK = 10767
    }
}
