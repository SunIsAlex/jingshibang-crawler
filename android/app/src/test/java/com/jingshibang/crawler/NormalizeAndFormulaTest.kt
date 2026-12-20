package com.jingshibang.crawler

import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.parsing.FormulaValidator
import com.jingshibang.crawler.util.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizeAndFormulaTest {

    @Test
    fun `normalizeQuestionText cleans unicode whitespace html and prefixes while preserving LaTeX`() {
        assertEquals(
            "求 \$\\frac{a+b}{c+d}\$",
            TextNormalizer.normalizeQuestionText(" １． <b>求</b>  \$\\frac{a+b}{c+d}\$\r\n "),
        )
    }

    @Test
    fun `normalizedQuestionPayload preserves option order and uses exact deterministic field order`() {
        val payload = TextNormalizer.normalizedQuestionPayload(
            stemMarkdown = "题目",
            options = listOf(
                ExtractedOption("B", "$2$"),
                ExtractedOption("A", "$1$"),
            ),
        )
        assertTrue(payload.indexOf("\"B\"") < payload.indexOf("\"A\""))
        assertTrue(payload.startsWith("{\"stem\":"))
    }

    @Test
    fun `normalizeLatexTranscript removes spaces around equals inside LaTeX delimiters only`() {
        assertEquals(
            "填空:\$\\omega=\$,且 \$f(x)=1\$",
            TextNormalizer.normalizeQuestionText("填空：\$\\omega = \$，且 \$f(x) = 1\$"),
        )
        assertEquals(
            "prose a = b; \\[x=y\\] and \\(z=1\\)",
            TextNormalizer.normalizeLatexTranscript("prose a = b; \\[x = y\\] and \\(z = 1\\)"),
        )
    }

    @Test
    fun `formulaValidator validates balanced LaTeX and flags errors and visual warnings`() {
        val validator = FormulaValidator()
        assertTrue(validator.validate("\$f(x)=\\frac{a+b}{c+d}+\\sqrt{x+1}\$").valid)

        val bad = validator.validate("\$\\frac{a}{b")
        assertFalse(bad.valid)
        val codes = bad.issues.map { it.code }
        assertTrue("unpaired-dollar" in codes)
        assertTrue("unbalanced-braces" in codes)

        val radicalWarn = validator.validate("\$x+1\$", hasRadical = true)
        assertEquals("missing-radical", radicalWarn.issues.firstOrNull()?.code)
    }
}
