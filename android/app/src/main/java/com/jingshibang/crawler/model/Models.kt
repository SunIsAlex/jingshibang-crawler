package com.jingshibang.crawler.model

import org.json.JSONArray
import org.json.JSONObject

enum class QuestionType(val wire: String, val zhTitle: String) {
    SINGLE_CHOICE("single_choice", "单选题"),
    MULTIPLE_CHOICE("multiple_choice", "多选题"),
    FILL_BLANK("fill_blank", "填空题"),
    SHORT_ANSWER("short_answer", "解答题"),
    PROOF("proof", "证明题"),
    TRUE_FALSE("true_false", "判断题"),
    UNKNOWN("unknown", "其他题型");

    companion object {
        fun fromWire(value: String?): QuestionType {
            if (value == null) return UNKNOWN
            return entries.firstOrNull { it.wire == value }
                ?: throw IllegalArgumentException("Invalid question type: $value")
        }

        fun fromWireOrDefault(value: String?): QuestionType {
            return entries.firstOrNull { it.wire == value } ?: UNKNOWN
        }
    }
}

enum class ImageKind(val wire: String) {
    GEOMETRY("geometry"),
    CHART("chart"),
    TABLE("table"),
    ILLUSTRATION("illustration"),
    OTHER("other");

    companion object {
        fun fromWire(value: String?): ImageKind {
            return entries.firstOrNull { it.wire == value }
                ?: throw IllegalArgumentException("Invalid image kind: $value")
        }
    }
}

data class ExtractedOption(
    val label: String,
    val markdown: String,
)

data class ExtractedImage(
    val type: ImageKind,
    val path: String = "",
    val description: String? = null,
)

data class ExtractedQuestion(
    val number: String,
    val type: QuestionType = QuestionType.UNKNOWN,
    val stemMarkdown: String,
    val options: List<ExtractedOption> = emptyList(),
    val images: List<ExtractedImage> = emptyList(),
    val confidence: Double,
    val uncertainRegions: List<String> = emptyList(),
    val continuesFromPreviousPage: Boolean = false,
    val continuesOnNextPage: Boolean = false,
)

data class ScoredQuestion(
    val question: ExtractedQuestion,
    val finalConfidence: Double,
    val formulaIssues: List<String> = emptyList(),
)

data class PaperListItem(
    val id: String,
    val storeName: String,
    val addTime: String = "",
    val storeType: String = "",
    val storeSubject: String = "",
    val storeGrade: String = "",
    val district: String = "",
    val intersection: String = "",
    val haveAnswer: String = "",
    val browse: Int? = null,
    val uploadNum: Int? = null,
    val count: Int? = null,
)

data class StoreInfo(
    val id: String,
    val storeName: String,
    val addTime: String = "",
    val storeType: String = "",
    val storeSubject: String = "",
    val storeGrade: String = "",
    val district: String = "",
    val intersection: String = "",
    val pdfPaper: String = "",
    val pdfAnswer: String = "",
    val wordPaper: String = "",
    val wordAnswer: String = "",
    val haveAnswer: String = "",
    val paperType: String = "",
    val browse: Int? = null,
    val uploadNum: Int? = null,
)

data class SearchOptions(
    val keyword: String? = null,
    val year: Int? = null,
    val region: String? = null,
    val grade: String? = null,
    val subject: String? = null,
    val page: Int = 1,
)

data class PdfTextItem(
    val text: String,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val fontSize: Double,
)

data class PdfTextLine(
    val text: String,
    val items: List<PdfTextItem>,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val fontSize: Double,
)

data class PdfPageText(
    val pageNo: Int,
    val width: Int,
    val height: Int,
    val lines: List<PdfTextLine>,
    val reliable: Boolean,
)

data class CapturedPage(
    val pageNo: Int,
    val localPath: String,
    val sha256: String,
    val width: Int,
    val height: Int,
    val cached: Boolean,
    val text: PdfPageText? = null,
)

data class SavedPdf(
    val localPath: String,
    val sha256: String,
    val byteSize: Int,
    val pageCount: Int,
    val textLayerPages: Int,
    val sourceUrl: String,
)

data class OpenedPaper(
    val detail: StoreInfo,
    val pages: List<CapturedPage>,
    val pdf: SavedPdf,
)

data class PixelBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class FigureLocation(
    val imageIndex: Int,
    val bbox1000: List<Int>,
    val confidence: Double,
    val kind: ImageKind,
)

