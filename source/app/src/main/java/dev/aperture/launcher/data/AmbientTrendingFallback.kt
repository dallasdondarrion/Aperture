package dev.aperture.launcher.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shares the configured daily or weekly trending pool between Home and Aperture Ambient. */
object AmbientTrendingFallback {
    private const val CACHE_MS = 6 * 60 * 60 * 1000L

    private val lock = Mutex()
    private var cachedClient: Tmdb? = null

    suspend fun load(client: Tmdb, window: String, movieCount: Int, showCount: Int): List<WatchItem> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            lock.withLock {
                val now = System.currentTimeMillis()
                val key = "$window:$movieCount:$showCount"
                if (cachedClient === client && ApertureCache.ambientTrendingKey == key && now - ApertureCache.ambientTrendingAt < CACHE_MS) {
                    return@withLock ApertureCache.ambientTrending
                }
                runCatching { client.ambientTrending(window, movieCount, showCount) }
                    .getOrDefault(emptyList())
                    .also {
                        cachedClient = client
                        ApertureCache.ambientTrending = it
                        ApertureCache.ambientTrendingKey = key
                        ApertureCache.ambientTrendingAt = now
                    }
            }
        }
}
