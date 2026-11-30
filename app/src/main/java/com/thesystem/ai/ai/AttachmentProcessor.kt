package com.thesystem.ai.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.thesystem.ai.data.db.AttachmentDao
import com.thesystem.ai.data.db.AttachmentEntity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Copies a chosen file into private storage and extracts text locally (nothing is sent anywhere here). */
@Singleton
class AttachmentProcessor @Inject constructor(@ApplicationContext private val ctx: Context, private val dao: AttachmentDao) {
    enum class Reason { TOO_LARGE, UNSUPPORTED, READ_ERROR }
    sealed class Outcome {
        data class Ok(val attachment: AttachmentEntity) : Outcome()
        data class Rejected(val name: String, val reason: Reason) : Outcome()
    }

    companion object {
        const val MAX_BYTES = 10L * 1024 * 1024
        private const val MAX_TEXT = 400_000
        private val MIME = mapOf(
            "pdf" to "application/pdf", "txt" to "text/plain", "md" to "text/markdown", "markdown" to "text/markdown",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
            "csv" to "text/csv", "json" to "application/json"
        )
    }

    suspend fun import(conversationId: Long, uri: Uri): Outcome = withContext(Dispatchers.IO) {
        val name = displayName(uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MIME[ext] ?: return@withContext Outcome.Rejected(name, Reason.UNSUPPORTED)
        val dir = File(ctx.filesDir, "attachments").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(60)
        val file = File(dir, "${System.currentTimeMillis()}_$safe")
        try {
            var total = 0L
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) { file.delete(); return@withContext Outcome.Rejected(name, Reason.TOO_LARGE) }
                        out.write(buf, 0, n)
                    }
                }
            } ?: return@withContext Outcome.Rejected(name, Reason.READ_ERROR)
        } catch (e: Exception) { file.delete(); return@withContext Outcome.Rejected(name, Reason.READ_ERROR) }

        val text = try { extract(file, ext) } catch (e: Throwable) { null }
        val e = AttachmentEntity(
            conversationId = conversationId, name = name, mime = mime, sizeBytes = file.length(),
            path = file.absolutePath, extractedText = text?.takeIf { it.isNotBlank() }?.take(MAX_TEXT)
        )
        Outcome.Ok(e.copy(id = dao.insert(e)))
    }

    suspend fun remove(a: AttachmentEntity) = withContext(Dispatchers.IO) { File(a.path).delete(); dao.delete(a.id) }

    private fun extract(file: File, ext: String): String? = when (ext) {
        "txt", "md", "markdown", "csv", "json" -> file.readText(Charsets.UTF_8)
        "docx" -> extractDocx(file)
        "pdf" -> {
            PDFBoxResourceLoader.init(ctx)
            PDDocument.load(file).use { PDFTextStripper().getText(it) }
        }
        else -> null   // images: sent to Gemini as inline data when the user sends the message
    }

    private fun extractDocx(file: File): String? {
        ZipInputStream(file.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (entry.name == "word/document.xml") {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    return xml.replace("</w:p>", "\n").replace(Regex("<w:tab\\s*/>"), "\t").replace(Regex("<w:br\\s*/>"), "\n")
                        .replace(Regex("<[^>]+>"), "")
                        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                }
            }
        }
    }

    private fun displayName(uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) { val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0) return c.getString(i) ?: "file" }
        }
        return uri.lastPathSegment ?: "file"
    }
}