data class CrawlCheckpoint(
    val keyword: String? = null,
    val page: Int? = null,
    val paperId: String? = null,
    val previewPage: Int? = null,
    val cropIndex: Int? = null,
) {
    fun toJson(): String = JSONObject().apply {
        if (keyword != null) put("keyword", keyword)
        if (page != null) put("page", page)
        if (paperId != null) put("paperId", paperId)
        if (previewPage != null) put("previewPage", previewPage)
        if (cropIndex != null) put("cropIndex", cropIndex)
    }.toString()

    companion object {
        fun fromJson(raw: String): CrawlCheckpoint {
            val obj = JSONObject(raw)
            return CrawlCheckpoint(
                keyword = if (obj.has("keyword") && !obj.isNull("keyword")) obj.getString("keyword") else null,
                page = if (obj.has("page") && !obj.isNull("page")) obj.getInt("page") else null,
                paperId = if (obj.has("paperId") && !obj.isNull("paperId")) obj.getString("paperId") else null,
                previewPage = if (obj.has("previewPage") && !obj.isNull("previewPage")) obj.getInt("previewPage") else null,
                cropIndex = if (obj.has("cropIndex") && !obj.isNull("cropIndex")) obj.getInt("cropIndex") else null,
            )
        }
    }
}

data class NetworkStats(
    var requests: Int = 0,
    var failed: Int = 0,
    var rateLimited: Boolean = false,
)

data class VisionUsage(
    var requests: Int = 0,
    var images: Int = 0,
    var cacheHits: Int = 0,
    var verifications: Int = 0,
    var formulaReviews: Int = 0,
    var failed: Int = 0,
)

data class CrawlSummary(
    var scannedPapers: Int = 0,
    var newPapers: Int = 0,
    var existingPapers: Int = 0,
    var scannedQuestions: Int = 0,
    var newQuestions: Int = 0,
    var duplicates: Int = 0,
    var updated: Int = 0,
    var pageCacheHits: Int = 0,
    var pdfPapers: Int = 0,
    var textOnlyQuestions: Int = 0,
    var savedPdfs: Int = 0,
    var failedPdfs: Int = 0,
)

data class CrawlRunRecord(
    val id: Long,
    val startedAt: String,
    val finishedAt: String?,
    val newPapers: Int,
    val newQuestions: Int,
    val updatedQuestions: Int,
    val duplicateQuestions: Int,
    val networkRequests: Int,
    val cacheHits: Int,
    val visionRequests: Int,
    val visionCacheHits: Int,
    val failedRequests: Int,
)

data class PaperSummaryRow(
    val id: Long,
    val remoteId: String,
    val title: String,
    val year: Int?,
    val region: String?,
    val grade: String?,
    val subject: String?,
    val examType: String?,
    val sourceUrl: String,
    val firstSeenAt: String,
    val lastSeenAt: String,
    val questionCount: Int,
    val pdfPath: String?,
    val pdfPageCount: Int,
    val textLayerPages: Int,
)

data class AssetRecord(
    val localPath: String,
    val sha256: String,
    val mimeType: String,
)

data class QuestionWithDetails(
    val id: Long,
    val questionNo: String,
    val questionType: QuestionType,
    val stemMarkdown: String,
    val answer: String?,
    val analysis: String?,
    val visionConfidence: Double?,
    val reviewStatus: String,
    val questionCropPath: String?,
    val extractionMethod: String?,
    val sourcePages: List<Int>,
    val options: List<ExtractedOption>,
    val assets: List<AssetRecord>,
    val sourceTitles: List<String> = emptyList(),
)

data class ReviewQuestionItem(
    val questionId: Long,
    val questionType: QuestionType,
    val stemMarkdown: String,
    val visionConfidence: Double,
    val questionCropPath: String?,
    val reviewStatus: String,
    val extractionMethod: String?,
    val formulaCropPath: String?,
    val formulaMarkdown: String?,
    val options: List<ExtractedOption>,
    val assets: List<AssetRecord>,
)

object JsonSchemas {
    private val extractedQuestionKeys = setOf(
        "number",
        "type",
        "stem_markdown",
        "options",
        "images",
        "confidence",
        "uncertain_regions",
        "continues_from_previous_page",
        "continues_on_next_page",
    )
    private val optionKeys = setOf("label", "markdown")
    private val imageKeys = setOf("type", "path", "description")
    private val visionResultKeys = setOf("paper_id", "page", "questions")

    fun parseIdField(obj: JSONObject, key: String = "id"): String {
        if (!obj.has(key) || obj.isNull(key)) {
            throw IllegalArgumentException("Missing $key field")
        }
        val raw = obj.get(key)
        return when (raw) {
            is Number -> raw.toString()
            is String -> raw
            else -> throw IllegalArgumentException("Invalid $key type")
        }
    }

    private fun JSONObject.optStringOrEmpty(key: String): String {
        return if (!has(key) || isNull(key)) "" else optString(key, "")
    }

