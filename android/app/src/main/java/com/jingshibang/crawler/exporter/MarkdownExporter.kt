package com.jingshibang.crawler.exporter

import com.jingshibang.crawler.config.AppDirs
import com.jingshibang.crawler.data.Repository
import com.jingshibang.crawler.model.AssetRecord
import com.jingshibang.crawler.model.QuestionWithDetails
import com.jingshibang.crawler.util.TextNormalizer
import com.jingshibang.crawler.util.atomicWriteText
import com.jingshibang.crawler.util.sha256Hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MarkdownExporter(
    private val repository: Repository,
    private val dirs: AppDirs,
) {
    fun exportPaper(
        remoteId: String,
        includeAnswer: Boolean = false,
        format: String = "markdown",
    ): File {
        val paper = repository.getPaperByRemoteId(remoteId)
            ?: throw IllegalArgumentException("数据库中不存在试卷 $remoteId")
        val questions = repository.listPaperQuestions(remoteId).map { q ->
            q.copy(
                stemMarkdown = TextNormalizer.normalizeLatexTranscript(q.stemMarkdown),
                answer = q.answer?.let { TextNormalizer.normalizeLatexTranscript(it) },
                analysis = q.analysis?.let { TextNormalizer.normalizeLatexTranscript(it) },
                options = q.options.map { opt ->
                    opt.copy(markdown = TextNormalizer.normalizeLatexTranscript(opt.markdown))
                },
            )
        }
        val outDir = File(dirs.outputDir, remoteId)
        val imagesDir = File(outDir, "images")
        if (!imagesDir.exists()) imagesDir.mkdirs()

        for (q in questions) copyAssets(q.assets, imagesDir)

        if (format.equals("json", ignoreCase = true)) {
            val outFile = File(outDir, "index.json")
            val json = JSONObject().apply {
                put(
                    "paper",
                    JSONObject().apply {
                        put("id", paper.id)
                        put("remote_id", paper.remoteId)
                        put("title", paper.title)
                        put("year", paper.year ?: JSONObject.NULL)
                        put("region", paper.region ?: JSONObject.NULL)
                        put("grade", paper.grade ?: JSONObject.NULL)
                        put("subject", paper.subject ?: JSONObject.NULL)
                        put("exam_type", paper.examType ?: JSONObject.NULL)
                        put("source_url", paper.sourceUrl)
                    },
                )
                put(
                    "questions",
                    JSONArray().apply {
                        for (q in questions) {
                            put(questionDetailToJson(q, includeAnswer))
                        }
                    },
                )
            }
            atomicWriteText(outFile, json.toString(2))
            return outFile
        }

        val grouped = linkedMapOf<String, MutableList<QuestionWithDetails>>()
        for (q in questions) {
            grouped.getOrPut(q.questionType.zhTitle) { mutableListOf() }.add(q)
        }
        val lines = mutableListOf("# ${paper.title}", "")
        for ((typeTitle, items) in grouped) {
            lines.add("## $typeTitle")
            lines.add("")
            for (q in items) {
                lines.add("### ${q.questionNo}.")
                lines.add("")
                lines.add(q.stemMarkdown)
                lines.add("")
                for (opt in q.options) {
                    lines.add("**${opt.label}.** ${opt.markdown}")
                    lines.add("")
                }
                for (asset in q.assets) {
                    lines.add("![第 ${q.questionNo} 题原图](images/${asset.sha256}.png)")
                    lines.add("")
                }
                if (includeAnswer && !q.answer.isNullOrBlank()) {
                    lines.add("**答案：** ${q.answer}")
                    lines.add("")
                }
                if (includeAnswer && !q.analysis.isNullOrBlank()) {
                    lines.add("**解析：** ${q.analysis}")
                    lines.add("")
                }
            }
        }
        val outFile = File(outDir, "index.md")
        atomicWriteText(outFile, lines.joinToString("\n"))
        return outFile
    }

    fun exportPaperZip(remoteId: String, includeAnswer: Boolean = false): File {
        val mdFile = exportPaper(remoteId, includeAnswer, "markdown")
        val outDir = mdFile.parentFile!!
        val zipFile = File(outDir, "paper-$remoteId.zip")
        zipDirectoryContents(outDir, zipFile, excludeNames = setOf(zipFile.name))
        return zipFile
    }

    fun exportTopic(keyword: String): File {
        val questions = repository.listTopicQuestions(keyword)
        val slug = "topic-${sha256Hex(keyword).take(10)}"
        val outDir = File(dirs.outputDir, "topics/$slug")
        val imagesDir = File(outDir, "images")
        if (!imagesDir.exists()) imagesDir.mkdirs()

        val lines = mutableListOf("# ${keyword}题目汇编", "")
        questions.forEachIndexed { idx, q ->
            val num = idx + 1
            lines.add("### $num.")
            lines.add("")
            lines.add(TextNormalizer.normalizeLatexTranscript(q.stemMarkdown))
            lines.add("")
            for (opt in q.options) {
                lines.add("**${opt.label}.** ${TextNormalizer.normalizeLatexTranscript(opt.markdown)}")
                lines.add("")
            }
            copyAssets(q.assets, imagesDir)
            for (asset in q.assets) {
                lines.add("![第 $num 题原图](images/${asset.sha256}.png)")
                lines.add("")
            }
            if (q.sourceTitles.isNotEmpty()) {
                lines.add("**来源：**")
                lines.add("")
                for (src in q.sourceTitles) lines.add("- $src")
                lines.add("")
            }
        }
        val outFile = File(outDir, "index.md")
        atomicWriteText(outFile, lines.joinToString("\n"))
        return outFile
    }

    fun exportTopicZip(keyword: String): File {
        val mdFile = exportTopic(keyword)
        val outDir = mdFile.parentFile!!
        val zipFile = File(outDir, "${outDir.name}.zip")
        zipDirectoryContents(outDir, zipFile, excludeNames = setOf(zipFile.name))
        return zipFile
    }

    private fun copyAssets(assets: List<AssetRecord>, imagesDir: File) {
        for (asset in assets) {
            val src = File(asset.localPath)
            if (!src.exists()) continue
            val dest = File(imagesDir, "${asset.sha256}.png")
            if (!dest.exists()) {
                src.copyTo(dest, overwrite = false)
            }
        }
    }

    private fun zipDirectoryContents(rootDir: File, targetZip: File, excludeNames: Set<String>) {
        val tmpZip = File(targetZip.parentFile, ".${targetZip.name}.tmp")
        ZipOutputStream(FileOutputStream(tmpZip)).use { zos ->
            fun addDir(dir: File, prefix: String) {
                val children = dir.listFiles() ?: return
                for (child in children) {
                    if (prefix.isEmpty() && child.name in excludeNames) continue
                    if (child.name.endsWith(".tmp")) continue
                    val entryName = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                    if (child.isDirectory) {
                        addDir(child, entryName)
                    } else if (child.isFile && !child.name.endsWith(".zip") && !child.name.endsWith(".pdf")) {
                        zos.putNextEntry(ZipEntry(entryName))
                        child.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            addDir(rootDir, "")
        }
        if (targetZip.exists()) targetZip.delete()
        tmpZip.renameTo(targetZip)
    }

    private fun questionDetailToJson(q: QuestionWithDetails, includeAnswer: Boolean): JSONObject {
        return JSONObject().apply {
            put("id", q.id)
            put("question_no", q.questionNo)
            put("question_type", q.questionType.wire)
            put("stem_markdown", q.stemMarkdown)
            put("vision_confidence", q.visionConfidence ?: JSONObject.NULL)
            put("review_status", q.reviewStatus)
            put("extraction_method", q.extractionMethod ?: JSONObject.NULL)
            put("source_pages", JSONArray(q.sourcePages))
            if (includeAnswer) {
                put("answer", q.answer ?: JSONObject.NULL)
                put("analysis", q.analysis ?: JSONObject.NULL)
            }
            put(
                "options",
                JSONArray().apply {
                    for (opt in q.options) {
                        put(JSONObject().put("label", opt.label).put("content_markdown", opt.markdown))
                    }
                },
            )
            put(
                "assets",
                JSONArray().apply {
                    for (a in q.assets) {
                        put(JSONObject().put("sha256", a.sha256).put("mime_type", a.mimeType).put("relative_path", "images/${a.sha256}.png"))
                    }
                },
            )
        }
    }
}
