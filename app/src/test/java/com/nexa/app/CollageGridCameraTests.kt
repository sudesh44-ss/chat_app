package com.nexa.app

import android.graphics.Bitmap
import com.nexa.app.presentation.camera.CollageBitmapCompositor
import com.nexa.app.presentation.camera.CollageCaptureMode
import com.nexa.app.presentation.camera.CollageGridLayout
import com.nexa.app.presentation.camera.CollageSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollageGridCameraTests {

    @Test
    fun collageGridPresets_have11Layouts_andAccurateNormalizedRectangles() {
        val layouts = CollageGridLayout.entries
        assertEquals(11, layouts.size)
        assertEquals(CollageGridLayout.GRID_OFF, layouts.last())

        val expectedSlotCounts = mapOf(
            CollageGridLayout.TWO_HORIZONTAL to 2,
            CollageGridLayout.TWO_VERTICAL to 2,
            CollageGridLayout.THREE_TOP_BOTTOM2 to 3,
            CollageGridLayout.THREE_LEFT_RIGHT2 to 3,
            CollageGridLayout.THREE_HORIZONTAL to 3,
            CollageGridLayout.THREE_VERTICAL to 3,
            CollageGridLayout.FOUR_GRID_2X2 to 4,
            CollageGridLayout.SIX_GRID_2X3 to 6,
            CollageGridLayout.SIX_GRID_3X2 to 6,
            CollageGridLayout.NINE_GRID_3X3 to 9,
            CollageGridLayout.GRID_OFF to 1
        )
        expectedSlotCounts.forEach { (layout, count) ->
            assertEquals("Slot count mismatch for ${layout.name}", count, layout.slotCount)
            val totalArea = layout.slots.sumOf { (it.widthFraction * it.heightFraction).toDouble() }
            assertEquals("Grid area for ${layout.name} must sum to 1.0", 1.0, totalArea, 0.01)
            layout.slots.forEach { r ->
                assertTrue(r.left >= 0f && r.right <= 1.001f)
                assertTrue(r.top >= 0f && r.bottom <= 1.001f)
                assertTrue(r.widthFraction > 0f && r.heightFraction > 0f)
            }
        }
    }

    @Test
    fun collageSessionState_sequentialCapture_retake_andLayoutSwitching() {
        var state = CollageSessionState(layout = CollageGridLayout.THREE_TOP_BOTTOM2)
        assertEquals(0, state.activeSlotIndex)
        assertFalse(state.isComplete)

        // Sequential slot fills advance automatically
        state = state.captureNext("content://slot/0")
        assertEquals(1, state.activeSlotIndex)
        state = state.captureNext("content://slot/1")
        assertEquals(2, state.activeSlotIndex)
        state = state.captureNext("content://slot/2")
        assertTrue(state.isComplete)
        assertEquals(3, state.filledCount)

        // Clear slot 1 moves active pointer cleanly back to slot 1 for retake
        state = state.clearSlot(1)
        assertFalse(state.isComplete)
        assertEquals(1, state.activeSlotIndex)
        assertEquals(2, state.filledCount)

        // Replace cleared slot via gallery fill completes again
        state = state.assignSlot(1, "content://gallery/replacement")
        assertTrue(state.isComplete)

        // Switching to 2-Horizontal preserves valid slots < 2 and updates count
        state = state.switchLayout(CollageGridLayout.TWO_HORIZONTAL)
        assertEquals(2, state.filledCount)
        assertTrue(state.isComplete)

        // Mode toggles cleanly across Live, Photo, Video
        state = state.copy(mode = CollageCaptureMode.LIVE)
        assertEquals(CollageCaptureMode.LIVE, state.mode)
    }

    @Test
    fun computeCenterCropBounds_cropsWideAndTallInputsProportionallyWithoutDistortion() {
        // Wide landscape photo (2000x1000) into square slot (500x500) -> center 1000x1000
        val wideCrop = CollageBitmapCompositor.computeCenterCropBounds(
            srcWidth = 2000,
            srcHeight = 1000,
            dstWidth = 500f,
            dstHeight = 500f
        )
        assertEquals(500, wideCrop.left)
        assertEquals(1500, wideCrop.right)
        assertEquals(0, wideCrop.top)
        assertEquals(1000, wideCrop.bottom)

        // Tall portrait photo (1000x2000) into wide slot (1000x500) -> center 1000x500
        val tallCrop = CollageBitmapCompositor.computeCenterCropBounds(
            srcWidth = 1000,
            srcHeight = 2000,
            dstWidth = 1000f,
            dstHeight = 500f
        )
        assertEquals(0, tallCrop.left)
        assertEquals(1000, tallCrop.right)
        assertEquals(750, tallCrop.top)
        assertEquals(1250, tallCrop.bottom)
    }
}
