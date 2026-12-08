package com.shimul.astrocam

import android.graphics.Bitmap
import kotlin.math.*

/**
 * Advanced, deterministic image operations used by the v3 editor.
 * All operations work on the developed image; this class does not pretend
 * that a rendered bitmap is Bayer sensor data.
 */
internal object AstroAdvancedProcessor {
    data class Histogram(val red: IntArray, val green: IntArray, val blue: IntArray, val luminance: IntArray)

    fun histogram(bitmap: Bitmap, maxSamples: Int = 1_000_000): Histogram {
        val step = max(1, sqrt(bitmap.width.toLong() * bitmap.height / maxSamples.toDouble()).toInt())
        val r = IntArray(256); val g = IntArray(256); val b = IntArray(256); val y = IntArray(256)
        val row = IntArray(bitmap.width)
        var yy = 0
        while (yy < bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, yy, bitmap.width, 1)
            var x = 0
            while (x < bitmap.width) {
                val p = row[x]; val rr = (p ushr 16) and 255; val gg = (p ushr 8) and 255; val bb = p and 255
                r[rr]++; g[gg]++; b[bb]++; y[(0.2126*rr+0.7152*gg+0.0722*bb).roundToInt().coerceIn(0,255)]++
                x += step
            }
            yy += step
        }
        return Histogram(r,g,b,y)
    }

    /** Four-point monotonic tone curve, evaluated into a fast 256-entry LUT. */
    fun curveLut(shadows: Float, darks: Float, lights: Float, highlights: Float): IntArray {
        val xs = floatArrayOf(0f, 48f, 112f, 176f, 224f, 255f)
        val ys = floatArrayOf(0f, shadows, darks, lights, highlights, 255f).map { it.coerceIn(0f,255f) }.toFloatArray()
        for (i in 1 until ys.size) ys[i] = max(ys[i], ys[i-1])
        val m = FloatArray(5)
        for (i in 0..3) m[i] = (ys[i+1]-ys[i])/(xs[i+1]-xs[i])
        m[4] = m[3]
        return IntArray(256) { x ->
            val i = when { x < 48 -> 0; x < 112 -> 1; x < 176 -> 2; x < 224 -> 3; else -> 4 }
            val t = (x-xs[i])/(xs[i+1]-xs[i])
            val t2=t*t; val t3=t2*t
            val h=xs[i+1]-xs[i]
            val value=(2*t3-3*t2+1)*ys[i]+(t3-2*t2+t)*h*m[i]+(-2*t3+3*t2)*ys[i+1]+(t3-t2)*h*m[i+1]
            value.roundToInt().coerceIn(0,255)
        }
    }

    fun applyCurve(source: Bitmap, redCurve: IntArray, greenCurve: IntArray, blueCurve: IntArray): Bitmap {
        require(redCurve.size==256 && greenCurve.size==256 && blueCurve.size==256)
        val w=source.width; val h=source.height; val pixels=IntArray(w*h)
        source.getPixels(pixels,0,w,0,0,w,h)
        for(i in pixels.indices) {
            val p=pixels[i]; val r=redCurve[(p ushr 16) and 255]; val g=greenCurve[(p ushr 8) and 255]; val b=blueCurve[p and 255]
            pixels[i]=(p and -0x1000000) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also { it.setPixels(pixels,0,w,0,0,w,h) }
    }

    /**
     * Radial lens correction. Positive k1 expands the image edges; negative k1
     * contracts them. A small crop is applied to avoid transparent borders.
     */
    fun correctRadialDistortion(source: Bitmap, k1: Float): Bitmap {
        val k=k1.coerceIn(-0.35f,0.35f)
        if (abs(k)<0.0001f) return source
        val w=source.width; val h=source.height; val src=IntArray(w*h); source.getPixels(src,0,w,0,0,w,h)
        val out=IntArray(src.size); val cx=(w-1)/2f; val cy=(h-1)/2f
        val scale=max(cx,cy).coerceAtLeast(1f)
        for(y in 0 until h) for(x in 0 until w) {
            val nx=(x-cx)/scale; val ny=(y-cy)/scale; val r2=nx*nx+ny*ny
            val factor=1f+k*r2
            val sx=(cx+nx*factor*scale).roundToInt(); val sy=(cy+ny*factor*scale).roundToInt()
            out[y*w+x]=if(sx in 0 until w && sy in 0 until h) src[sy*w+sx] else 0xFF000000.toInt()
        }
        return Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also { it.setPixels(out,0,w,0,0,w,h) }
    }

    /**
     * Conservative sky likelihood mask based on chroma and brightness.
     * This is a non-AI heuristic and should be refined with a user horizon mask.
     */
    fun skyMask(bitmap: Bitmap): FloatArray {
        val w=bitmap.width; val h=bitmap.height; val pixels=IntArray(w*h); bitmap.getPixels(pixels,0,w,0,0,w,h)
        val mask=FloatArray(pixels.size)
        for(y in 0 until h) for(x in 0 until w) {
            val p=pixels[y*w+x]; val r=(p ushr 16) and 255; val g=(p ushr 8) and 255; val b=p and 255
            val blue=max(0f,(b-max(r,g)*0.72f)/90f).coerceIn(0f,1f)
            val upperPrior=(1f-y.toFloat()/h).coerceIn(0f,1f)
            mask[y*w+x]=(blue*0.78f+upperPrior*0.22f).coerceIn(0f,1f)
        }
        return mask
    }
}
