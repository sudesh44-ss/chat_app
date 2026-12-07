package com.nexa.app.presentation.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Normalized rectangle inside a collage frame (all values in 0f..1f).
 */
data class CollageSlotRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val widthFraction: Float get() = (right - left).coerceAtLeast(0f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0f)
}

enum class CollageCaptureMode(val label: String) {
    LIVE("Live"),
    PHOTO("Photo"),
    VIDEO("Video")
}

private fun buildCollageGrid(cols: Int, rows: Int): List<CollageSlotRect> {
    val result = mutableListOf<CollageSlotRect>()
    for (r in 0 until rows) {
        for (c in 0 until cols) {
            result += CollageSlotRect(
                left = c.toFloat() / cols,
                top = r.toFloat() / rows,
                right = (c + 1).toFloat() / cols,
                bottom = (r + 1).toFloat() / rows
            )
        }
    }
    return result
}

/**
 * 11 Instagram Layout / Boomerang-inspired multi-grid presets + Grid Off.
 */
enum class CollageGridLayout(
    val id: String,
    val displayName: String,
    val slots: List<CollageSlotRect>
) {
    TWO_HORIZONTAL(
        id = "2_horizontal",
        displayName = "2-Horizontal",
        slots = listOf(
            CollageSlotRect(0f, 0f, 1f, 0.5f),
            CollageSlotRect(0f, 0.5f, 1f, 1f)
        )
    ),
    TWO_VERTICAL(
        id = "2_vertical",
        displayName = "2-Vertical",
        slots = listOf(
            CollageSlotRect(0f, 0f, 0.5f, 1f),
            CollageSlotRect(0.5f, 0f, 1f, 1f)
        )
    ),
    THREE_TOP_BOTTOM2(
        id = "3_top_bottom2",
        displayName = "3-Top+Bottom2",
        slots = listOf(
            CollageSlotRect(0f, 0f, 1f, 0.5f),
            CollageSlotRect(0f, 0.5f, 0.5f, 1f),
            CollageSlotRect(0.5f, 0.5f, 1f, 1f)
        )
    ),
    THREE_LEFT_RIGHT2(
        id = "3_left_right2",
        displayName = "3-Left+Right2",
        slots = listOf(
            CollageSlotRect(0f, 0f, 0.5f, 1f),
            CollageSlotRect(0.5f, 0f, 1f, 0.5f),
            CollageSlotRect(0.5f, 0.5f, 1f, 1f)
        )
    ),
    THREE_HORIZONTAL(
        id = "3_horizontal",
        displayName = "3-Horizontal",
        slots = listOf(
            CollageSlotRect(0f, 0f, 1f, 1f / 3f),
            CollageSlotRect(0f, 1f / 3f, 1f, 2f / 3f),
            CollageSlotRect(0f, 2f / 3f, 1f, 1f)
        )
    ),
    THREE_VERTICAL(
        id = "3_vertical",
        displayName = "3-Vertical",
        slots = listOf(
            CollageSlotRect(0f, 0f, 1f / 3f, 1f),
            CollageSlotRect(1f / 3f, 0f, 2f / 3f, 1f),
            CollageSlotRect(2f / 3f, 0f, 1f, 1f)
        )
    ),
    FOUR_GRID_2X2(
        id = "4_grid_2x2",
        displayName = "4-Grid (2x2)",
        slots = listOf(
            CollageSlotRect(0f, 0f, 0.5f, 0.5f),
            CollageSlotRect(0.5f, 0f, 1f, 0.5f),
            CollageSlotRect(0f, 0.5f, 0.5f, 1f),
            CollageSlotRect(0.5f, 0.5f, 1f, 1f)
        )
    ),
    SIX_GRID_2X3(
        id = "6_grid_2x3",
        displayName = "6-Grid (2x3)",
        slots = buildCollageGrid(cols = 2, rows = 3)
    ),
    SIX_GRID_3X2(
        id = "6_grid_3x2",
        displayName = "6-Grid (3x2)",
        slots = buildCollageGrid(cols = 3, rows = 2)
    ),
    NINE_GRID_3X3(
        id = "9_grid_3x3",
        displayName = "9-Grid (3x3)",
        slots = buildCollageGrid(cols = 3, rows = 3)
    ),
    GRID_OFF(
        id = "grid_off",
        displayName = "Grid Off",
        slots = listOf(CollageSlotRect(0f, 0f, 1f, 1f))
    );

    val slotCount: Int get() = slots.size
    val isSingleFrame: Boolean get() = this == GRID_OFF
}

/**
 * Pure state machine managing sequential slot capture, gallery fills, retakes, and layout switching.
 */
