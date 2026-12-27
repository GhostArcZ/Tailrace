package com.tailrace.app.ui.details

import org.junit.Assert.assertEquals
import org.junit.Test

class BreakableNameTest {
    private fun shown(name: String) = breakableName(name).replace('\u200B', '|')

    @Test
    fun aLineMayEndAfterEachDotUnderscoreAndHyphen() {
        assertEquals("The.|Show.|S01E01.|x264-|GROUP.mkv", shown("The.Show.S01E01.x264-GROUP.mkv"))
        assertEquals("a_|b_|c", shown("a_b_c"))
    }

    @Test
    fun theEndingStaysWithTheWordBeforeIt() {
        assertEquals("README.txt", shown("README.txt"))
        assertEquals("film-.mkv", shown("film-.mkv"))
        assertEquals(".nfo", shown(".nfo"))
        assertEquals("No ending", shown("No ending"))
    }
}