    fun parseProductsResponse(rawJson: String): Triple<Int, String, List<PaperListItem>> {
        val obj = JSONObject(rawJson)
        val status = obj.getInt("status")
        val msg = obj.optStringOrEmpty("msg")
        val dataArr = obj.optJSONArray("data") ?: JSONArray()
        val items = ArrayList<PaperListItem>(dataArr.length())
        for (i in 0 until dataArr.length()) {
            val row = dataArr.optJSONObject(i) ?: continue
            // Jingshibang returns a placeholder entry [{"count":0,"productid_str":""}] (no id/store_name)
            // when a search or filter matches 0 papers; skip any row without a valid id & store_name.
            if (!row.has("id") || row.isNull("id") || !row.has("store_name") || row.isNull("store_name")) {
                continue
            }
            val storeName = row.optStringOrEmpty("store_name")
            if (storeName.isBlank()) continue
            items.add(
                PaperListItem(
                    id = parseIdField(row, "id"),
                    storeName = storeName,
                    addTime = row.optStringOrEmpty("add_time"),
                    storeType = row.optStringOrEmpty("store_type"),
                    storeSubject = row.optStringOrEmpty("store_subject"),
                    storeGrade = row.optStringOrEmpty("store_grade"),
                    district = row.optStringOrEmpty("district"),
                    intersection = row.optStringOrEmpty("intersection"),
                    haveAnswer = row.optStringOrEmpty("have_answer"),
                    browse = if (row.has("browse") && !row.isNull("browse")) row.optInt("browse") else null,
                    uploadNum = if (row.has("upload_num") && !row.isNull("upload_num")) row.optInt("upload_num") else null,
                    count = if (row.has("count") && !row.isNull("count")) row.optInt("count") else null,
                )
            )
        }
        return Triple(status, msg, items)
    }

    fun parseProductDetailResponse(rawJson: String): Triple<Int, String, Pair<Int?, StoreInfo>> {
        val obj = JSONObject(rawJson)
        val status = obj.getInt("status")
        val msg = obj.optStringOrEmpty("msg")
        val data = obj.getJSONObject("data")
        val uid = if (data.has("uid") && !data.isNull("uid")) data.optInt("uid", -1).takeIf { it >= 0 } else null
        val info = data.getJSONObject("storeInfo")
        val storeInfo = StoreInfo(
            id = parseIdField(info, "id"),
            storeName = info.optStringOrEmpty("store_name"),
            addTime = info.optStringOrEmpty("add_time"),
            storeType = info.optStringOrEmpty("store_type"),
            storeSubject = info.optStringOrEmpty("store_subject"),
            storeGrade = info.optStringOrEmpty("store_grade"),
            district = info.optStringOrEmpty("district"),
            intersection = info.optStringOrEmpty("intersection"),
            pdfPaper = info.optStringOrEmpty("pdf_paper"),
            pdfAnswer = info.optStringOrEmpty("pdf_answer"),
            wordPaper = info.optStringOrEmpty("word_paper"),
            wordAnswer = info.optStringOrEmpty("word_answer"),
            haveAnswer = info.optStringOrEmpty("have_answer"),
            paperType = info.optStringOrEmpty("paper_type"),
            browse = if (info.has("browse") && !info.isNull("browse")) info.optInt("browse") else null,
            uploadNum = if (info.has("upload_num") && !info.isNull("upload_num")) info.optInt("upload_num") else null,
        )
        return Triple(status, msg, uid to storeInfo)
    }

    fun parseExtractedOption(obj: JSONObject): ExtractedOption {
        val label = obj.optStringOrEmpty("label").trim()
        if (label.isEmpty() || label.length > 8) {
            throw IllegalArgumentException("Option label must be 1..8 chars")
        }
        val markdown = obj.optStringOrEmpty("markdown")
        return ExtractedOption(label = label, markdown = markdown)
    }

    fun parseExtractedImage(obj: JSONObject): ExtractedImage {
        val kind = ImageKind.fromWire(obj.optStringOrEmpty("type").ifBlank { "other" })
        val path = obj.optStringOrEmpty("path")
        val desc = if (obj.has("description") && !obj.isNull("description")) obj.optString("description", "") else null
        return ExtractedImage(type = kind, path = path, description = desc)
    }