data class CollageSessionState(
    val layout: CollageGridLayout = CollageGridLayout.FOUR_GRID_2X2,
    val mode: CollageCaptureMode = CollageCaptureMode.PHOTO,
    val filledSlotUris: Map<Int, String> = emptyMap(),
    val activeSlotIndex: Int = 0
) {
    val isComplete: Boolean
        get() = (0 until layout.slotCount).all { filledSlotUris.containsKey(it) }

    val filledCount: Int
        get() = filledSlotUris.count { it.key in 0 until layout.slotCount }

    fun assignSlot(slotIndex: Int, uriString: String): CollageSessionState {
        if (slotIndex !in 0 until layout.slotCount) return this
        val nextMap = filledSlotUris.toMutableMap().apply { put(slotIndex, uriString) }
        val nextActive = nextEmptySlotAfter(slotIndex, nextMap, layout.slotCount)
        return copy(filledSlotUris = nextMap, activeSlotIndex = nextActive)
    }

    fun captureNext(uriString: String): CollageSessionState =
        assignSlot(activeSlotIndex.coerceIn(0, layout.slotCount - 1), uriString)

    fun clearSlot(slotIndex: Int): CollageSessionState {
        if (slotIndex !in 0 until layout.slotCount) return this
        val nextMap = filledSlotUris.toMutableMap().apply { remove(slotIndex) }
        return copy(filledSlotUris = nextMap, activeSlotIndex = slotIndex)
    }

    fun switchLayout(newLayout: CollageGridLayout): CollageSessionState {
        if (newLayout == layout) return this
        val preserved = filledSlotUris.filterKeys { it < newLayout.slotCount }
        val nextActive = (0 until newLayout.slotCount).firstOrNull { !preserved.containsKey(it) } ?: 0
        return copy(layout = newLayout, filledSlotUris = preserved, activeSlotIndex = nextActive)
    }

    companion object {
        private fun nextEmptySlotAfter(
            current: Int,
            map: Map<Int, String>,
            count: Int
        ): Int {
            for (offset in 1..count) {
                val idx = (current + offset) % count
                if (!map.containsKey(idx)) return idx
            }
            return current.coerceIn(0, count - 1)
        }
    }
}

/**
 * Memory-safe Dispatchers.IO collage compositor rendering center-cropped slot bitmaps into
 * a crisp high-resolution JPEG file stored under filesDir/camera_exports/.
 */
object CollageBitmapCompositor {

    data class CompositedOutput(
        val file: File,
        val widthPx: Int,
        val heightPx: Int,
        val sizeBytes: Long
    )

    suspend fun composeToJpegFile(
        context: Context,
        layout: CollageGridLayout,
        slotBitmaps: Map<Int, Bitmap>,
        outputWidthPx: Int = 1080,
        outputHeightPx: Int = 1440,
        dividerStrokePx: Float = 6f,
        outputDir: File? = null
    ): CompositedOutput = withContext(Dispatchers.IO) {
        val targetDir = outputDir ?: File(context.filesDir, "camera_exports").apply { mkdirs() }
        if (!targetDir.exists()) targetDir.mkdirs()

        val canvasBitmap = Bitmap.createBitmap(outputWidthPx, outputHeightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        canvas.drawColor(Color.BLACK)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dividerStrokePx
        }

        layout.slots.forEachIndexed { idx, slot ->
            val dstRect = RectF(
                slot.left * outputWidthPx,
                slot.top * outputHeightPx,
                slot.right * outputWidthPx,
                slot.bottom * outputHeightPx
            )
            val bmp = slotBitmaps[idx]
            if (bmp != null && !bmp.isRecycled) {
                val srcRect = computeCenterCropSrcRect(
                    srcWidth = bmp.width,
                    srcHeight = bmp.height,
                    dstWidth = dstRect.width(),
                    dstHeight = dstRect.height()
                )
                canvas.drawBitmap(bmp, srcRect, dstRect, paint)
            }
            if (!layout.isSingleFrame && dividerStrokePx > 0f) {
                canvas.drawRect(dstRect, dividerPaint)
            }
        }

        val outFile = File(targetDir, "NEXA_COLLAGE_${System.currentTimeMillis()}.jpg")
        FileOutputStream(outFile).use { fos ->
            canvasBitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
        }
        canvasBitmap.recycle()

        CompositedOutput(
            file = outFile,
            widthPx = outputWidthPx,
            heightPx = outputHeightPx,
            sizeBytes = outFile.length()
        )
    }

    data class CollageCropBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    fun computeCenterCropBounds(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float
    ): CollageCropBounds {
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0f || dstHeight <= 0f) {
            return CollageCropBounds(0, 0, max(1, srcWidth), max(1, srcHeight))
        }
        val srcAspect = srcWidth.toFloat() / srcHeight.toFloat()
        val dstAspect = dstWidth / dstHeight
        return if (srcAspect > dstAspect) {
            val cropW = (srcHeight * dstAspect).roundToInt().coerceIn(1, srcWidth)
            val left = (srcWidth - cropW) / 2
            CollageCropBounds(left, 0, left + cropW, srcHeight)
        } else {
            val cropH = (srcWidth / dstAspect).roundToInt().coerceIn(1, srcHeight)
            val top = (srcHeight - cropH) / 2
            CollageCropBounds(0, top, srcWidth, top + cropH)
        }
    }

    fun computeCenterCropSrcRect(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float
    ): Rect {
        val b = computeCenterCropBounds(srcWidth, srcHeight, dstWidth, dstHeight)
        return Rect(b.left, b.top, b.right, b.bottom)
    }

    suspend fun loadSampledOrientedBitmap(
        context: Context,
        uri: Uri,
        maxDimensionPx: Int = 1080
    ): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            var sampleSize = 1
            while ((boundsOpts.outWidth / sampleSize) > maxDimensionPx * 2 ||
                (boundsOpts.outHeight / sampleSize) > maxDimensionPx * 2
            ) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext null

            val rotationDeg = context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f

            if (rotationDeg == 0f) {
                decoded
            } else {
                val matrix = Matrix().apply { postRotate(rotationDeg) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            }
        }.getOrNull()
    }
}
