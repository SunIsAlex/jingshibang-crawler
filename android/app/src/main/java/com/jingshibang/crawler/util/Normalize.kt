package com.jingshibang.crawler.util

import com.jingshibang.crawler.model.ExtractedOption
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

object TextNormalizer {
    private val sourcePrefix = Regex("""^(?:来源|选自|摘自)[:：]?\s*[^\n]{0,80}(?:\n|$)""", RegexOption.IGNORE_CASE)
    private val questionPrefix = Regex("""^\s*(?:第\s*)?\d+(?:\.\d+)?\s*(?:题|[.．、:：)])\s*""")
    private val equalsWithSpace = Regex("""[\t ]*=[\t ]*""")
    private val dollarLatex = Regex("""(\${'$'}{1,2})([\s\S]*?)\1""")
    private val parenLatex = Regex("""\\\(([\s\S]*?)\\\)""")
    private val bracketLatex = Regex("""\\\[([\s\S]*?)\\\]""")

    private val scriptRegex = Regex("""<script\b[^>]*>[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
    private val styleRegex = Regex("""<style\b[^>]*>[\s\S]*?</style>""", RegexOption.IGNORE_CASE)
    private val brRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val closePRegex = Regex("""</p\s*>""", RegexOption.IGNORE_CASE)
    private val tagRegex = Regex("""<[^>]+>""")

    private val horizSpaceRegex = Regex("""[\t\u000C\u000B ]+""")
    private val newlinePadRegex = Regex(""" *\n *""")
    private val multiNewlineRegex = Regex("""\n{3,}""")
    private val unsafeFileChars = Regex("""[\\/:*?"<>|\u0000-\u001f]""")
    private val multiWhitespace = Regex("""\s+""")

    private fun compactEquals(content: String): String {
        return content.replace(equalsWithSpace, "=")
    }

    /** Keep Typora-compatible operator spacing inside LaTeX delimiters only. */
    fun normalizeLatexTranscript(input: String): String {
        var out = dollarLatex.replace(input) { m ->
            val delim = m.groupValues[1]
            val content = m.groupValues[2]
            "$delim${compactEquals(content)}$delim"
        }
        out = parenLatex.replace(out) { m ->
            "\\(${compactEquals(m.groupValues[1])}\\)"
        }
        out = bracketLatex.replace(out) { m ->
            "\\[${compactEquals(m.groupValues[1])}\\]"
        }
        return out
    }

    fun stripMeaninglessHtml(html: String): String {
        return html
            .replace(scriptRegex, " ")
            .replace(styleRegex, " ")
            .replace(brRegex, "\n")
            .replace(closePRegex, "\n")
            .replace(tagRegex, " ")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    fun normalizeQuestionText(input: String): String {
        val stripped = stripMeaninglessHtml(input)
        val nfkc = Normalizer.normalize(stripped, Normalizer.Form.NFKC)
        val normalized = nfkc
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .replaceFirst(sourcePrefix, "")
            .replaceFirst(questionPrefix, "")
            .replace(horizSpaceRegex, " ")
            .replace(newlinePadRegex, "\n")
            .replace(multiNewlineRegex, "\n\n")
            .trim()
        return normalizeLatexTranscript(normalized)
    }

    fun normalizedQuestionPayload(
        stemMarkdown: String,
        options: List<ExtractedOption> = emptyList(),
        imageHashes: List<String> = emptyList(),
    ): String {
        val stem = normalizeQuestionText(stemMarkdown)
        val sb = StringBuilder()
        sb.append("{\"stem\":")
        sb.append(JSONObject.quote(stem))
        sb.append(",\"options\":[")
        options.forEachIndexed { idx, opt ->
            if (idx > 0) sb.append(',')
            val label = Normalizer.normalize(opt.label, Normalizer.Form.NFKC).trim().uppercase(Locale.ROOT)
            val markdown = normalizeQuestionText(opt.markdown)
            sb.append("{\"label\":")
            sb.append(JSONObject.quote(label))
            sb.append(",\"markdown\":")
            sb.append(JSONObject.quote(markdown))
            sb.append('}')
        }
        sb.append("],\"imageHashes\":[")
        val sortedHashes = imageHashes.sorted()
        sortedHashes.forEachIndexed { idx, hash ->
            if (idx > 0) sb.append(',')
            sb.append(JSONObject.quote(hash))
        }
        sb.append("]}")
        return sb.toString()
    }

    fun questionContentHash(
        stemMarkdown: String,
        options: List<ExtractedOption> = emptyList(),
        imageHashes: List<String> = emptyList(),
    ): String {
        return sha256Hex(normalizedQuestionPayload(stemMarkdown, options, imageHashes))
    }

    fun safeFileName(name: String): String {
        return name
            .replace(unsafeFileChars, "_")
            .replace(multiWhitespace, " ")
            .trim()
            .take(120)
    }
}
