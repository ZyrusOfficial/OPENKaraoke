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
 *     index.meta.json  (258 B)  carries the sha256 of index.json.gz
 *     index.json.gz    (~800 KB) the index itself
 *
 * Serving and refreshing are deliberately split, because a search must never
 * wait on the network:
 *
 *  - [ensureIndex] serves from memory, then the disk cache, then the seed CI
 *    bundles into APK assets (first launch is instant and offline), and only
 *    falls back to a synchronous *parallel* meta+gz download when none of
 *    those exist - a local dev build without the seed.
 *  - [refresh] runs once per app open on the high-priority prefetch thread:
 *    a rate-limited 258 B meta check, a gz pull only when the release sha
 *    moved, then a swap. The download happens outside the serve lock, so a
 *    refresh in flight never stalls a search.
 *
 * Threading: [awaitIndex] is the suspend entry point (Dispatchers.IO inside);
 * [ensureIndex] and [refresh] are blocking and must run off the main thread.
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
     * Network attempts are rate-limited per session: a dead or hanging network
     * otherwise re-pays connect/read timeouts on *every* attempt (10 s + 30 s
     * each) while nothing is loaded - the "search is slow" trap. Shared by the
     * cold load and [refresh].
     */
    @Volatile private var lastNetAttemptMs = 0L
    private val netRetryIntervalMs = 60_000L

    /** sha256 of the APK-bundled seed, computed once (null when no seed ships). */
    private val seedSha: String? by lazy {
        runCatching {
            appContext.assets.open(SEED_ASSET).use { sha256Hex(it.readBytes()) }
        }.getOrNull()
    }

    /** Already-parsed index, or null (never blocks, never networks). */
    fun loadedIndex(): CatalogIndex? = index

    suspend fun awaitIndex(): CatalogIndex? = withContext(Dispatchers.IO) { ensureIndex() }

    /**
     * Serve path: memory -> disk -> APK seed -> (only when all three are
     * missing) a synchronous parallel pull of meta+gz. Never touches the
     * network while a local copy exists; freshness is [refresh]'s job.
     */
    fun ensureIndex(): CatalogIndex? {
        index?.let { return it }
        synchronized(lock) {
            index?.let { return it }

            // 1. Disk cache: the normal path from the second app open on.
            if (indexGzFile.exists()) {
                runCatching { parse(indexGzFile.readBytes()) }.getOrNull()?.let { parsed ->
                    index = parsed
                    return parsed
                }
                // Unreadable/corrupt: fall through - seed or refresh repairs it.
            }

            // 2. APK seed (CI hash-verifies it against the release meta): the
            // first launch serves instantly, offline. Copy to disk so later
            // opens skip the asset read entirely.
            seedBytes()?.let { bytes ->
                runCatching { parse(bytes) }.getOrNull()?.let { parsed ->
                    runCatching { indexGzFile.writeBytes(bytes) }
                    index = parsed
                    return parsed
                }
            }

            // 3. Nothing local at all (local dev build without the seed): pull
            // it now. Both release URLs are known up front, so meta and gz are
            // fetched in parallel - one round trip instead of two.
            return coldLoad()?.also { index = it }
        }
    }

    /**
     * Background freshness check - called once per app open by the prefetch
     * thread, never by a search. The gz download runs outside [lock]; only the
     * final write + swap is serialized against [ensureIndex].
     */
    fun refresh() {
        val now = System.currentTimeMillis()
        if (now - lastNetAttemptMs < netRetryIntervalMs) return
        lastNetAttemptMs = now
        val remoteMeta = runCatching { httpGet(META_URL) }.getOrNull() ?: return
        val metaText = remoteMeta.toString(Charsets.UTF_8)
        val remoteSha = metaSha(metaText) ?: return
        // Compare against whatever would be served next: disk wins over seed.
        val localSha = if (indexGzFile.exists()) {
            runCatching { sha256Hex(indexGzFile.readBytes()) }.getOrNull()
        } else {
            seedSha
        }
        if (localSha == remoteSha) return // cache current - the normal path
        val gz = runCatching { httpGet(INDEX_GZ_URL) }.getOrNull() ?: return
        if (sha256Hex(gz) != remoteSha) return // release moved under us; next open retries
        val parsed = parse(gz) ?: return
        synchronized(lock) {
            runCatching {
                indexGzFile.writeBytes(gz)
                metaFile.writeText(metaText, Charsets.UTF_8)
            }
            index = parsed
        }
    }

    private fun seedBytes(): ByteArray? = runCatching {
        appContext.assets.open(SEED_ASSET).use { it.readBytes() }
    }.getOrNull()

    /** Cold start with no local copy: parallel meta+gz, one round trip total. */
    private fun coldLoad(): CatalogIndex? {
        val now = System.currentTimeMillis()
        if (now - lastNetAttemptMs < netRetryIntervalMs) return null
        lastNetAttemptMs = now

        var metaBytes: ByteArray? = null
        var gzBytes: ByteArray? = null
        val t1 = Thread { metaBytes = runCatching { httpGet(META_URL) }.getOrNull() }
        val t2 = Thread { gzBytes = runCatching { httpGet(INDEX_GZ_URL) }.getOrNull() }
        t1.start()
        t2.start()
        t1.join()
        t2.join()

        val remoteSha = metaBytes?.let { metaSha(it.toString(Charsets.UTF_8)) } ?: return null
        val gz = gzBytes ?: return null
        if (sha256Hex(gz) != remoteSha) return null // changed under us; retry next call
        val parsed = parse(gz) ?: return null
        runCatching {
            indexGzFile.writeBytes(gz)
            metaBytes?.let { metaFile.writeText(it.toString(Charsets.UTF_8), Charsets.UTF_8) }
        }
        return parsed
    }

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
        /** APK-internal seed of index.json.gz; CI populates + hash-verifies it. */
        const val SEED_ASSET = "catalog-index.bin"

        fun gunzip(bytes: ByteArray): ByteArray {
            val inp = java.util.zip.GZIPInputStream(bytes.inputStream())
            return inp.use { it.readBytes() }
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
