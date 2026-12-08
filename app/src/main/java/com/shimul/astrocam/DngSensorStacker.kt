package com.shimul.astrocam

import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/** Uncompressed single-plane 2x2 Bayer DNG sensor-domain stacker. */
internal object DngSensorStacker {
    private data class RawFrame(
        val width: Int, val height: Int, val bits: Int, val pixels: IntArray,
        val black: Int, val white: Int, val cfa: IntArray
    )
    private data class Transform(val dx: Int, val dy: Int, val angle: Float)

    fun stack(files: List<File>, darkFile: File? = null): Bitmap {
        require(files.size >= 2) { "RAW stacking needs at least two DNG frames" }
        val frames = files.map(::parse)
        val first = frames.first()
        require(frames.all { it.width == first.width && it.height == first.height && it.bits == first.bits && it.cfa.contentEquals(first.cfa) }) {
            "DNG sensor layouts do not match"
        }
        val dark = darkFile?.takeIf { it.exists() }?.let(::parse)
        require(dark == null || (dark.width == first.width && dark.height == first.height && dark.bits == first.bits && dark.cfa.contentEquals(first.cfa))) {
            "Dark DNG does not match the light frames"
        }

        val transforms = frames.mapIndexed { index, frame ->
            if (index == 0) Transform(0, 0, 0f) else estimateTransform(first.pixels, frame.pixels, first.width, first.height)
        }
        val matrices = transforms.map { t ->
            val rad = Math.toRadians(t.angle.toDouble())
            floatArrayOf(kotlin.math.cos(rad).toFloat(), kotlin.math.sin(rad).toFloat(), t.dx.toFloat(), t.dy.toFloat())
        }
        val cx = (first.width - 1) / 2f
        val cy = (first.height - 1) / 2f
        val count = frames.size
        val raw = IntArray(first.pixels.size)
        val values = IntArray(count)
        val maxValue = (1 shl first.bits) - 1

        for (i in raw.indices) {
            val x = i % first.width
            val y = i / first.width
            var valid = 0
            for (f in frames.indices) {
                val frame = frames[f]
                val m = matrices[f]
                val sx0 = (m[0] * (x - cx) - m[1] * (y - cy) + cx + m[2]).toInt()
                val sy0 = (m[1] * (x - cx) + m[0] * (y - cy) + cy + m[3]).toInt()
                var sx = sx0
                var sy = sy0
                if ((sx and 1) != (x and 1)) sx += if (sx < x) 1 else -1
                if ((sy and 1) != (y and 1)) sy += if (sy < y) 1 else -1
                if (sx !in 0 until first.width || sy !in 0 until first.height) continue
                val sourceIndex = sy * first.width + sx
                val darkValue = dark?.pixels?.get(sourceIndex)?.minus(dark.black)?.coerceAtLeast(0) ?: 0
                values[valid++] = (frame.pixels[sourceIndex] - frame.black - darkValue).coerceAtLeast(0)
            }
            if (valid == 0) {
                raw[i] = 0
                continue
            }
            values.sort(0, valid)
            val start = if (valid >= 5) 1 else 0
            val end = if (valid >= 5) valid - 1 else valid
            var sum = 0L
            for (j in start until end) sum += values[j]
            raw[i] = (sum / (end - start).coerceAtLeast(1)).toInt().coerceIn(0, maxValue)
        }
        return demosaic(raw, first.width, first.height, first.bits, first.white - first.black, first.cfa)
    }

