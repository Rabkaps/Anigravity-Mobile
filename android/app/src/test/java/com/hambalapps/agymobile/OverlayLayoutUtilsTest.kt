package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.engine.ArtemisBounds
import com.hambalapps.agymobile.data.engine.ArtemisUiNode
import com.hambalapps.agymobile.data.engine.FastOverlayCommand
import com.hambalapps.agymobile.data.engine.InstalledAppEntry
import com.hambalapps.agymobile.data.engine.clampCalloutPosition
import com.hambalapps.agymobile.data.engine.computeArrowStart
import com.hambalapps.agymobile.data.engine.computeFrameFingerprint
import com.hambalapps.agymobile.data.engine.computeUiTreeSignature
import com.hambalapps.agymobile.data.engine.findBestMatchingApp
import com.hambalapps.agymobile.data.engine.formatCompactUiTreeForPrompt
import com.hambalapps.agymobile.data.engine.isAnnotationExpired
import com.hambalapps.agymobile.data.engine.matchFastOverlayCommand
import com.hambalapps.agymobile.data.engine.parseHexColorArgb
import com.hambalapps.agymobile.data.engine.parseLiveStepDirective
import com.hambalapps.agymobile.data.engine.pickFastestModelChoice
import com.hambalapps.agymobile.data.engine.pickLowestEffortChoice
import com.hambalapps.agymobile.data.engine.snapOrbToHorizontalEdge
import com.hambalapps.agymobile.data.engine.stripMarkdownForSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLayoutUtilsTest {

    @Test
    fun clampCalloutPosition_placesAboveWhenRoomAndFlipsBelowNearTop() {
        val above = clampCalloutPosition(
            anchorX = 540f,
            anchorY = 600f,
            boxW = 300f,
            boxH = 80f,
            screenW = 1080,
            screenH = 2400
        )
        assertTrue(above.bottom < 600f)
        assertEquals(390f, above.left, 0.5f)

        val flipped = clampCalloutPosition(
            anchorX = 10f,
            anchorY = 30f,
            boxW = 300f,
            boxH = 80f,
            screenW = 1080,
            screenH = 2400,
            marginPx = 16f
        )
        assertTrue(flipped.top >= 30f)
        assertEquals(16f, flipped.left, 0.5f)
    }

    @Test
    fun computeArrowStart_usesExplicitOrInwardOffset() {
        val explicit = computeArrowStart(
            targetX = 200f,
            targetY = 300f,
            explicitFromX = 50f,
            explicitFromY = 60f,
            screenW = 1080,
            screenH = 2400
        )
        assertEquals(50f to 60f, explicit)

        val (sx, sy) = computeArrowStart(
            targetX = 950f,
            targetY = 2100f,
            explicitFromX = null,
            explicitFromY = null,
            screenW = 1080,
            screenH = 2400,
            offsetPx = 140f
        )
        assertTrue(sx < 950f)
        assertTrue(sy < 2100f)
    }

    @Test
    fun isAnnotationExpired_respectsPersistentAndTimedDurations() {
        assertFalse(isAnnotationExpired(createdAtMs = 1000L, durationMs = 0L, nowMs = 999_999L))
        assertFalse(isAnnotationExpired(createdAtMs = 1000L, durationMs = 5000L, nowMs = 5999L))
        assertTrue(isAnnotationExpired(createdAtMs = 1000L, durationMs = 5000L, nowMs = 6000L))
    }

    @Test
    fun snapOrbToHorizontalEdge_snapsToNearestSide() {
        assertEquals(12, snapOrbToHorizontalEdge(currentX = 100f, orbWidth = 100, screenW = 1080, edgeMarginPx = 12))
        assertEquals(968, snapOrbToHorizontalEdge(currentX = 800f, orbWidth = 100, screenW = 1080, edgeMarginPx = 12))
    }

    @Test
    fun parseHexColorArgb_andStripMarkdownForSpeech() {
        assertEquals(0xFF4285F4.toInt(), parseHexColorArgb("#4285F4"))
        assertEquals(0x80FF0000.toInt(), parseHexColorArgb("80FF0000"))
        assertNull(parseHexColorArgb("invalid"))

        val spoken = stripMarkdownForSpeech("Tap **Wi-Fi** or check `Settings` ```code``` [docs](https://example.com)")
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("`"))
        assertTrue(spoken.contains("Wi-Fi"))
        assertTrue(spoken.contains("code block omitted"))
    }

    @Test
    fun matchFastOverlayCommand_matchesSimpleSingleIntentsAndSkipsMultiStep() {
        assertEquals(
            FastOverlayCommand.GlobalAction("home", "Home"),
            matchFastOverlayCommand("Go to home screen.")
        )
        assertEquals(
            FastOverlayCommand.GlobalAction("back", "Back"),
            matchFastOverlayCommand("please go back")
        )
        assertEquals(
            FastOverlayCommand.Scroll("down", "Scrolled down"),
            matchFastOverlayCommand("scroll down")
        )
        assertEquals(
            FastOverlayCommand.ClearAnnotations,
            matchFastOverlayCommand("clear drawings!")
        )
        assertEquals(
            FastOverlayCommand.Pause,
            matchFastOverlayCommand("take over")
        )
        assertNull(matchFastOverlayCommand("go to home screen and open YouTube"))
        assertNull(matchFastOverlayCommand("scroll down to find battery"))
    }

    @Test
    fun formatCompactUiTree_andSignature_produceCompactDeterministicOutput() {
        val nodes = listOf(
            ArtemisUiNode(
                index = 0, id = "search", text = null, contentDesc = "Search contacts",
                className = "EditText", packageName = "com.samsung.android.app.contacts",
                clickable = true, scrollable = false, editable = true, checkable = false,
                checked = null, focused = false, enabled = true,
                bounds = ArtemisBounds(40, 120, 1000, 220)
            ),
            ArtemisUiNode(
                index = 1, id = null, text = "Mr. X", contentDesc = null,
                className = "TextView", packageName = "com.samsung.android.app.contacts",
                clickable = true, scrollable = false, editable = false, checkable = false,
                checked = null, focused = false, enabled = true,
                bounds = ArtemisBounds(40, 300, 900, 420)
            )
        )
        val formatted = formatCompactUiTreeForPrompt("com.samsung.android.app.contacts", nodes, maxNodes = 1)
        assertTrue(formatted.contains("[Screen: contacts | 2 nodes (showing first 1)"))
        assertTrue(formatted.contains("#0 [EditText, clickable,editable] desc=\"Search contacts\""))
        assertFalse(formatted.contains("Mr. X"))

        val sigA = computeUiTreeSignature(nodes)
        val sigB = computeUiTreeSignature(nodes.take(1))
        assertEquals(sigA, computeUiTreeSignature(nodes))
        assertFalse(sigA == sigB)

        val toggledNodes = nodes.mapIndexed { idx, n -> if (idx == 1) n.copy(checked = true) else n }
        val focusedNodes = nodes.mapIndexed { idx, n -> if (idx == 0) n.copy(focused = true) else n }
        assertFalse(sigA == computeUiTreeSignature(toggledNodes))
        assertFalse(sigA == computeUiTreeSignature(focusedNodes))
        assertFalse(sigA == computeUiTreeSignature(nodes, foregroundPackage = "com.android.settings"))
        assertFalse(sigA == computeUiTreeSignature(nodes, keyboardOpen = true))
    }

    @Test
    fun findBestMatchingApp_ranksLabelAndPackageMatches() {
        val apps = listOf(
            InstalledAppEntry("Settings", "com.android.settings"),
            InstalledAppEntry("Contacts", "com.samsung.android.app.contacts"),
            InstalledAppEntry("WhatsApp Business", "com.whatsapp.w4b"),
            InstalledAppEntry("WhatsApp", "com.whatsapp")
        )
        assertEquals("com.samsung.android.app.contacts", findBestMatchingApp("contacts", apps)?.packageName)
        assertEquals("com.whatsapp", findBestMatchingApp("WhatsApp", apps)?.packageName)
        assertNull(findBestMatchingApp("nonexistentappxyz", apps))
    }

    @Test
    fun formatCompactUiTree_addsSparseHintAndKeyboardOpenLine() {
        val sparseNode = listOf(
            ArtemisUiNode(
                index = 0, id = null, text = null, contentDesc = null,
                className = "FrameLayout", packageName = "com.example.canvas",
                clickable = false, scrollable = false, editable = false, checkable = false,
                checked = null, focused = false, enabled = true,
                bounds = ArtemisBounds(0, 0, 1080, 2400)
            )
        )
        val sparseFormatted = formatCompactUiTreeForPrompt(
            foregroundPackage = "com.example.canvas",
            nodes = sparseNode,
            maxNodes = 60,
            keyboardOpen = true
        )
        assertTrue(sparseFormatted.contains("sparse/canvas UI"))
        assertTrue(sparseFormatted.contains("[Keyboard open]"))
    }

    @Test
    fun pickFastestModelChoice_andLowestEffort_preferHeliumOverHydrogen() {
        val models = listOf(
            "orchestrator-neon" to "Orchestrator (Neon)",
            "gemini-4-carbon-high" to "Gemini 4 Carbon (High)",
            "gemini-4-hydrogen-low" to "Gemini 4 Hydrogen (Low)",
            "gemini-4-helium-low" to "Gemini 4 Helium (Low)",
            "gemini-3-flash-lite" to "Gemini 3 Flash Lite"
        )
        assertEquals("gemini-4-helium-low", pickFastestModelChoice(models))

        val noHelium = listOf(
            "gemini-4-carbon-high" to "Gemini 4 Carbon (High)",
            "gemini-4-hydrogen-low" to "Gemini 4 Hydrogen (Low)"
        )
        assertEquals("gemini-4-hydrogen-low", pickFastestModelChoice(noHelium))

        assertEquals("low", pickLowestEffortChoice(listOf("high", "medium", "low")))
        assertEquals("minimal", pickLowestEffortChoice(listOf("high", "low", "minimal")))
    }

    @Test
    fun parseLiveStepDirective_parsesContinueDoneAndDefaultsToStop() {
        val cont = parseLiveStepDirective("continue: swiped left")
        assertTrue(cont.shouldContinue)
        assertEquals("swiped left", cont.summary)

        val done = parseLiveStepDirective("DONE: Reached target screen")
        assertFalse(done.shouldContinue)
        assertEquals("Reached target screen", done.summary)

        val mixed = parseLiveStepDirective("CONTINUE: step 1\nDONE: Finished")
        assertFalse(mixed.shouldContinue)
        assertEquals("Finished", mixed.summary)

        val plain = parseLiveStepDirective("Opened settings menu.")
        assertFalse(plain.shouldContinue)
        assertEquals("Opened settings menu.", plain.summary)

        val empty = parseLiveStepDirective("   ")
        assertFalse(empty.shouldContinue)
        assertEquals("Done", empty.summary)
    }

    @Test
    fun computeFrameFingerprint_hashesImageAndFallsBackToUiSignature() {
        val a1 = computeFrameFingerprint("base64-frame-alpha", "sig-1")
        val a2 = computeFrameFingerprint("base64-frame-alpha", "sig-2")
        val b1 = computeFrameFingerprint("base64-frame-beta", "sig-1")
        val fallback = computeFrameFingerprint(null, "sig-fallback")

        assertEquals(a1, a2)
        assertFalse(a1 == b1)
        assertTrue(a1.startsWith("img:"))
        assertEquals("ui:sig-fallback", fallback)
    }
}
