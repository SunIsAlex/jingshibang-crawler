package com.jingshibang.crawler.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.jingshibang.crawler.config.AppDirs
import com.jingshibang.crawler.model.AssetRecord
import com.jingshibang.crawler.model.FigureLocation
import com.jingshibang.crawler.model.PixelBox
import com.jingshibang.crawler.pdf.RegionRaster
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.atomicWriteBytes
import com.jingshibang.crawler.util.sha256Hex
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class PaperImageCandidate(
    val questionId: Long,
    val questionNo: String,
    val stemMarkdown: String,
    val sourcePagesJson: String,
)

interface FigureRefinerStore {
    fun listPaperImageCandidates(remoteId: String): List<PaperImageCandidate>
    fun replaceQuestionAssets(questionId: Long, assets: List<AssetRecord>)
    fun getFigureLocationCache(imageHash: String, questionHash: String, model: String, promptVersion: String): List<FigureLocation>?
    fun putFigureLocationCache(imageHash: String, questionHash: String, model: String, promptVersion: String, locations: List<FigureLocation>)
}

data class FigureRefineSummary(
    val questions: Int,
    val refined: Int,
    val preserved: Int,
    val assets: Int,
    val visionRequests: Int,
    val cacheHits: Int,
)

class FigureAssetRefiner(
    private val store: FigureRefinerStore,
    private val provider: VisionProvider,
    private val dirs: AppDirs,
    private val budget: VisionBudgetGuard = VisionBudgetGuard(),
    private val promptVersionBase: String = "v1",
) {
    suspend fun refinePaper(remoteId: String): FigureRefineSummary {
        val candidates = store.listPaperImageCandidates(remoteId)
        var refined = 0
        var preserved = 0
        var assetCount = 0
        var visionRequests = 0
        var cacheHits = 0

        for (candidate in candidates) {
            val pagesArr = JSONArray(candidate.sourcePagesJson)
            val sourcePages = (0 until pagesArr.length())
                .mapNotNull { idx -> pagesArr.optInt(idx, -1).takeIf { it > 0 } }
                .distinct()
                .take(3)
            val pageFiles = sourcePages.map { pageNo ->
                File(dirs.rawPagesDir, "$remoteId/page-${pageNo.toString().padStart(3, '0')}.png")
            }
            if (pageFiles.isEmpty() || pageFiles.any { !it.exists() }) {
                AppLogger.warn("FIGURE", mapOf("q" to candidate.questionNo, "action" to "preserve", "reason" to "source-page-missing"))
                preserved += 1
                continue
            }
            val pageBuffers = pageFiles.map { it.readBytes() }
            val hashInput = ByteArrayOutputStream()
            for (buf in pageBuffers) {
                hashInput.write(buf.size.toString().toByteArray(Charsets.UTF_8))
                hashInput.write(buf)
            }
            val imageHash = sha256Hex(hashInput.toByteArray())
            val questionHash = sha256Hex(candidate.stemMarkdown)
            val promptVersion = "$promptVersionBase:figure-v1"

            var locations = store.getFigureLocationCache(imageHash, questionHash, provider.model, promptVersion)
            if (locations != null) {
                budget.recordCacheHit()
                cacheHits += 1
            } else {
                budget.assertCanRequest(pageBuffers.size)
                budget.recordRequest(pageBuffers.size)
                visionRequests += 1
                locations = provider.locateFigures(
                    images = pageBuffers,
                    paperId = remoteId,
                    questionNo = candidate.questionNo,
                    stemMarkdown = candidate.stemMarkdown,
                    promptVersion = promptVersion,
                )
                store.putFigureLocationCache(imageHash, questionHash, provider.model, promptVersion, locations)
            }

            val valid = locations.filter { it.confidence >= 0.72 && it.imageIndex < pageBuffers.size }
            val assets = mutableListOf<AssetRecord>()
            if (!dirs.assetsDir.exists()) dirs.assetsDir.mkdirs()

            for (loc in valid) {
                val cropped = cropFigure(pageBuffers[loc.imageIndex], loc) ?: continue
                val assetHash = sha256Hex(cropped)
                val outFile = File(dirs.assetsDir, "$assetHash.png")
                if (!outFile.exists()) {
                    atomicWriteBytes(outFile, cropped)
                }
                if (assets.none { it.sha256 == assetHash }) {
                    assets.add(
                        AssetRecord(
                            localPath = outFile.absolutePath,
                            sha256 = assetHash,
                            mimeType = "image/png",
                        ),
                    )
                }
            }

            if (assets.isEmpty()) {
                AppLogger.warn("FIGURE", mapOf("q" to candidate.questionNo, "action" to "preserve", "reason" to "no-valid-bbox"))
                preserved += 1
                continue
            }

            store.replaceQuestionAssets(candidate.questionId, assets)
            refined += 1
            assetCount += assets.size
            AppLogger.info("FIGURE", mapOf("q" to candidate.questionNo, "refined" to true, "assets" to assets.size))
        }

        return FigureRefineSummary(
            questions = candidates.size,
            refined = refined,
            preserved = preserved,
            assets = assetCount,
            visionRequests = visionRequests,
            cacheHits = cacheHits,
        )
    }

    private fun cropFigure(pageBytes: ByteArray, location: FigureLocation): ByteArray? {
        val bmp = BitmapFactory.decodeByteArray(pageBytes, 0, pageBytes.size) ?: return null
        try {
            val raster = RegionRaster.bitmapToGreyRaster(bmp)
            val width = raster.width
            val height = raster.height
            val seedY1 = location.bbox1000[1]
            val seedY2 = location.bbox1000[3]
            val seedTop = floor(seedY1 / 1_000.0 * height).toInt()
            val seedBottom = ceil(seedY2 / 1_000.0 * height).toInt()
            val snapped = findInkSnappedBox(raster.data, width, height, seedTop, seedBottom) ?: return null

            val padding = 12
            val left = max(0, snapped.left - padding)
            val top = max(0, snapped.top - padding)
            val right = min(width, snapped.right + padding)
            val bottom = min(height, snapped.bottom + padding)
            val cropWidth = right - left
            val cropHeight = bottom - top
            val areaRatio = (cropWidth.toDouble() * cropHeight.toDouble()) / max(1, width * height)
            if (cropWidth < 40 || cropHeight < 40 || areaRatio < 0.001 || areaRatio > 0.65) {
                return null
            }
            val sub = Bitmap.createBitmap(bmp, left, top, cropWidth, cropHeight)
            try {
                val out = ByteArrayOutputStream()
                sub.compress(Bitmap.CompressFormat.PNG, 100, out)
                return out.toByteArray()
            } finally {
                sub.recycle()
            }
        } finally {
            bmp.recycle()
        }
    }

    companion object {
        fun findInkSnappedBox(
            data: ByteArray,
            width: Int,
            height: Int,
            seedTop: Int,
            seedBottom: Int,
        ): PixelBox? {
            val occupied = BooleanArray(height)
            for (y in 0 until height) {
                var hasInk = false
                val base = y * width
                for (x in 0 until width) {
                    if ((data[base + x].toInt() and 0xFF) < 210) {
                        hasInk = true
                        break
                    }
                }
                occupied[y] = hasInk
            }

            val bands = mutableListOf<Pair<Int, Int>>()
            var start: Int? = null
            var lastInk = -1
            for (y in 0..height) {
                if (y < height && occupied[y]) {
                    if (start == null) start = y
                    lastInk = y
                }
                if (start != null && (y == height || y - lastInk > 8)) {
                    if (lastInk - start + 1 >= 40) {
                        bands.add(start to (lastInk + 1))
                    }
                    start = null
                }
            }

            fun overlap(band: Pair<Int, Int>): Int {
                return max(0, min(seedBottom, band.second) - max(seedTop, band.first))
            }

            val band = bands.maxByOrNull { overlap(it) } ?: return null
            if (overlap(band) <= 0) return null

            var left = width
            var right = -1
            for (y in band.first until band.second) {
                val base = y * width
                for (x in 0 until width) {
                    if ((data[base + x].toInt() and 0xFF) < 210) {
                        if (x < left) left = x
                        if (x > right) right = x
                    }
                }
            }
            return if (right < left) null else PixelBox(left = left, top = band.first, right = right + 1, bottom = band.second)
        }
    }
}
