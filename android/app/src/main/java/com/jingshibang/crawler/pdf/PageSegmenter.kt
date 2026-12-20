package com.jingshibang.crawler.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class QuestionCrop(
    val path: String,
    val page: Int,
    val index: Int,
    val top: Int,
    val height: Int,
    val width: Int,
)

class PageSegmenter(private val outputRoot: File) {
    private data class Band(var top: Int, var bottom: Int)

    fun segment(pagePath: String, paperId: String, pageNo: Int): List<QuestionCrop> {
        val pageFile = File(pagePath)
        val bmp = BitmapFactory.decodeFile(pageFile.absolutePath)
            ?: throw IllegalStateException("Cannot decode page image: $pagePath")
        try {
            val raster = RegionRaster.bitmapToGreyRaster(bmp)
            val crops = planBands(raster)
            val outputDir = File(outputRoot, paperId)
            if (!outputDir.exists()) outputDir.mkdirs()

            val result = mutableListOf<QuestionCrop>()
            val scale = max(1.0, raster.height / 1718.0)
            val padding = (24.0 * scale).roundToInt()

            crops.forEachIndexed { idx, crop ->
                val top = max(0, crop.first - padding)
                val cropHeight = min(raster.height - top, crop.second - top + padding)
                if (cropHeight <= 0) return@forEachIndexed
                val outFile = File(
                    outputDir,
                    "$paperId-p${pageNo.toString().padStart(3, '0')}-c${(idx + 1).toString().padStart(2, '0')}.png",
                )
                val sub = Bitmap.createBitmap(bmp, 0, top, raster.width, cropHeight)
                try {
                    FileOutputStream(outFile).use { fos ->
                        sub.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                } finally {
                    sub.recycle()
                }
                result.add(
                    QuestionCrop(
                        path = outFile.absolutePath,
                        page = pageNo,
                        index = idx + 1,
                        top = top,
                        height = cropHeight,
                        width = raster.width,
                    ),
                )
            }

            if (result.isEmpty()) {
                val outFile = File(outputDir, "$paperId-p${pageNo.toString().padStart(3, '0')}-c01.png")
                pageFile.copyTo(outFile, overwrite = true)
                result.add(
                    QuestionCrop(
                        path = outFile.absolutePath,
                        page = pageNo,
                        index = 1,
                        top = 0,
                        height = raster.height,
                        width = raster.width,
                    ),
                )
            }
            return result
        } finally {
            bmp.recycle()
        }
    }

    internal fun planBands(raster: GreyRaster): List<Pair<Int, Int>> {
        val darkThreshold = 225
        val minimumDarkRatio = 0.004
        val occupied = BooleanArray(raster.height)
        for (y in 0 until raster.height) {
            var dark = 0
            val base = y * raster.width
            for (x in 0 until raster.width) {
                if ((raster.data[base + x].toInt() and 0xFF) < darkThreshold) dark += 1
            }
            occupied[y] = dark.toDouble() / raster.width >= minimumDarkRatio
        }
        val scale = max(1.0, raster.height / 1718.0)
        val bands = findBands(occupied, (18.0 * scale).roundToInt())
            .filter { it.bottom - it.top >= 8.0 * scale }
        return groupBands(
            bands = bands,
            pageHeight = raster.height,
            maxHeight = (520.0 * scale).roundToInt(),
            minHeight = (140.0 * scale).roundToInt(),
        ).map { it.top to it.bottom }
    }

    private fun findBands(rows: BooleanArray, mergeGap: Int): List<Band> {
        val raw = mutableListOf<Band>()
        var start: Int? = null
        for (idx in 0..rows.size) {
            val active = idx < rows.size && rows[idx]
            if (active && start == null) start = idx
            if (!active && start != null) {
                raw.add(Band(start, idx))
                start = null
            }
        }
        val merged = mutableListOf<Band>()
        for (band in raw) {
            val prev = merged.lastOrNull()
            if (prev != null && band.top - prev.bottom <= mergeGap) {
                prev.bottom = band.bottom
            } else {
                merged.add(Band(band.top, band.bottom))
            }
        }
        return merged
    }

    private fun groupBands(bands: List<Band>, pageHeight: Int, maxHeight: Int, minHeight: Int): List<Band> {
        if (bands.isEmpty()) return emptyList()
        val groups = mutableListOf<Band>()
        var current = Band(bands[0].top, bands[0].bottom)
        for (band in bands.drop(1)) {
            val proposedHeight = band.bottom - current.top
            if (proposedHeight > maxHeight && current.bottom - current.top >= minHeight) {
                groups.add(current)
                current = Band(band.top, band.bottom)
            } else {
                current.bottom = band.bottom
            }
        }
        groups.add(current)
        if (groups.size > 1) {
            val last = groups.last()
            if (last.bottom - last.top < minHeight) {
                groups[groups.size - 2].bottom = last.bottom
                groups.removeAt(groups.size - 1)
            }
        }
        return groups.map { Band(max(0, it.top), min(pageHeight, it.bottom)) }
    }
}
