package com.jingshibang.crawler.ui.components

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

private val LATEX_TRIGGER_REGEX = Regex("""(\$|\\\(|\\\[|\\ce\{|\\frac|\\sqrt|\\sum|\\int|\\rightarrow|\\rightleftharpoons)""")

fun containsLatexFormula(text: String): Boolean = LATEX_TRIGGER_REGEX.containsMatchIn(text)

@Composable
fun KatexMarkdownText(
    markdown: String,
    fontSizeSp: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    KatexMarkdownText(
        text = markdown,
        modifier = modifier,
        style = MaterialTheme.typography.bodyLarge.copy(
            fontSize = fontSizeSp.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = (fontSizeSp * 1.55f).sp,
        ),
        color = color,
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun KatexMarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    if (!containsLatexFormula(text)) {
        Text(
            text = text,
            style = style,
            color = color,
            modifier = modifier,
        )
        return
    }

    val textHex = remember(color) { String.format("#%06X", 0xFFFFFF and color.toArgb()) }
    val fontSizePx = remember(style) {
        val sp = style.fontSize.value
        if (sp > 0f) sp else 15f
    }

    val html = remember(text, textHex, fontSizePx) {
        buildKatexHtml(text, textHex, fontSizePx)
    }

    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(AndroidColor.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    loadWithOverviewMode = false
                    useWideViewPort = false
                }
            }
        },
        update = { webView ->
            if (webView.tag != html) {
                webView.tag = html
                webView.loadDataWithBaseURL(
                    "file:///android_asset/katex/",
                    html,
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        },
    )
}

private fun buildKatexHtml(rawText: String, textColorHex: String, fontSizePx: Float): String {
    val safeJson = JSONObject.quote(rawText)
    return """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
<link rel="stylesheet" href="katex.min.css" />
<script src="katex.min.js"></script>
<script src="mhchem.min.js"></script>
<script src="auto-render.min.js"></script>
<style>
  html, body {
    margin: 0;
    padding: 0;
    background: transparent;
    color: $textColorHex;
    font-family: -apple-system, Roboto, "Noto Sans CJK SC", sans-serif;
    font-size: ${fontSizePx}px;
    line-height: 1.6;
    word-break: break-word;
  }
  #content {
    white-space: pre-wrap;
    padding: 2px 0;
  }
  .katex-display {
    overflow-x: auto;
    overflow-y: hidden;
    margin: 6px 0;
  }
</style>
</head>
<body>
<div id="content"></div>
<script>
  (function() {
    var el = document.getElementById('content');
    el.textContent = $safeJson;
    if (window.renderMathInElement) {
      renderMathInElement(el, {
        delimiters: [
          {left: "$$", right: "$$", display: true},
          {left: "$", right: "$", display: false},
          {left: "\\(", right: "\\)", display: false},
          {left: "\\[", right: "\\]", display: true}
        ],
        throwOnError: false,
        strict: false
      });
    }
  })();
</script>
</body>
</html>"""
}
