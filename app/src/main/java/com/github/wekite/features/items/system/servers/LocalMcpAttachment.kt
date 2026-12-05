package com.github.wekite.features.items.system.servers

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.github.wekite.utils.HostInfo
import java.io.File
import java.util.UUID

/** Only a URI selected via Android's document picker is accepted, never a caller-supplied path. */
internal object LocalMcpAttachment {
    private const val LIMIT = 10L * 1024 * 1024
    private const val RETAIN_MS = 24L * 60 * 60 * 1000
    data class Selected(val file: File, val name: String)

    fun displayName(uri: Uri): String {
        require(uri.scheme == "content")
        val resolver = HostInfo.application.contentResolver
        val raw = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return raw.orEmpty().replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trim(' ', '.').take(100)
            .ifBlank { "attachment" }
    }

    /** Only AMR-NB files that Android can parse, within WeChat's 60-second voice limit. */
    fun voiceDurationMs(file: File): Int {
        val header = ByteArray(6)
        java.io.DataInputStream(file.inputStream()).use { it.readFully(header) }
        require(header.contentEquals("#!AMR\n".toByteArray(Charsets.US_ASCII)))
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toIntOrNull() ?: error("unknown voice duration")
            require(duration in 1..60_000)
            return duration
        } finally {
            retriever.release()
        }
    }

    fun stage(uri: Uri, image: Boolean, video: Boolean = false): Selected {
        require(uri.scheme == "content")
        val app = HostInfo.application
        val resolver = app.contentResolver
        val name = displayName(uri)
        if (image) require(resolver.getType(uri)?.startsWith("image/") == true)
        if (video) require(resolver.getType(uri)?.startsWith("video/") == true)
        val root = File(app.cacheDir, "wekite-mcp-attachments")
        check(root.isDirectory || root.mkdirs())
        val existing = root.listFiles().orEmpty()
        existing.filter { it.isDirectory && System.currentTimeMillis() - it.lastModified() > RETAIN_MS }
            .forEach { it.deleteRecursively() }
        check(root.listFiles().orEmpty().size < 5) // bounded temporary retention for async upload
        val dir = File(root, UUID.randomUUID().toString())
        check(dir.mkdir())
        val file = File(dir, name)
        try {
            val input = resolver.openInputStream(uri) ?: error("cannot open selected document")
            input.use { source -> file.outputStream().use { output ->
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val count = source.read(buf)
                    if (count < 0) break
                    total += count
                    check(total <= LIMIT) { "attachment too large" }
                    output.write(buf, 0, count)
                }
                check(total > 0)
            } }
            if (image) {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, options)
                check(options.outWidth > 0 && options.outHeight > 0)
                check(options.outWidth.toLong() * options.outHeight <= 40_000_000L)
            }
            dir.setLastModified(System.currentTimeMillis())
            return Selected(file, name)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }
}
