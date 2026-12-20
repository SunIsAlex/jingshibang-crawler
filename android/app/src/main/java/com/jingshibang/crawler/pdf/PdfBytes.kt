package com.jingshibang.crawler.pdf

import com.jingshibang.crawler.util.Redactor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.min

data class CapturedPdf(
    val bytes: ByteArray,
    val sha256: String,
    /** Source URL with temporary credentials removed. Never persist the raw URL. */
    val sourceUrl: String,
)

object PdfBytes {
    private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)
    private val SENSITIVE_QUERY_KEYS = Regex("""token|sign|signature|expires|credential|session|auth|key""", RegexOption.IGNORE_CASE)

    fun isPdfBuffer(bytes: ByteArray): Boolean {
        val limit = min(bytes.size, 1_024)
        if (limit < PDF_MAGIC.size) return false
        outer@ for (i in 0..(limit - PDF_MAGIC.size)) {
            for (j in PDF_MAGIC.indices) {
                if (bytes[i + j] != PDF_MAGIC[j]) continue@outer
            }
            return true
        }
        return false
    }

    fun safeSourceUrl(rawUrl: String): String {
        val parsed = rawUrl.toHttpUrlOrNull() ?: return "[unparseable-url]"
        val builder = parsed.newBuilder()
        val names = parsed.queryParameterNames.toList()
        for (name in names) {
            if (SENSITIVE_QUERY_KEYS.containsMatchIn(name)) {
                builder.setQueryParameter(name, "[REDACTED]")
            }
        }
        return Redactor.redactText(builder.build().toString())
    }
}
