package org.froonn.all_in_one.feature.bridge.webdav

import java.util.LinkedHashMap

enum class MetadataDisposition {
    REAL,
    VIRTUAL,
    BLOCKED,
}

data class VirtualMetadataEntry(
    val bytes: ByteArray,
    val lastModifiedMillis: Long,
    val contentType: String = "application/octet-stream",
) {
    val size: Long get() = bytes.size.toLong()
}

/**
 * Classifies and virtualizes macOS Finder WebDAV sidecar metadata in RAM so it never pollutes
 * internal storage on Galaxy S24:
 * - `.Spotlight-V100`, `.Trashes`, `.fseventsd` -> [MetadataDisposition.BLOCKED] (`403 Forbidden`)
 * - `.DS_Store`, `._*` (AppleDouble) -> [MetadataDisposition.VIRTUAL] (bounded LRU cache in RAM)
 */
class MacOsMetadataFilter(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxEntrySizeBytes: Int = DEFAULT_MAX_ENTRY_BYTES,
) {

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, VirtualMetadataEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VirtualMetadataEntry>?): Boolean =
            size > maxEntries
    }

    fun classify(relativePath: String, enabled: Boolean): MetadataDisposition {
        if (!enabled || relativePath.isEmpty()) return MetadataDisposition.REAL

        val segments = relativePath.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return MetadataDisposition.REAL

        if (segments.any { it.lowercase() in BLOCKED_SEGMENTS }) {
            return MetadataDisposition.BLOCKED
        }

        val leaf = segments.last()
        if (leaf == ".DS_Store" || (leaf.startsWith("._") && leaf.length > 2)) {
            return MetadataDisposition.VIRTUAL
        }

        return MetadataDisposition.REAL
    }

    fun isTemporaryUploadFile(fileName: String): Boolean =
        fileName.startsWith(TEMP_UPLOAD_PREFIX)

    fun get(relativePath: String): VirtualMetadataEntry? = synchronized(lock) {
        cache[relativePath]
    }

    fun exists(relativePath: String): Boolean = synchronized(lock) {
        cache.containsKey(relativePath)
    }

    /**
     * Stores [bytes] for a virtual metadata entry. Returns true if an entry already existed before put.
     * Oversized payloads are truncated/capped safely so virtual entries cannot exhaust RAM.
     */
    fun put(
        relativePath: String,
        bytes: ByteArray,
        lastModifiedMillis: Long,
        contentType: String = "application/octet-stream",
    ): Boolean = synchronized(lock) {
        val capped = if (bytes.size > maxEntrySizeBytes) bytes.copyOf(maxEntrySizeBytes) else bytes
        val existed = cache.containsKey(relativePath)
        cache[relativePath] = VirtualMetadataEntry(
            bytes = capped,
            lastModifiedMillis = lastModifiedMillis,
            contentType = contentType,
        )
        existed
    }

    fun delete(relativePath: String): Boolean = synchronized(lock) {
        cache.remove(relativePath) != null
    }

    fun copy(sourcePath: String, destPath: String, nowMillis: Long): Boolean = synchronized(lock) {
        val src = cache[sourcePath] ?: return false
        cache[destPath] = src.copy(bytes = src.bytes.copyOf(), lastModifiedMillis = nowMillis)
        true
    }

    fun move(sourcePath: String, destPath: String, nowMillis: Long): Boolean = synchronized(lock) {
        val src = cache.remove(sourcePath) ?: return false
        cache[destPath] = src.copy(lastModifiedMillis = nowMillis)
        true
    }

    fun clear() = synchronized(lock) {
        cache.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
        const val DEFAULT_MAX_ENTRY_BYTES = 512 * 1024 // 512 KB cap per AppleDouble/DS_Store entry
        const val TEMP_UPLOAD_PREFIX = ".allinone-tmp-"

        private val BLOCKED_SEGMENTS = setOf(
            ".spotlight-v100",
            ".trashes",
            ".fseventsd",
        )
    }
}
