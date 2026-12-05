package com.github.wekite.features.items.system.servers

import com.github.wekite.utils.HostInfo
import java.io.File
import java.util.UUID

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
        val sourceMime: String
    )

    private fun root(create: Boolean = true): File? {
        val directory = File(HostInfo.application.filesDir, "wekite/voice-packs")
        if (create && !directory.isDirectory) check(directory.mkdirs()) { "cannot create voice library" }
        if (!directory.isDirectory) return null
        val canonical = directory.canonicalFile
        check(canonical.parentFile == File(HostInfo.application.filesDir, "wekite").canonicalFile)
        return canonical
    }

    fun importPack(source: File, originalName: String): Imported {
        require(source.isFile && source.length() in 1..MAX_SOURCE_BYTES) { "invalid voice source" }
        val directory = root() ?: error("voice library unavailable")
        val current = list()
        require(current.size < MAX_PACKS) { "voice library contains the maximum number of packs" }
        require(current.sumOf { it.bytes } < MAX_TOTAL_BYTES) { "voice library storage limit reached" }

        val id = UUID.randomUUID().toString()
        val safeName = originalName.substringAfterLast('/').substringBeforeLast('.', originalName)
            .replace(Regex("[^\\p{L}\\p{N} _-]"), "_")
            .trim().take(48).ifBlank { "voice" }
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
            require(temporary.length() > 0 && current.sumOf { it.bytes } + temporary.length() <= MAX_TOTAL_BYTES) {
                "voice library storage limit reached"
            }
            check(temporary.renameTo(destination)) { "cannot commit voice pack" }
            return Imported(Pack(id, safeName, destination, duration, destination.length()), transcoded, sourceMime)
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

    private fun isValidId(id: String): Boolean =
        runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
}
