package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.engine.ArtemisBounds
import com.hambalapps.agymobile.data.engine.computeScaledDimensions
import com.hambalapps.agymobile.data.engine.scaleRect
import com.hambalapps.agymobile.data.engine.shouldIncludeNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtemisNodeUtilsTest {

    @Test
    fun computeScaledDimensions_scalesPortraitAndGuardsEdgeCases() {
        assertEquals(720 to 1600, computeScaledDimensions(1080, 2400, 720))
        assertEquals(720 to 405, computeScaledDimensions(1280, 720, 720))
        assertEquals(480 to 800, computeScaledDimensions(480, 800, 720))
        assertEquals(0 to 0, computeScaledDimensions(0, 100, 720))
        assertEquals(0 to 0, computeScaledDimensions(100, -5, 720))
    }

    @Test
    fun scaleRect_projectsBoundsProportionally() {
        val original = ArtemisBounds(left = 108, top = 240, right = 540, bottom = 1200)
        val scaled = scaleRect(original, srcW = 1080, srcH = 2400, dstW = 540, dstH = 1200)
        assertEquals(ArtemisBounds(left = 54, top = 120, right = 270, bottom = 600), scaled)
    }

    @Test
    fun shouldIncludeNode_filtersEmptyAndOffscreenContainers() {
        // Empty non-interactive container -> excluded
        assertFalse(
            shouldIncludeNode(
                text = null,
                contentDesc = "",
                resourceId = null,
                clickable = false,
                scrollable = false,
                editable = false,
                checkable = false,
                bounds = ArtemisBounds(0, 0, 1080, 2400),
                screenW = 1080,
                screenH = 2400
            )
        )

        // Off-screen node with text -> excluded
        assertFalse(
            shouldIncludeNode(
                text = "Offscreen",
                contentDesc = null,
                resourceId = null,
                clickable = true,
                scrollable = false,
                editable = false,
                checkable = false,
                bounds = ArtemisBounds(0, 2500, 500, 2600),
                screenW = 1080,
                screenH = 2400
            )
        )

        // Clickable node with label on screen -> included
        assertTrue(
            shouldIncludeNode(
                text = "Continue",
                contentDesc = null,
                resourceId = null,
                clickable = true,
                scrollable = false,
                editable = false,
                checkable = false,
                bounds = ArtemisBounds(100, 400, 980, 520),
                screenW = 1080,
                screenH = 2400
            )
        )

        // Editable input field without text -> included
        assertTrue(
            shouldIncludeNode(
                text = null,
                contentDesc = null,
                resourceId = null,
                clickable = false,
                scrollable = false,
                editable = true,
                checkable = false,
                bounds = ArtemisBounds(40, 200, 1040, 320),
                screenW = 1080,
                screenH = 2400
            )
        )
    }
}
