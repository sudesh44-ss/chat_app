package com.nexa.app.core.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.media.FaceDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class NormalizedBlurRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class BlurBrushStroke(
    val normalizedPoints: List<PointF>,
    val radiusFraction: Float = 0.06f
)

/**
 * Local offline Signal-style Privacy Face & PII Blur Engine.
 * Works purely on-device with android.media.FaceDetector (no Play Services required)
 * plus manual pixelation brush strokes applied prior to EXIF stripping & E2EE encryption.
 */
object ImagePrivacyBlurEngine {

    /**
     * Detects human faces offline on any Android device using AOSP android.media.FaceDetector.
     */
    suspend fun detectFacesOffline(
        source: Bitmap,
        maxFaces: Int = 10
    ): List<NormalizedBlurRect> = withContext(Dispatchers.Default) {
        if (source.width < 16 || source.height < 16) return@withContext emptyList()
        val evenWidth = if (source.width % 2 == 0) source.width else source.width - 1
        val prepared = if (source.config == Bitmap.Config.RGB_565 && source.width == evenWidth) {
            source
        } else {
            val cropped = Bitmap.createBitmap(source, 0, 0, evenWidth, source.height)
            val converted = cropped.copy(Bitmap.Config.RGB_565, false)
            if (cropped !== source) cropped.recycle()
            converted
        }

        val detector = FaceDetector(prepared.width, prepared.height, maxFaces)
        val faces = arrayOfNulls<FaceDetector.Face>(maxFaces)
        val count = detector.findFaces(prepared, faces)

        val w = prepared.width.toFloat()
        val h = prepared.height.toFloat()
        val results = ArrayList<NormalizedBlurRect>(count)
        for (i in 0 until count) {
            val face = faces[i] ?: continue
            val mid = PointF()
            face.getMidPoint(mid)
            val eyeDist = face.eyesDistance().coerceAtLeast(12f)
            val halfW = (eyeDist * 1.6f) / w
            val halfH = (eyeDist * 2.0f) / h
            val cx = mid.x / w
            val cy = mid.y / h
            results += NormalizedBlurRect(
                left = (cx - halfW).coerceIn(0f, 1f),
                top = (cy - halfH).coerceIn(0f, 1f),
                right = (cx + halfW).coerceIn(0f, 1f),
                bottom = (cy + halfH).coerceIn(0f, 1f)
            )
        }
        if (prepared !== source && !prepared.isRecycled) prepared.recycle()
        results
    }

    /**
     * Applies irreversible pixel/mosaic privacy blur across all detected face rects and
     * manual finger-brush strokes. Returns a new mutable ARGB_8888 Bitmap.
     */
    fun applyPrivacyBlur(
        source: Bitmap,
        faceRects: List<NormalizedBlurRect>,
        brushStrokes: List<BlurBrushStroke>,
        blockSizePx: Int = 22
    ): Bitmap {
        val output = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }
        val w = output.width
        val h = output.height
        val safeBlock = blockSizePx.coerceIn(8, max(8, min(w, h) / 4))

        val regions = ArrayList<Rect>(faceRects.size + brushStrokes.size * 4)
        for (r in faceRects) {
            val rect = Rect(
                (r.left * w).roundToInt().coerceIn(0, w),
                (r.top * h).roundToInt().coerceIn(0, h),
                (r.right * w).roundToInt().coerceIn(0, w),
                (r.bottom * h).roundToInt().coerceIn(0, h)
            )
            if (rect.width() > 2 && rect.height() > 2) regions += rect
        }

        val minDim = min(w, h).toFloat()
        for (stroke in brushStrokes) {
            val radiusPx = (stroke.radiusFraction * minDim).roundToInt().coerceAtLeast(10)
            for (pt in stroke.normalizedPoints) {
                val px = (pt.x * w).roundToInt()
                val py = (pt.y * h).roundToInt()
                val rect = Rect(
                    (px - radiusPx).coerceIn(0, w),
                    (py - radiusPx).coerceIn(0, h),
                    (px + radiusPx).coerceIn(0, w),
                    (py + radiusPx).coerceIn(0, h)
                )
                if (rect.width() > 2 && rect.height() > 2) regions += rect
            }
        }

        if (regions.isEmpty()) return output

        val canvas = Canvas(output)
        val paint = Paint().apply { style = Paint.Style.FILL }

        for (region in regions) {
            var y = region.top
            while (y < region.bottom) {
                val bh = min(safeBlock, region.bottom - y)
                var x = region.left
                while (x < region.right) {
                    val bw = min(safeBlock, region.right - x)
                    val sampleX = (x + bw / 2).coerceIn(0, w - 1)
                    val sampleY = (y + bh / 2).coerceIn(0, h - 1)
                    paint.color = output.getPixel(sampleX, sampleY)
                    canvas.drawRect(
                        x.toFloat(),
                        y.toFloat(),
                        (x + bw).toFloat(),
                        (y + bh).toFloat(),
                        paint
                    )
                    x += bw
                }
                y += bh
            }
        }
        return output
    }

    /**
     * Pure pixel-buffer mosaic processor used for deterministic verification and bitmap-free pipelines.
     */
    fun applyMosaicToPixelBuffer(
        pixels: IntArray,
        width: Int,
        height: Int,
        faceRects: List<NormalizedBlurRect>,
        brushCentersNormalized: List<Pair<Float, Float>> = emptyList(),
        radiusFraction: Float = 0.06f,
        blockSizePx: Int = 8
    ): IntArray {
        require(pixels.size >= width * height) { "Buffer too small for ${width}x${height}" }
        val out = pixels.copyOf()
        val safeBlock = blockSizePx.coerceIn(2, max(2, min(width, height) / 2))
        val regions = ArrayList<IntArray>(faceRects.size + brushCentersNormalized.size)
        for (r in faceRects) {
            val l = (r.left * width).roundToInt().coerceIn(0, width)
            val t = (r.top * height).roundToInt().coerceIn(0, height)
            val ri = (r.right * width).roundToInt().coerceIn(0, width)
            val b = (r.bottom * height).roundToInt().coerceIn(0, height)
            if (ri > l && b > t) regions += intArrayOf(l, t, ri, b)
        }
        val radiusPx = (radiusFraction * min(width, height).toFloat()).roundToInt().coerceAtLeast(4)
        for ((nx, ny) in brushCentersNormalized) {
            val cx = (nx * width).roundToInt()
            val cy = (ny * height).roundToInt()
            val l = (cx - radiusPx).coerceIn(0, width)
            val t = (cy - radiusPx).coerceIn(0, height)
            val ri = (cx + radiusPx).coerceIn(0, width)
            val b = (cy + radiusPx).coerceIn(0, height)
            if (ri > l && b > t) regions += intArrayOf(l, t, ri, b)
        }
        for (reg in regions) {
            var y = reg[1]
            while (y < reg[3]) {
                val bh = min(safeBlock, reg[3] - y)
                var x = reg[0]
                while (x < reg[2]) {
                    val bw = min(safeBlock, reg[2] - x)
                    val sx = (x + bw / 2).coerceIn(0, width - 1)
                    val sy = (y + bh / 2).coerceIn(0, height - 1)
                    val color = out[sy * width + sx]
                    for (py in y until (y + bh)) {
                        val rowOffset = py * width
                        for (px in x until (x + bw)) {
                            out[rowOffset + px] = color
                        }
                    }
                    x += bw
                }
                y += bh
            }
        }
        return out
    }
}
