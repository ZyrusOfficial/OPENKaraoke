package com.openkaraoke.catalog

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Extracts and caches the song bodies a local videoId points at.
 *
 * Cache layout (all under `cacheDir/catalog/`):
 *
 *     bundles/<url-name>.zip   whole bundle, pulled on first request, LRU-evicted
 *     songs/<safe-member>      the extracted file, kept forever (song bodies are
 *                              small; the bundle itself is the big thing we evict)
 *
 * LRU: bundles are touched on access and evicted oldest-first when the total
 * exceeds [BUNDLE_CAP_BYTES] - 768 MB leaves the index/soundfont room on a
 * 1-2 GB device while keeping a party's recent history instant.
 *
 * Blocking by design (call from Dispatchers.IO); safe to call from several
 * coroutines at once (per-file `.part` + rename means no torn reads).
 */
class CatalogCache(context: Context) {

    private val appContext = context.applicationContext
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val root = File(appContext.cacheDir, "catalog").apply { mkdirs() }
    private val bundlesDir = File(root, "bundles").apply { mkdirs() }
    private val songsDir = File(root, "songs").apply { mkdirs() }

    /**
     * Ensure [member] of [bundleUrl] is on disk and return the file.
     * Throws when the network, the zip, or the member name is bad - the caller
     * turns that into "song failed".
     */
    suspend fun ensureSong(bundleUrl: String, member: String): File =
        withContext(Dispatchers.IO) {
            val out = File(songsDir, safeName(member))
            if (out.exists() && out.length() > 0) {
                out.setLastModified(System.currentTimeMillis())
                return@withContext out
            }
            val bundle = ensureBundle(bundleUrl)
            extract(bundle, member, out)
            evictBundles(except = File(bundle.name))
            out
        }

    /** Download (or touch) a bundle and return its file. */
    private fun ensureBundle(bundleUrl: String): File {
        val name = bundleUrl.substringAfterLast('/')
            .ifEmpty { throw IllegalStateException("bad bundle url") }
        val file = File(bundlesDir, name)
        if (file.exists() && file.length() > 0) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val req = Request.Builder().url(bundleUrl).build()
        val bytes = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for bundle")
            resp.body?.bytes() ?: throw IllegalStateException("empty bundle body")
        }
        val part = File(bundlesDir, "$name.part")
        part.writeBytes(bytes)
        // Opening it as a zip proves the download before it is trusted.
        ZipFile(part).use { /* just verify */ }
        if (!part.renameTo(file)) {
            part.copyTo(file, overwrite = true)
            part.delete()
        }
        return file
    }

    private fun extract(bundle: File, member: String, out: File) {
        val part = File(out.parentFile, "${out.name}.part")
        ZipFile(bundle).use { zip ->
            val entry = zip.getEntry(member)
                ?: throw IllegalStateException("member not in bundle: $member")
            zip.getInputStream(entry).use { input ->
                part.outputStream().use { output -> input.copyTo(output) }
            }
        }
        if (!part.renameTo(out)) {
            part.copyTo(out, overwrite = true)
            part.delete()
        }
    }

    private fun evictBundles(except: File) {
        val files = bundlesDir.listFiles { f -> f.isFile && f.name.endsWith(".zip") } ?: return
        val victims = selectForEviction(
            files = files.map { Triple(it.name, it.lastModified(), it.length()) },
            capBytes = BUNDLE_CAP_BYTES,
            exceptName = except.name,
        )
        for (name in victims) File(bundlesDir, name).delete()
    }

    companion object {
        /** Keep roughly a full re-import warm before evicting. */
        const val BUNDLE_CAP_BYTES = 768L * 1024 * 1024

        /** File-system-safe projection of a bundle member name. */
        fun safeName(member: String): String =
            member.replace(Regex("[^A-Za-z0-9._-]"), "_").take(180)
                .ifEmpty { "song.bin" }

        /**
         * Oldest-first bundle names to delete so the total fits [capBytes],
         * skipping [exceptName] (the bundle just downloaded). Pure so the LRU
         * rule is unit-testable without a device: `name, mtime, size` triples
         * in, victim names out.
         */
        fun selectForEviction(
            files: List<Triple<String, Long, Long>>,
            capBytes: Long,
            exceptName: String?,
        ): List<String> {
            var total = files.sumOf { it.third }
            if (total <= capBytes) return emptyList()
            val victims = ArrayList<String>()
            for ((name, _, size) in files.sortedBy { it.second }) {
                if (total <= capBytes) break
                if (name == exceptName) continue
                victims.add(name)
                total -= size
            }
            return victims
        }
    }
}
