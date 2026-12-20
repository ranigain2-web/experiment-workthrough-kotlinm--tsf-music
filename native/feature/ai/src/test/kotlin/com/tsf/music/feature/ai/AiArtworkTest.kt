package com.tsf.music.feature.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class AiArtworkTest {

    @Test
    @DisplayName("F23 · artwork initials follow TS word-stamp rules")
    fun initialsUseFirstLettersOfFirstTwoWords() {
        // TS Artwork: first letters of the first two words, never the raw
        // first two characters ("Arijit Singh & Pritam" → "AS").
        assertEquals("AS", aiArtworkInitials("Arijit Singh & Pritam"))
        assertEquals("AS", aiArtworkInitials("arijit singh"))
        // Punctuation splits words: "Lo-fi Dreams" → "Lo fi Dreams" → "LF".
        assertEquals("LF", aiArtworkInitials("Lo-fi Dreams"))
        assertEquals("", aiArtworkInitials(""))
        assertEquals("", aiArtworkInitials("  —  "))
    }
}
