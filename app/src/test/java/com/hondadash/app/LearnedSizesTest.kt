package com.hondadash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 尺寸记忆只负责"记住真实比例"，不参与限制仪表尺寸。 */
class LearnedSizesTest {

    @Test
    fun formatRoundTripsThroughParse() {
        assertEquals("480x638", LearnedSizes.format(480, 638))
        assertEquals(480 to 638, LearnedSizes.parse("480x638"))
        assertEquals(1024 to 600, LearnedSizes.parse(" 1024X600 "))
        assertEquals(1080 to 480, LearnedSizes.parse("1080x480"))
    }

    @Test
    fun malformedSizesAreRejected() {
        listOf(null, "", "480", "480x", "axb", "480x625", "48x64", "1922x600", "480x624x1")
            .forEach { assertNull("应拒绝: $it", LearnedSizes.parse(it)) }
    }
}