    /** Coarse star-pattern registration. Even-pixel sampling preserves Bayer phase. */
    /** Full-field star registration: coarse 360-degree search followed by local refinement.
     * Sampling is sparse and translation candidates preserve the 2x2 Bayer phase. */
    private fun estimateTransform(reference: IntArray, source: IntArray, w: Int, h: Int): Transform {
        val cx = w / 2f
        val cy = h / 2f
        val sampleStep = maxOf(24, min(w, h) / 90)
        var best = Transform(0, 0, 0f)
        var bestScore = Double.NEGATIVE_INFINITY

        fun scoreCandidate(angle: Int, dx: Int, dy: Int): Double {
            val rad = Math.toRadians(angle.toDouble())
            val cs = kotlin.math.cos(rad).toFloat()
            val sn = kotlin.math.sin(rad).toFloat()
            var dot = 0.0
            var aa = 0.0
            var bb = 0.0
            var y = maxOf(24, h / 6)
            while (y < minOf(h - 24, h * 5 / 6)) {
                var x = maxOf(24, w / 6)
                while (x < minOf(w - 24, w * 5 / 6)) {
                    val sx0 = (cs * (x - cx) - sn * (y - cy) + cx + dx).toInt()
                    val sy0 = (sn * (x - cx) + cs * (y - cy) + cy + dy).toInt()
                    var sx = sx0
                    var sy = sy0
                    if ((sx and 1) != (x and 1)) sx += if (sx < x) 1 else -1
                    if ((sy and 1) != (y and 1)) sy += if (sy < y) 1 else -1
                    if (sx in 1 until w - 1 && sy in 1 until h - 1) {
                        val ri = y * w + x
                        val si = sy * w + sx
                        val a = reference[ri].toDouble() -
                            (reference[ri - 1] + reference[ri + 1] + reference[ri - w] + reference[ri + w]) / 4.0
                        val b = source[si].toDouble() -
                            (source[si - 1] + source[si + 1] + source[si - w] + source[si + w]) / 4.0
                        dot += a * b
                        aa += a * a
                        bb += b * b
                    }
                    x += sampleStep
                }
                y += sampleStep
            }
            return if (aa > 0.0 && bb > 0.0) dot / kotlin.math.sqrt(aa * bb) else Double.NEGATIVE_INFINITY
        }

        // Search the complete field rotation instead of the former +/-10 degree window.
        for (angle in -180..180 step 8) {
            for (dy in -8..8 step 4) for (dx in -8..8 step 4) {
                val score = scoreCandidate(angle, dx, dy)
                if (score > bestScore) {
                    bestScore = score
                    best = Transform(dx, dy, angle.toFloat())
                }
            }
        }

        // Refine angle and translation around the best global candidate.
        val coarseAngle = best.angle.toInt()
        val coarseDx = best.dx
        val coarseDy = best.dy
        for (angle in (coarseAngle - 8)..(coarseAngle + 8) step 2) {
            val normalizedAngle = ((angle + 180) % 360 + 360) % 360 - 180
            for (dy in (coarseDy - 4)..(coarseDy + 4) step 2) {
                for (dx in (coarseDx - 4)..(coarseDx + 4) step 2) {
                    val score = scoreCandidate(normalizedAngle, dx, dy)
                    if (score > bestScore) {
                        bestScore = score
                        best = Transform(dx, dy, normalizedAngle.toFloat())
                    }
                }
            }
        }
        return best
    }

