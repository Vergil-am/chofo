package dev.dogetime.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StorageTest {
    @Test
    fun readsTheSizesAddOnsWrite() {
        assertEquals(2_158_221_066L, parseSizeBytes("2.01 GB"))
        assertEquals(734_003_200L, parseSizeBytes("700MB"))
        assertEquals(1_503_238_553L, parseSizeBytes("1,4 GiB"))
        assertEquals(1_099_511_627_776L, parseSizeBytes("💾 1 TB"))
        assertEquals(512L * 1024, parseSizeBytes("512 kb"))
    }

    @Test
    fun ignoresTextThatIsNotASize() {
        assertNull(parseSizeBytes(""))
        assertNull(parseSizeBytes("x265 HEVC"))
        assertNull(parseSizeBytes("12 seeders"))
    }
}
