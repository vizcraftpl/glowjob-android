package pl.vizcraft.glowjob

import org.junit.Assert.assertEquals
import org.junit.Test

class NpuRequestTest {
    @Test fun makerAppearsOnce() {
        assertEquals("motorola signature", NpuRequest.phoneName("motorola", "motorola signature"))
        assertEquals("samsung SM-F741B", NpuRequest.phoneName("samsung", "SM-F741B"))
        assertEquals("Google Pixel 9", NpuRequest.phoneName("Google", "Pixel 9"))
    }
}
