package com.github.wekite.features.items.system.servers

import com.github.wekite.utils.HostInfo
import java.io.File
import java.util.UUID
import java.security.MessageDigest

/** Private, bounded voice-pack library stored inside the WeChat app sandbox. */
internal object LocalMcpVoiceLibrary {
    private const val MAX_PACKS = 100
    private const val MAX_TOTAL_BYTES = 100L * 1024 * 1024
    private const val MAX_SOURCE_BYTES = 10L * 1024 * 1024

    data class Pack(
        val id: String,
        val name: String,
        val file: File,
        val durationMs: Int,
        val bytes: Long
    )

    data class Imported(
        val pack: Pack,
        val transcoded: Boolean,
        val sourceMime: String,
        val duplicate: Boolean
    )

    private fun root(create: Boolean = true): File? {
        val directory = File(HostInfo.application.filesDir, "wekite/voice-packs")
        if (create && !directory.isDirectory) check(directory.mkdirs()) { "cannot create voice library" }
        if (!directory.isDirectory) return null
        val canonical = directory.canonicalFile
        check(canonical.parentFile == File(HostInfo.application.filesDir, "wekite").canonicalFile)
        return canonical
    }

    fun importPack(source: File, originalName: String, approved: () -> Boolean = { true }): Imported {
        require(source.isFile && source.length() in 1..MAX_SOURCE_BYTES) { "invalid voice source" }
        val directory = root() ?: error("voice library unavailable")
        val current = list()

        val id = UUID.randomUUID().toString()
        val safeName = sanitizeName(originalName.substringAfterLast('/').substringBeforeLast('.', originalName))
        val temporary = File(directory, "." + id + ".tmp")
        val destination = File(directory, id + "__" + safeName + ".amr")
        val directDuration = runCatching {
            source.inputStream().buffered().use(LocalMcpAmr::durationMs)
        }.getOrNull()
        val sourceMime = LocalMcpAudioTranscoder.sourceMime(source)
            ?: if (directDuration != null) "audio/3gpp" else "unknown"
        val transcoded = directDuration == null
        try {
            if (transcoded) {
                LocalMcpAudioTranscoder.convertToAmrNb(source, temporary)
            } else {
                source.copyTo(temporary, overwrite = true)
            }
            val duration = temporary.inputStream().buffered().use(LocalMcpAmr::durationMs)
            require(duration in 20..60_000)
            check(approved()) { "voice import authorization expired" }
            val hash = fingerprint(temporary)
            val existing = current.firstOrNull {
                it.bytes == temporary.length() && fingerprint(it.file).contentEquals(hash)
            }
            if (existing != null) {
                temporary.delete()
                return Imported(existing, transcoded, sourceMime, true)
            }
            // Include malformed files and abandoned temporary files in the quota.
            val stored = directory.listFiles().orEmpty().filter { it != temporary && it.isFile }
            require(stored.count { it.name.endsWith(".amr") } < MAX_PACKS) { "voice library is full" }
            require(temporary.length() > 0 && stored.sumOf { it.length() } + temporary.length() <= MAX_TOTAL_BYTES) {
                "voice library storage limit reached"
            }
            check(approved()) { "voice import authorization expired" }
            check(temporary.renameTo(destination)) { "cannot commit voice pack" }
            return Imported(Pack(id, safeName, destination, duration, destination.length()), transcoded, sourceMime, false)
        } catch (error: Exception) {
            temporary.delete()
            destination.delete()
            throw error
        }
    }

    fun list(): List<Pack> {
        val directory = root(create = false) ?: return emptyList()
        return directory.listFiles().orEmpty()
            .asSequence()
            .filter { it.isFile && it.name.endsWith(".amr") && runCatching { it.canonicalFile.parentFile == directory.canonicalFile }.getOrDefault(false) }
            .mapNotNull { file ->
                val id = file.name.substringBefore("__")
                if (!isValidId(id)) return@mapNotNull null
                runCatching {
                    val duration = file.inputStream().buffered().use(LocalMcpAmr::durationMs)
                    val name = file.name.substringAfter("__").removeSuffix(".amr")
                    Pack(id, name, file, duration, file.length())
                }.getOrNull()
            }
            .sortedByDescending { it.file.lastModified() }
            .take(MAX_PACKS)
            .toList()
    }

    fun find(id: String): Pack? {
        if (!isValidId(id)) return null
        return list().firstOrNull { it.id == id }
    }

    fun delete(id: String): Boolean {
        val pack = find(id) ?: return false
        val directory = root(create = false) ?: return false
        if (pack.file.canonicalFile.parentFile != directory.canonicalFile) return false
        return pack.file.delete()
    }

    fun rename(id: String, name: String): Pack? {
        val pack = find(id) ?: return null
        val safeName = sanitizeName(name)
        if (safeName == pack.name) return pack
        val directory = root(create = false) ?: return null
        val destination = File(directory, id + "__" + safeName + ".amr")
        if (destination.exists() || !pack.file.renameTo(destination)) return null
        return pack.copy(name = safeName, file = destination)
    }

    internal fun sanitizeName(name: String): String =
        name.replace(Regex("[^\\p{L}\\p{N} _-]"), "_")
            .trim().take(48).ifBlank { "voice" }

    internal fun fingerprint(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        return digest.digest()
    }

    private fun isValidId(id: String): Boolean =
        runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
}
