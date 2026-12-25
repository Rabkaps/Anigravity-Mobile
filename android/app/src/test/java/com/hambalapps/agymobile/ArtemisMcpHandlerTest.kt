package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.engine.ArtemisMcpHandler
import com.hambalapps.agymobile.data.engine.SwipeArgsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtemisMcpHandlerTest {

    @Test
    fun resolveSwipeArgs_acceptsCanonicalAndAliasParamsAndRejectsZeroLength() {
        val r1 = ArtemisMcpHandler.resolveSwipeArgsFromMap(
            mapOf("x1" to 100, "y1" to 200, "x2" to 400, "y2" to 800, "durationMs" to 450)
        )
        assertTrue(r1 is SwipeArgsResult.Valid)
        val a1 = (r1 as SwipeArgsResult.Valid).args
        assertEquals(100, a1.x1)
        assertEquals(800, a1.y2)
        assertEquals(450L, a1.durationMs)

        val r2 = ArtemisMcpHandler.resolveSwipeArgsFromMap(
            mapOf("startX" to 50, "startY" to 150, "endX" to 550, "endY" to 150, "duration" to 250)
        )
        assertTrue(r2 is SwipeArgsResult.Valid)
        assertEquals(250L, (r2 as SwipeArgsResult.Valid).args.durationMs)

        val fromTo = mapOf("fromX" to 10, "fromY" to 20, "toX" to 30, "toY" to 40)
        assertTrue(ArtemisMcpHandler.resolveSwipeArgsFromMap(fromTo) is SwipeArgsResult.Valid)

        val rMissing = ArtemisMcpHandler.resolveSwipeArgsFromMap(mapOf("x1" to 100))
        assertTrue(rMissing is SwipeArgsResult.Invalid)
        assertTrue((rMissing as SwipeArgsResult.Invalid).error.contains("x1"))

        val rZero = ArtemisMcpHandler.resolveSwipeArgsFromMap(
            mapOf("x1" to 300, "y1" to 400, "x2" to 300, "y2" to 400)
        )
        assertTrue(rZero is SwipeArgsResult.Invalid)
        assertTrue((rZero as SwipeArgsResult.Invalid).error.contains("Zero-length"))
    }

    @Test
    fun resolveOpenAppQuery_andElementIndex_acceptCommonAliases() {
        assertEquals("Settings", ArtemisMcpHandler.resolveOpenAppQueryFromMap(mapOf("query" to "Settings")))
        assertEquals("Browser", ArtemisMcpHandler.resolveOpenAppQueryFromMap(mapOf("appName" to "Browser")))
        assertEquals("Contacts", ArtemisMcpHandler.resolveOpenAppQueryFromMap(mapOf("name" to "Contacts")))
        assertEquals("Camera", ArtemisMcpHandler.resolveOpenAppQueryFromMap(mapOf("app" to "Camera")))
        assertEquals("", ArtemisMcpHandler.resolveOpenAppQueryFromMap(emptyMap()))

        assertEquals(5, ArtemisMcpHandler.resolveElementIndexFromMap(mapOf("index" to 5)))
        assertEquals(12, ArtemisMcpHandler.resolveElementIndexFromMap(mapOf("elementIndex" to 12)))
        assertNull(ArtemisMcpHandler.resolveElementIndexFromMap(mapOf("index" to -1)))
    }

    @Test
    fun resolveGesturePathPoints_requiresAtLeastTwoPoints() {
        assertNull(
            ArtemisMcpHandler.resolveGesturePathPointsFromList(
                listOf(mapOf("x" to 10, "y" to 20))
            )
        )

        val pts = ArtemisMcpHandler.resolveGesturePathPointsFromList(
            listOf(
                mapOf("x" to 10, "y" to 20),
                mapOf("x" to 100, "y" to 120),
                mapOf("x" to 200, "y" to 40)
            )
        )
        assertNotNull(pts)
        assertEquals(3, pts?.size)
        assertEquals(200f to 40f, pts?.get(2))
    }
}