    private fun parse(file: File): RawFrame {
        val bytes = file.readBytes()
        require(bytes.size >= 16) { "Invalid DNG file" }
        val order = when {
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> error("Unsupported DNG byte order")
        }
        val b = ByteBuffer.wrap(bytes).order(order)
        require((b.getShort(2).toInt() and 65535) == 42) { "Unsupported BigTIFF DNG" }
        val ifd = b.getInt(4).toLong() and 0xffffffffL
        require(ifd + 2 < bytes.size.toLong()) { "Invalid DNG IFD" }
        b.position(ifd.toInt())
        val n = b.short.toInt() and 65535
        data class Entry(val type: Int, val count: Long, val valueOffset: Int, val inlinePosition: Int)
        val tags = HashMap<Int, Entry>()
        repeat(n) {
            val tag = b.short.toInt() and 65535
            val type = b.short.toInt() and 65535
            val count = b.int.toLong() and 0xffffffffL
            val value = b.int
            tags[tag] = Entry(type, count, value, b.position() - 4)
        }
        fun values(tag: Int): LongArray {
            val e = tags[tag] ?: return longArrayOf()
            val unit = when (e.type) {
                1, 2, 6, 7 -> 1
                3, 8 -> 2
                4, 9, 11 -> 4
                else -> error("Unsupported TIFF metadata type for DNG tag " + tag)
            }
            val size = e.count * unit
            val pos = if (size <= 4) e.inlinePosition else e.valueOffset
            require(pos >= 0 && pos.toLong() + size <= bytes.size.toLong()) { "Invalid DNG metadata tag " + tag }
            val d = ByteBuffer.wrap(bytes).order(order)
            d.position(pos)
            return LongArray(e.count.toInt()) {
                when (e.type) {
                    1, 2, 6, 7 -> d.get().toLong() and 255
                    3, 8 -> d.short.toLong() and 65535
                    4, 9, 11 -> d.int.toLong() and 0xffffffffL
                    else -> error("Unsupported TIFF tag format")
                }
            }
        }
        fun scalar(tag: Int, default: Long = 0L) = values(tag).firstOrNull() ?: default

        val w = scalar(256).toInt()
        val h = scalar(257).toInt()
        val bits = scalar(258, 16).toInt()
        val compression = scalar(259, 1).toInt()
        val samples = scalar(277, 1).toInt()
        require(w > 0 && h > 0 && w.toLong() * h <= 100_000_000L) { "Invalid DNG dimensions" }
        require(compression == 1 && samples == 1 && bits in listOf(8, 16)) {
            "This DNG compression/pixel layout is not supported by sensor stacking"
        }
        val offsets = values(273)
        val counts = values(279)
        require(offsets.isNotEmpty() && offsets.size == counts.size) { "DNG strip metadata missing" }
        val pixels = IntArray(w * h)
        var dest = 0
        for (s in offsets.indices) {
            val off = offsets[s].toInt()
            val len = counts[s].toInt()
            require(off >= 0 && len >= 0 && off.toLong() + len <= bytes.size.toLong()) { "Invalid DNG strip data" }
            val d = ByteBuffer.wrap(bytes, off, len).order(order)
            val amount = min(len / (bits / 8), pixels.size - dest)
            repeat(amount) {
                pixels[dest++] = if (bits == 16) d.short.toInt() and 65535 else d.get().toInt() and 255
            }
        }
        require(dest == pixels.size) { "DNG pixel data incomplete" }
        val repeatPattern = values(33421)
        require(repeatPattern.size >= 2 && repeatPattern[0] == 2L && repeatPattern[1] == 2L) {
            "Only 2x2 Bayer CFA DNGs are currently supported"
        }
        val cfa = values(33422).map { it.toInt() }.toIntArray()
        require(cfa.size == 4 && cfa.all { it in 0..2 }) { "Unsupported Bayer CFA pattern" }
        val black = scalar(50714, 0).toInt()
        val white = scalar(50717, ((1 shl bits) - 1).toLong()).toInt().coerceAtLeast(black + 1)
        return RawFrame(w, h, bits, pixels, black, white, cfa)
    }

    private fun demosaic(raw: IntArray, w: Int, h: Int, bits: Int, whiteRange: Int, cfa: IntArray): Bitmap {
        val maxValue = whiteRange.coerceAtLeast(1).toFloat()
        val out = IntArray(w * h)
        fun channel(x: Int, y: Int) = cfa[((y % 2) * 2 + x % 2).coerceIn(0, cfa.lastIndex)]
        fun sample(x: Int, y: Int) = raw[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)].toFloat()
        for (y in 0 until h) for (x in 0 until w) {
            val own = channel(x, y)
            var r = 0f; var g = 0f; var bl = 0f
            var rc = 0; var gc = 0; var bc = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, w - 1)
                val yy = (y + dy).coerceIn(0, h - 1)
                val v = sample(xx, yy)
                when (channel(xx, yy)) {
                    0 -> { r += v; rc++ }
                    2 -> { bl += v; bc++ }
                    else -> { g += v; gc++ }
                }
            }
            val center = sample(x, y)
            if (own == 0) { r = center; rc = 1 }
            if (own == 1) { g = center; gc = 1 }
            if (own == 2) { bl = center; bc = 1 }
            val rr = (r / rc.coerceAtLeast(1) / maxValue * 255f).toInt().coerceIn(0, 255)
            val gg = (g / gc.coerceAtLeast(1) / maxValue * 255f).toInt().coerceIn(0, 255)
            val bb = (bl / bc.coerceAtLeast(1) / maxValue * 255f).toInt().coerceIn(0, 255)
            out[y * w + x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(out, 0, w, 0, 0, w, h) }
    }
}
