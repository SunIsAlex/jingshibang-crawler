package com.jingshibang.crawler.pdf

import android.graphics.Bitmap
import com.jingshibang.crawler.model.PdfTextItem
import com.jingshibang.crawler.model.PixelBox
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class GreyRaster(
    val data: ByteArray,
    val width: Int,
    val height: Int,
)

data class RegionAnalysis(
    val top: Int,
    val bottom: Int,
    val empty: Boolean,
    val residualInkRatio: Double,
    val figures: List<PixelBox>,
)

object RegionRaster {
    private const val DARK_THRESHOLD = 200

    fun bitmapToGreyRaster(bitmap: Bitmap): GreyRaster {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val grey = ByteArray(w * h)
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val luma = (77 * r + 150 * g + 29 * b) ushr 8
            val flat = if (a == 255) luma else (luma * a + 255 * (255 - a)) / 255
            grey[i] = flat.toByte()
        }
        return GreyRaster(data = grey, width = w, height = h)
    }

    fun analyzeRegion(
        raster: GreyRaster,
        bandTop: Double,
        bandBottom: Double,
        textItems: List<PdfTextItem>,
    ): RegionAnalysis {
        val width = raster.width
        val height = raster.height
        val data = raster.data
        val top = max(0, floor(bandTop).toInt())
        val bottom = min(height, ceil(bandBottom).toInt())
        val rows = max(0, bottom - top)
        val masked = ByteArray(width * rows)

        for (item in textItems) {
            val x1 = max(0, floor(item.left).toInt() - 2)
            val x2 = min(width, ceil(item.right).toInt() + 2)
            val y1 = max(top, floor(item.top).toInt() - 2)
            val y2 = min(bottom, ceil(item.bottom).toInt() + 2)
            for (y in y1 until y2) {
                val rowBase = (y - top) * width
                for (x in x1 until x2) {
                    masked[rowBase + x] = 1
                }
            }
        }

        var firstInk = -1
        var lastInk = -1
        var residual = 0
        val residualRows = IntArray(rows)

        for (y in top until bottom) {
            var rowInk = false
            val imgBase = y * width
            val maskBase = (y - top) * width
            for (x in 0 until width) {
                val luma = data[imgBase + x].toInt() and 0xFF
                if (luma >= DARK_THRESHOLD) continue
                rowInk = true
                if (masked[maskBase + x].toInt() == 0) {
                    residual += 1
                    residualRows[y - top] += 1
                }
            }
            if (rowInk) {
                if (firstInk < 0) firstInk = y
                lastInk = y + 1
            }
        }

        if (firstInk < 0) {
            return RegionAnalysis(top = top, bottom = bottom, empty = true, residualInkRatio = 0.0, figures = emptyList())
        }

        val figures = mutableListOf<PixelBox>()
        var start = -1
        var lastRow = -1

        fun flush() {
            if (start < 0 || lastRow - start + 1 < 40) return
            var left = width
            var right = -1
            for (y in (top + start)..(top + lastRow)) {
                val imgBase = y * width
                val maskBase = (y - top) * width
                for (x in 0 until width) {
                    val luma = data[imgBase + x].toInt() and 0xFF
                    if (luma < DARK_THRESHOLD && masked[maskBase + x].toInt() == 0) {
                        if (x < left) left = x
                        if (x + 1 > right) right = x + 1
                    }
                }
            }
            if (right - left < 40) return
            val box = PixelBox(left = left, top = top + start, right = right, bottom = top + lastRow + 1)
            figures.add(includeLabels(box, textItems, width, height))
        }

        for (row in 0..rows) {
            if (row < rows && residualRows[row] > 0) {
                if (start < 0) start = row
                lastRow = row
                continue
            }
            if (start >= 0 && (row == rows || row - lastRow > 12)) {
                flush()
                start = -1
            }
        }

        return RegionAnalysis(
            top = firstInk,
            bottom = lastInk,
            empty = false,
            residualInkRatio = residual.toDouble() / max(1, width * rows),
            figures = figures,
        )
    }

    /** Grow a figure box so short in-figure labels (point names, axis labels) are not cut off. */
    private fun includeLabels(box: PixelBox, items: List<PdfTextItem>, width: Int, height: Int): PixelBox {
        var left = box.left.toDouble()
        var top = box.top.toDouble()
        var right = box.right.toDouble()
        var bottom = box.bottom.toDouble()
        for (item in items) {
            if (item.text.trim().length > 3) continue
            val reach = item.fontSize
            val near = item.right >= box.left - reach &&
                item.left <= box.right + reach &&
                item.bottom >= box.top - reach &&
                item.top <= box.bottom + reach
            if (!near) continue
            left = min(left, item.left)
            right = max(right, item.right)
            top = min(top, item.top)
            bottom = max(bottom, item.bottom)
        }
        val padding = 10
        return PixelBox(
            left = max(0, floor(left).toInt() - padding),
            top = max(0, floor(top).toInt() - padding),
            right = min(width, ceil(right).toInt() + padding),
            bottom = min(height, ceil(bottom).toInt() + padding),
        )
    }
}
