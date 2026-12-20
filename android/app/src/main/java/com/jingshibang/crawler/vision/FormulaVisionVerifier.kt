package com.jingshibang.crawler.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.jingshibang.crawler.config.AppDirs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

data class FormulaVerifyResult(
    val formula: String,
    val confidence: Double,
    val cropPath: String,
)

class FormulaVisionVerifier(
    private val extractor: VisionExtractor,
    private val dirs: AppDirs,
) {
    suspend fun verifyCenterRegion(
        questionCropPath: String,
        paperId: String,
        questionNo: String,
        page: Int,
    ): FormulaVerifyResult {
        val bmp = BitmapFactory.decodeFile(questionCropPath)
            ?: throw IllegalStateException("Cannot decode question crop: $questionCropPath")
        val pngBytes: ByteArray
        val outFile: File
        try {
            val width = max(1, bmp.width)
            val height = max(1, bmp.height)
            val cropHeight = max(80, (height * 0.45).toInt())
            val top = max(0, (height - cropHeight) / 2)
            val actualHeight = min(cropHeight, height - top)
            val outputDir = File(dirs.formulaCropsDir, paperId)
            if (!outputDir.exists()) outputDir.mkdirs()
            outFile = File(outputDir, "$paperId-q$questionNo-f01.png")
            val sub = Bitmap.createBitmap(bmp, 0, top, width, actualHeight)
            try {
                val baos = ByteArrayOutputStream()
                sub.compress(Bitmap.CompressFormat.PNG, 100, baos)
                pngBytes = baos.toByteArray()
                FileOutputStream(outFile).use { it.write(pngBytes) }
            } finally {
                sub.recycle()
            }
        } finally {
            bmp.recycle()
        }
        val result = extractor.verifyFormula(pngBytes, paperId, page)
        return FormulaVerifyResult(
            formula = result.stemMarkdown,
            confidence = result.confidence,
            cropPath = outFile.absolutePath,
        )
    }
}
