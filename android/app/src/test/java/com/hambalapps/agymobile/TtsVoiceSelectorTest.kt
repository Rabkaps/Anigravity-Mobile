package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.engine.TtsVoiceCandidate
import com.hambalapps.agymobile.data.engine.TtsVoiceSelector
import com.hambalapps.agymobile.data.engine.stripMarkdownForSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TtsVoiceSelectorTest {

    private val sampleVoices = listOf(
        TtsVoiceCandidate(
            name = "en-us-x-sfg-local",
            localeTag = "en-US",
            language = "en",
            country = "US",
            quality = 400,
            isNetworkConnectionRequired = false,
            notInstalled = false
        ),
        TtsVoiceCandidate(
            name = "en-us-x-tpf-network",
            localeTag = "en-US",
            language = "en",
            country = "US",
            quality = 500,
            isNetworkConnectionRequired = true,
            notInstalled = false
        ),
        TtsVoiceCandidate(
            name = "en-us-legacy-espeak",
            localeTag = "en-US",
            language = "en",
            country = "US",
            quality = 300,
            isNetworkConnectionRequired = false,
            notInstalled = false
        ),
        TtsVoiceCandidate(
            name = "en-us-x-missing-neural",
            localeTag = "en-US",
            language = "en",
            country = "US",
            quality = 500,
            isNetworkConnectionRequired = false,
            notInstalled = true
        ),
        TtsVoiceCandidate(
            name = "fr-fr-x-vlf-local",
            localeTag = "fr-FR",
            language = "fr",
            country = "FR",
            quality = 500,
            isNetworkConnectionRequired = false,
            notInstalled = false
        )
    )

    @Test
    fun rankVoices_prefersInstalledHighQualityNeuralMatchingLocale() {
        val ranked = TtsVoiceSelector.rankVoices(sampleVoices, Locale.US)
        assertFalse(ranked.any { it.name == "en-us-x-missing-neural" })
        assertFalse(ranked.any { it.localeTag == "fr-FR" })
        assertEquals("en-us-x-tpf-network", ranked.first().name)
        assertEquals("Online Neural", ranked.first().badge)
        assertEquals("en-us-legacy-espeak", ranked.last().name)
    }

    @Test
    fun pickBestVoiceName_honorsRequestedInstalledOrFallsBack() {
        assertEquals(
            "en-us-x-sfg-local",
            TtsVoiceSelector.pickBestVoiceName(sampleVoices, Locale.US, "en-us-x-sfg-local")
        )
        assertEquals(
            "en-us-x-tpf-network",
            TtsVoiceSelector.pickBestVoiceName(sampleVoices, Locale.US, "")
        )
        assertEquals(
            "en-us-x-tpf-network",
            TtsVoiceSelector.pickBestVoiceName(sampleVoices, Locale.US, "en-us-x-missing-neural")
        )
        assertNull(TtsVoiceSelector.pickBestVoiceName(emptyList(), Locale.US, ""))
    }

    @Test
    fun stripMarkdownForSpeech_cleansUrlsAndLongPaths() {
        val spoken = stripMarkdownForSpeech(
            "Updated /data/data/com.hambalapps.agymobile/files/home/app/MainActivity.kt and see https://example.com/some/long/path"
        )
        assertTrue(spoken.contains("MainActivity.kt"))
        assertFalse(spoken.contains("/data/data/"))
        assertTrue(spoken.contains("link"))
        assertFalse(spoken.contains("https://"))
    }
}
