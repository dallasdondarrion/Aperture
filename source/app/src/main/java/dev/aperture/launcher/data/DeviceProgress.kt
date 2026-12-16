package dev.aperture.launcher.data

internal fun reconcileProgress(local: List<WatchItem>, remote: List<WatchItem>, limit: Int,
    finished: (String) -> Long): List<WatchItem> {
    val result = mutableListOf<WatchItem>()
    fun same(a: WatchItem, b: WatchItem): Boolean = a.isMovie == b.isMovie && when {
        !a.imdb.isNullOrBlank() && !b.imdb.isNullOrBlank() -> a.imdb == b.imdb
        a.tmdb != null && b.tmdb != null -> a.tmdb == b.tmdb
        else -> a.title.trim().equals(b.title.trim(), ignoreCase = true)
    }
    for (card in local + remote.filter { it.sortTime > 0 }.sortedBy { it.sortTime }) {
        val index = result.indexOfFirst { same(it, card) }
        if (index < 0) {
            if (card.nativePackage != null || !card.imdb.isNullOrBlank() || card in local) result.add(card)
            continue
        }
        val old = result[index]
        if (card.sortTime <= old.sortTime || card.sortTime <= 0L) continue
        if (card.upNext && (card.season < old.season ||
            (card.season == old.season && card.episode <= old.episode))) continue
        val id = card.imdb ?: old.imdb ?: continue
        result[index] = card.copy(imdb = id)
    }
    return result.filterNot { card ->
        card.isMovie && card.sortTime > 0 && maxOf(
            card.imdb?.let(finished) ?: 0L, card.tmdb?.let { finished("tmdb:$it") } ?: 0L
        ) >= card.sortTime
    }.sortedByDescending { it.sortTime }.take(limit)
}

internal fun animeEpisode(code: String?): Int? =
    code?.trim()?.let { Regex("(?i)(?:ep?)?([0-9]+)").matchEntire(it) }
        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