    fun parseExtractedQuestion(obj: JSONObject): ExtractedQuestion {
        val continuesPrev = obj.optBoolean("continues_from_previous_page", false)
        val number = runCatching { parseIdField(obj, "number") }.getOrElse {
            if (continuesPrev) "continuation" else "0"
        }
        val type = if (obj.has("type") && !obj.isNull("type")) QuestionType.fromWire(obj.optString("type", "unknown")) else QuestionType.UNKNOWN
        val rawStem = obj.optStringOrEmpty("stem_markdown")

        val options = mutableListOf<ExtractedOption>()
        if (obj.has("options") && !obj.isNull("options")) {
            val arr = obj.optJSONArray("options")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val oObj = arr.optJSONObject(i) ?: continue
                    runCatching { parseExtractedOption(oObj) }.getOrNull()?.let { options.add(it) }
                }
            }
        }
        val images = mutableListOf<ExtractedImage>()
        if (obj.has("images") && !obj.isNull("images")) {
            val arr = obj.optJSONArray("images")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val imgObj = arr.optJSONObject(i) ?: continue
                    runCatching { parseExtractedImage(imgObj) }.getOrNull()?.let { images.add(it) }
                }
            }
        }
        val stem = when {
            rawStem.isNotBlank() -> rawStem
            continuesPrev -> ""
            images.isNotEmpty() -> "[见原卷题图]"
            options.isNotEmpty() -> "（见下列选项）"
            else -> throw IllegalArgumentException("stem_markdown must be non-empty")
        }
        val rawConf = if (obj.has("confidence") && !obj.isNull("confidence")) obj.optDouble("confidence", 0.85) else 0.85
        val confidence = if (rawConf.isNaN()) 0.85 else rawConf.coerceIn(0.0, 1.0)
        val uncertain = mutableListOf<String>()
        if (obj.has("uncertain_regions") && !obj.isNull("uncertain_regions")) {
            val arr = obj.optJSONArray("uncertain_regions")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { uncertain.add(it) }
                }
            }
        }
        return ExtractedQuestion(
            number = number,
            type = type,
            stemMarkdown = stem,
            options = options,
            images = images,
            confidence = confidence,
            uncertainRegions = uncertain,
            continuesFromPreviousPage = continuesPrev,
            continuesOnNextPage = obj.optBoolean("continues_on_next_page", false),
        )
    }

    fun parseVisionResult(
        rawJson: String,
        expectedPaperId: String,
        expectedPage: Int,
        allowCollapsedVerifyObject: Boolean = false,
    ): List<ExtractedQuestion> {
        var obj = JSONObject(rawJson)
        if (!obj.has("questions") && (allowCollapsedVerifyObject || obj.has("stem_markdown"))) {
            val single = parseExtractedQuestion(obj)
            obj = JSONObject().apply {
                put("paper_id", expectedPaperId)
                put("page", expectedPage)
                put("questions", JSONArray().put(questionToJsonObject(single)))
            }
        }
        val qArr = obj.optJSONArray("questions")
            ?: throw IllegalArgumentException("Vision result missing questions array")
        val result = ArrayList<ExtractedQuestion>(qArr.length())
        for (i in 0 until qArr.length()) {
            val qObj = qArr.optJSONObject(i) ?: continue
            val stemBlank = qObj.isNull("stem_markdown") || qObj.optString("stem_markdown", "").isBlank()
            val optsEmpty = qObj.optJSONArray("options")?.length()?.let { it == 0 } ?: true
            val imgsEmpty = qObj.optJSONArray("images")?.length()?.let { it == 0 } ?: true
            if (stemBlank && optsEmpty && imgsEmpty) {
                // Skip empty non-question placeholder items (e.g. cover/section-title crop)
                continue
            }
            result.add(parseExtractedQuestion(qObj))
        }
        return result
    }

    fun parseExtractedQuestionArray(rawJson: String): List<ExtractedQuestion> {
        val arr = JSONArray(rawJson)
        return (0 until arr.length()).map { parseExtractedQuestion(arr.getJSONObject(it)) }
    }

    fun extractedQuestionsToJsonArray(questions: List<ExtractedQuestion>): String {
        val arr = JSONArray()
        for (q in questions) arr.put(questionToJsonObject(q))
        return arr.toString()
    }

    fun questionToJsonObject(q: ExtractedQuestion): JSONObject = JSONObject().apply {
        put("number", q.number)
        put("type", q.type.wire)
        put("stem_markdown", q.stemMarkdown)
        put("options", JSONArray().apply {
            for (opt in q.options) {
                put(JSONObject().apply {
                    put("label", opt.label)
                    put("markdown", opt.markdown)
                })
            }
        })
        put("images", JSONArray().apply {
            for (img in q.images) {
                put(JSONObject().apply {
                    put("type", img.type.wire)
                    put("path", img.path)
                    if (img.description != null) put("description", img.description)
                })
            }
        })
        put("confidence", q.confidence)
        put("uncertain_regions", JSONArray().apply {
            for (r in q.uncertainRegions) put(r)
        })
        put("continues_from_previous_page", q.continuesFromPreviousPage)
        put("continues_on_next_page", q.continuesOnNextPage)
    }

    private fun assertStrictKeys(obj: JSONObject, allowed: Set<String>, label: String) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in allowed) {
                throw IllegalArgumentException("Unexpected key '$k' in $label")
            }
        }
    }
}
