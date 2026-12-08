package com.shimul.astrocam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.sqrt

/**
 * Memory-bounded JPEG frame registration and robust temporal blend.
 * Images are deliberately downsampled for on-device thermal/memory safety.
 */
internal object AstroProcessor {
    data class Result(val bitmap: Bitmap, val alignedFrames: Int, val shifts: List<Pair<Int, Int>>)

    fun process(files: List<File>, mode: String, enhance: Boolean): Result {
        val bitmaps = files.mapNotNull { file ->
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = 8
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        }
        require(bitmaps.isNotEmpty()) { "No readable frames were captured" }
        val width = bitmaps.first().width
        val height = bitmaps.first().height
        val compatible = bitmaps.filter { it.width == width && it.height == height }
        require(compatible.isNotEmpty()) { "Captured frames have incompatible sizes" }
        val pixels = compatible.map { bitmap ->
            IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        }
        val reference = pixels.first()
        val refHigh = highPass(reference, width, height)
        val shifts = mutableListOf(0 to 0)
        for (i in 1 until pixels.size) shifts += estimateShift(refHigh, highPass(pixels[i], width, height), width, height)
        val output = IntArray(width * height)
        val channels = IntArray(pixels.size)
        val trails = mode == "STAR_TRAILS"
        for (y in 0 until height) {
            for (x in 0 until width) {
                val outIndex = y * width + x
                var maxR = 0; var maxG = 0; var maxB = 0
                var sumR = 0; var sumG = 0; var sumB = 0
                var count = 0
                for (frame in pixels.indices) {
                    val (dx, dy) = shifts[frame]
                    val sx = x + dx
                    val sy = y + dy
                    if (sx !in 0 until width || sy !in 0 until height) continue
                    val p = pixels[frame][sy * width + sx]
                    val r = (p ushr 16) and 255
                    val g = (p ushr 8) and 255
                    val b = p and 255
                    if (trails) {
                        if (r > maxR) maxR = r
                        if (g > maxG) maxG = g
                        if (b > maxB) maxB = b
                    } else {
                        channels[count++] = r
                        sumR += g // temporary accumulation is replaced below by independent channel arrays
                        sumB += b
                    }
                }
                var r: Int
                var g: Int
                var b: Int
                if (trails) {
                    r = maxR; g = maxG; b = maxB
                } else {
                    val red = IntArray(count)
                    val green = IntArray(count)
                    val blue = IntArray(count)
                    var n = 0
                    for (frame in pixels.indices) {
                        val (dx, dy) = shifts[frame]
                        val sx = x + dx; val sy = y + dy
                        if (sx !in 0 until width || sy !in 0 until height) continue
                        val p = pixels[frame][sy * width + sx]
                        red[n] = (p ushr 16) and 255
                        green[n] = (p ushr 8) and 255
                        blue[n] = p and 255
                        n++
                    }
                    r = trimmedMean(red, count)
                    g = trimmedMean(green, count)
                    b = trimmedMean(blue, count)
                }
                if (enhance && mode != "MOON") {
                    r = ((r - 3).coerceAtLeast(0) * 1.13f).toInt().coerceIn(0, 255)
                    g = ((g - 2).coerceAtLeast(0) * 1.10f).toInt().coerceIn(0, 255)
                    b = ((b - 1).coerceAtLeast(0) * 1.12f).toInt().coerceIn(0, 255)
                }
                output[outIndex] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        compatible.forEach { it.recycle() }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(output, 0, width, 0, 0, width, height)
        return Result(result, shifts.size, shifts)
    }

    private fun trimmedMean(values: IntArray, count: Int): Int {
        if (count <= 0) return 0
        values.sort(0, count)
        val start = if (count >= 5) 1 else 0
        val end = if (count >= 5) count - 1 else count
        var sum = 0
        for (i in start until end) sum += values[i]
        return (sum.toFloat() / (end - start).coerceAtLeast(1)).toInt()
    }

    private fun highPass(pixels: IntArray, width: Int, height: Int): FloatArray {
        val result = FloatArray(pixels.size)
        fun gray(i: Int): Float {
            val p = pixels[i]
            return (((p ushr 16) and 255) * 0.30f + ((p ushr 8) and 255) * 0.59f + (p and 255) * 0.11f)
        }
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            val i = y * width + x
            val local = (gray(i - 1) + gray(i + 1) + gray(i - width) + gray(i + width)) * 0.25f
            result[i] = gray(i) - local
        }
        return result
    }

    /** Finds a small translation by correlating high-frequency star/edge structure. */
    private fun estimateShift(reference: FloatArray, source: FloatArray, width: Int, height: Int): Pair<Int, Int> {
        var bestX = 0; var bestY = 0; var best = Double.NEGATIVE_INFINITY
        val radius = 5
        for (dy in -radius..radius) for (dx in -radius..radius) {
            var dot = 0.0; var aa = 0.0; var bb = 0.0
            var y = 8
            while (y < height - 8) {
                var x = 8
                while (x < width - 8) {
                    val a = reference[y * width + x]
                    val b = source[(y + dy) * width + x + dx]
                    dot += a * b
                    aa += a * a
                    bb += b * b
                    x += 3
                }
                y += 3
            }
            val score = if (aa > 0 && bb > 0) dot / sqrt(aa * bb) else Double.NEGATIVE_INFINITY
            if (score > best) { best = score; bestX = dx; bestY = dy }
        }
        return bestX to bestY
    }
}
