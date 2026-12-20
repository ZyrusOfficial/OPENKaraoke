package com.openkaraoke.catalog

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Loads and caches the slim catalog index (format v1).
 *
 * Source of truth is the `catalog` GitHub release:
 *
 *     index.meta.json  (258 B)  fetched first: carries sha256 of index.json.gz
 *     index.json.gz    (~800 KB) fetched only when the sha differs from cache
 *
 * Cold start with a warm cache parses from disk and touches no network; a
 * re-import flips the sha and pulls the new ~800 KB exactly once. When the
 * network is down, the cached index still serves (stale is better than no
 * catalog at a party).
 *
 * Threading: [awaitIndex] is the suspend entry point (Dispatchers.IO inside);
 * everything else is blocking and must be called off the main thread.
 */
class CatalogRepository(context: Context) {

    private val appContext = context.applicationContext
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val dir: File = File(appContext.cacheDir, "catalog").apply { mkdirs() }
    private val indexGzFile = File(dir, "index.json.gz")
    private val metaFile = File(dir, "index.meta.json")

    private val lock = Any()
    @Volatile private var index: CatalogIndex? = null

    /**
     * Network attempts for the index meta are rate-limited per session: a dead or
     * hanging network otherwise re-pays connect/read timeouts on *every* search
     * (10 s + 30 s each) while [index] stays null — the "search is slow" trap.
     * The disk cache still serves instantly inside the window.
     */
    @Volatile private var lastNetAttemptMs = 0L
    private val netRetryIntervalMs = 60_000L

    /** Already-parsed index, or null (never blocks, never networks). */
    fun loadedIndex(): CatalogIndex? = index

    suspend fun awaitIndex(): CatalogIndex? = withContext(Dispatchers.IO) { ensureIndex() }

    /** Blocking load with the disk/network strategy described on the class. */
    fun ensureIndex(): CatalogIndex? {
        index?.let { return it }
        synchronized(lock) {
            index?.let { return it }

            val cachedMeta = metaFile.takeIf { it.exists() }?.readText(Charsets.UTF_8)
            val cachedSha = if (indexGzFile.exists()) sha256Hex(indexGzFile.readBytes()) else null

            // 1. Network meta (best effort) decides whether the cache is current —
            // at most once per netRetryIntervalMs while nothing is loaded, so a bad
            // network can never turn every search into a 40-second timeout wait.
            val now = System.currentTimeMillis()
            val remoteMeta = if (now - lastNetAttemptMs >= netRetryIntervalMs) {
                lastNetAttemptMs = now
                runCatching { httpGet(META_URL) }.getOrNull()?.toString(Charsets.UTF_8)
            } else {
                null
            }
            val remoteSha = remoteMeta?.let { metaSha(it) }

            val parsed = when {
                remoteSha != null && cachedSha == remoteSha && cachedSha != null ->
                    parseCached() // cache current - the normal warm path
                remoteSha != null -> {
                    // Cache stale (or absent): pull the gz the meta promises.
                    val gz = runCatching { httpGet(INDEX_GZ_URL) }.getOrNull()
                    if (gz != null) {
                        val actual = sha256Hex(gz)
                        if (actual != remoteSha) {
                            null // release changed under us; retry next call
                        } else {
                            indexGzFile.writeBytes(gz)
                            if (remoteMeta != null) metaFile.writeText(remoteMeta, Charsets.UTF_8)
                            parse(gz)
                        }
                    } else {
                        parseCached() // network lost mid-refresh: serve stale
                    }
                }
                else -> parseCached() // no network at all: cached or nothing
            }

            if (parsed != null) index = parsed
            return parsed
        }
    }

    private fun parseCached(): CatalogIndex? =
        if (indexGzFile.exists()) runCatching { parse(indexGzFile.readBytes()) }.getOrNull() else null

    private fun parse(gzBytes: ByteArray): CatalogIndex? = runCatching {
        val json = gunzip(gzBytes)
        CatalogIndex.parse(json)
    }.getOrNull()

    private fun httpGet(url: String): ByteArray {
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for $url")
            return resp.body?.bytes() ?: throw IllegalStateException("empty body for $url")
        }
    }

    private fun metaSha(metaJson: String): String? =
        Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\"").find(metaJson)?.groupValues?.get(1)

    companion object {
        const val RELEASE_BASE =
            "https://github.com/ZyrusOfficial/OPENKaraoke/releases/download/catalog"
        const val INDEX_GZ_URL = "$RELEASE_BASE/index.json.gz"
        const val META_URL = "$RELEASE_BASE/index.meta.json"
        const val SOUND_FONT_URL = "$RELEASE_BASE/basic.ksf"
        /** APK-internal copy of the same file; CI populates app/src/main/assets. */
        const val SOUND_FONT_ASSET = "basic.ksf"

        fun gunzip(bytes: ByteArray): ByteArray {
            val inp = java.util.zip.GZIPInputStream(bytes.inputStream())
            return inp.use { it.readBytes() }
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
