package com.shimul.astrocam

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Memory-bounded, non-destructive-style finishing pass for the stacked JPEG preview. */
internal data class EditorSettings(
    val denoise: Float = 0.25f,
    val sharpening: Float = 0.20f,
    val contrast: Float = 1.05f,
    val saturation: Float = 1.08f,
    val blackPoint: Float = 0f,
    val whitePoint: Float = 255f,
    val radialDistortion: Float = 0f,
    val skyProtection: Float = 0f,
    val curveShadows: Float = 64f,
    val curveDarks: Float = 128f,
    val curveLights: Float = 192f,
    val curveHighlights: Float = 240f
)

internal object AstroImageEditor {
    fun apply(source: Bitmap, settings: EditorSettings): Bitmap {
        val width = source.width
        val height = source.height
        val input = IntArray(width * height)
        source.getPixels(input, 0, width, 0, 0, width, height)
        val output = IntArray(input.size)
        val skyMask = if (settings.skyProtection > 0f) AstroAdvancedProcessor.skyMask(source) else null
        val denoise = settings.denoise.coerceIn(0f, 1f)
        val sharpen = settings.sharpening.coerceIn(0f, 1f)
        val contrast = settings.contrast.coerceIn(0.5f, 1.8f)
        val saturation = settings.saturation.coerceIn(0f, 2f)
        val black = settings.blackPoint.coerceIn(0f, 64f)
        val white = settings.whitePoint.coerceIn(191f, 255f).coerceAtLeast(black + 1f)
        fun luma(p: Int): Float = (((p ushr 16) and 255) * 0.2126f +
            ((p ushr 8) and 255) * 0.7152f + (p and 255) * 0.0722f)
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * width + x
            val p = input[i]
            val r0 = (p ushr 16) and 255
            val g0 = (p ushr 8) and 255
            val b0 = p and 255
            val centerY = luma(p)
            var neighborY = 0f
            var nr = 0f; var ng = 0f; var nb = 0f
            var neighbors = 0
            if (x > 0) { val q=input[i-1]; neighborY+=luma(q); nr+=((q ushr 16) and 255); ng+=((q ushr 8) and 255); nb+=(q and 255); neighbors++ }
            if (x+1 < width) { val q=input[i+1]; neighborY+=luma(q); nr+=((q ushr 16) and 255); ng+=((q ushr 8) and 255); nb+=(q and 255); neighbors++ }
            if (y > 0) { val q=input[i-width]; neighborY+=luma(q); nr+=((q ushr 16) and 255); ng+=((q ushr 8) and 255); nb+=(q and 255); neighbors++ }
            if (y+1 < height) { val q=input[i+width]; neighborY+=luma(q); nr+=((q ushr 16) and 255); ng+=((q ushr 8) and 255); nb+=(q and 255); neighbors++ }
            val avgY = if (neighbors > 0) neighborY / neighbors else centerY
            val avgR = if (neighbors > 0) nr / neighbors else r0.toFloat()
            val avgG = if (neighbors > 0) ng / neighbors else g0.toFloat()
            val avgB = if (neighbors > 0) nb / neighbors else b0.toFloat()
            // Preserve local luminance while reducing chroma noise; avoid blurring sharp star edges.
            val edgeWeight = (abs(centerY - avgY) / 48f).coerceIn(0f, 1f)
            val skyWeight = skyMask?.get(i) ?: 0f
            val smooth = denoise * (1f - edgeWeight) * (1f + skyWeight * settings.skyProtection.coerceIn(0f,1f))
            var r = r0 + (avgR - r0) * smooth
            var g = g0 + (avgG - g0) * smooth
            var b = b0 + (avgB - b0) * smooth
            // Suppress isolated hot pixels only when the center is an extreme outlier.
            if (neighbors == 4 && centerY - avgY > 100f) {
                r = r0 * 0.25f + avgR * 0.75f
                g = g0 * 0.25f + avgG * 0.75f
                b = b0 * 0.25f + avgB * 0.75f
            }
            val smoothedY = (r * 0.2126f + g * 0.7152f + b * 0.0722f)
            val sharpenDelta = (centerY - avgY) * sharpen
            r += (smoothedY - avgY).let { if (abs(it) < 0.01f) 0f else sharpenDelta }
            g += sharpenDelta
            b += sharpenDelta
            val yValue = r * 0.2126f + g * 0.7152f + b * 0.0722f
            r = yValue + (r - yValue) * saturation
            g = yValue + (g - yValue) * saturation
            b = yValue + (b - yValue) * saturation
            fun tone(v: Float): Int {
                val stretched = ((v - black) / (white - black) * 255f - 127.5f) * contrast + 127.5f
                return stretched.toInt().coerceIn(0, 255)
            }
            output[i] = (0xFF shl 24) or (tone(r) shl 16) or (tone(g) shl 8) or tone(b)
        }
        val rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.setPixels(output, 0, width, 0, 0, width, height)
        }
        val curve = AstroAdvancedProcessor.curveLut(settings.curveShadows, settings.curveDarks, settings.curveLights, settings.curveHighlights)
        val curved = AstroAdvancedProcessor.applyCurve(rendered, curve, curve, curve)
        rendered.recycle()
        if (kotlin.math.abs(settings.radialDistortion) > 0.0001f) {
            val corrected = AstroAdvancedProcessor.correctRadialDistortion(curved, settings.radialDistortion)
            if (corrected !== curved) curved.recycle()
            return corrected
        }
        return curved
    }
}