package com.shimul.astrocam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.sqrt
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * Memory-bounded JPEG frame registration and robust temporal blend.
 * Images are deliberately downsampled for on-device thermal/memory safety.
 */
internal object AstroProcessor {
    data class Result(val bitmap: Bitmap, val alignedFrames: Int, val shifts: List<Pair<Int, Int>>)
    private data class Alignment(val dx: Int, val dy: Int, val rotationDegrees: Float)

    fun process(files: List<File>, mode: String, enhance: Boolean, darkFrame: File? = null): Result {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(files.first().absolutePath, bounds)
        val sourcePixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
        // Bound aggregate decoded frame memory, not only the size of one camera frame.
        // A 24-million-pixel working-set target keeps 30-frame 200 MP sessions practical on phones.
        var sampleSize = 1
        while (sourcePixels / (sampleSize.toLong() * sampleSize) * files.size > 24_000_000L && sampleSize < 32) {
            sampleSize *= 2
        }
        var width = 0
        var height = 0
        val pixels = mutableListOf<IntArray>()
        files.forEach { file ->
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return@forEach
            if (width == 0) { width = bitmap.width; height = bitmap.height }
            if (bitmap.width == width && bitmap.height == height) {
                pixels += IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
            }
            bitmap.recycle()
        }
        require(pixels.isNotEmpty()) { "No readable frames were captured" }
        val darkPixels = darkFrame?.takeIf { it.exists() }?.let { file ->
            val dark = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
            if (dark != null && dark.width == width && dark.height == height) {
                IntArray(width * height).also { dark.getPixels(it, 0, width, 0, 0, width, height) }.also { dark.recycle() }
            } else {
                dark?.recycle()
                null
            }
        }
        val trails = mode == "STAR_TRAILS"
        val alignScale = 8
        val alignWidth = (width + alignScale - 1) / alignScale
        val alignHeight = (height + alignScale - 1) / alignScale
        val refHigh = if (trails) null else highPass(sampleForAlignment(pixels.first(), width, height, alignScale), alignWidth, alignHeight)
        val transforms = mutableListOf(Alignment(0, 0, 0f))
        for (i in 1 until pixels.size) {
            if (trails) transforms += Alignment(0, 0, 0f)
            else {
                val small = sampleForAlignment(pixels[i], width, height, alignScale)
                val t = estimateAlignment(refHigh!!, highPass(small, alignWidth, alignHeight), alignWidth, alignHeight)
                transforms += Alignment(t.dx * alignScale, t.dy * alignScale, t.rotationDegrees)
            }
        }
        val transformParams = transforms.map { t ->
            val radians = t.rotationDegrees * (PI.toFloat() / 180f)
            floatArrayOf(cos(radians), sin(radians), t.dx.toFloat(), t.dy.toFloat())
        }
        val centerX = (width - 1) / 2f
        val centerY = (height - 1) / 2f
        val output = IntArray(width * height)
        val red = IntArray(pixels.size)
        val green = IntArray(pixels.size)
        val blue = IntArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val outIndex = y * width + x
                var brightestColor = 0
                var brightestLuma = -1f
                var count = 0
                for (frame in pixels.indices) {
                    val t = transformParams[frame]
                    val sx = (t[0] * (x - centerX) - t[1] * (y - centerY) + centerX + t[2]).roundToInt()
                    val sy = (t[1] * (x - centerX) + t[0] * (y - centerY) + centerY + t[3]).roundToInt()
                    if (sx !in 0 until width || sy !in 0 until height) continue
                    val p = pixels[frame][sy * width + sx]
                    val dark = darkPixels?.get(sy * width + sx) ?: 0
                    val r = (((p ushr 16) and 255) - ((dark ushr 16) and 255)).coerceAtLeast(0)
                    val g = (((p ushr 8) and 255) - ((dark ushr 8) and 255)).coerceAtLeast(0)
                    val b = ((p and 255) - (dark and 255)).coerceAtLeast(0)
                    if (trails) {
                        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        if (luma > brightestLuma) {
                            brightestLuma = luma
                            brightestColor = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    } else {
                        red[count] = r
                        green[count] = g
                        blue[count] = b
                        count++
                    }
                }
                var r: Int
                var g: Int
                var b: Int
                if (trails) {
                    r = (brightestColor ushr 16) and 255
                    g = (brightestColor ushr 8) and 255
                    b = brightestColor and 255
                } else {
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
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(output, 0, width, 0, 0, width, height)
        val shifts = transforms.map { it.dx to it.dy }
        return Result(result, if (trails) 0 else transforms.size, shifts)
    }

    private fun trimmedMean(values: IntArray, count: Int): Int {
        if (count <= 0) return 0
        if (count < 5) {
            var sum = 0
            for (i in 0 until count) sum += values[i]
            return (sum.toFloat() / count).toInt()
        }
        var mean = 0.0
        for (i in 0 until count) mean += values[i]
        mean /= count
        var variance = 0.0
        for (i in 0 until count) {
            val delta = values[i] - mean
            variance += delta * delta
        }
        val limit = 2.5 * sqrt(variance / count)
        var sum = 0.0
        var accepted = 0
        for (i in 0 until count) {
            if (kotlin.math.abs(values[i] - mean) <= limit) {
                sum += values[i]
                accepted++
            }
        }
        return if (accepted > 0) (sum / accepted).toInt() else mean.toInt()
    }

    private fun sampleForAlignment(pixels: IntArray, width: Int, height: Int, scale: Int): IntArray {
        val smallWidth = (width + scale - 1) / scale
        val smallHeight = (height + scale - 1) / scale
        return IntArray(smallWidth * smallHeight) { index ->
            val x = (index % smallWidth) * scale
            val y = (index / smallWidth) * scale
            pixels[y.coerceAtMost(height - 1) * width + x.coerceAtMost(width - 1)]
        }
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

    /** Estimates translation and small field rotation from high-frequency star structure. */
    private fun estimateAlignment(reference: FloatArray, source: FloatArray, width: Int, height: Int): Alignment {
        var best = Alignment(0, 0, 0f)
        var bestScore = Double.NEGATIVE_INFINITY
        val radius = 6
        val cx = (width - 1) / 2f
        val cy = (height - 1) / 2f
        for (angle in -15..15) {
            val radians = angle * (PI.toFloat() / 180f)
            val c = cos(radians)
            val sn = sin(radians)
            for (dy in -radius..radius) for (dx in -radius..radius) {
                var dot = 0.0
                var aa = 0.0
                var bb = 0.0
                var y = 8
                while (y < height - 8) {
                    var x = 8
                    while (x < width - 8) {
                        val sx = (c * (x - cx) - sn * (y - cy) + cx + dx).roundToInt()
                        val sy = (sn * (x - cx) + c * (y - cy) + cy + dy).roundToInt()
                        if (sx in 1 until width - 1 && sy in 1 until height - 1) {
                            val a = reference[y * width + x]
                            val b = source[sy * width + sx]
                            dot += a * b
                            aa += a * a
                            bb += b * b
                        }
                        x += 5
                    }
                    y += 5
                }
                val score = if (aa > 0 && bb > 0) dot / sqrt(aa * bb) else Double.NEGATIVE_INFINITY
                if (score > bestScore) {
                    bestScore = score
                    best = Alignment(dx, dy, angle.toFloat())
                }
            }
        }
        return best
    }
}
