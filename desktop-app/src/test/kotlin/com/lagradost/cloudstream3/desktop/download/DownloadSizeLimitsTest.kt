package com.lagradost.cloudstream3.desktop.download

import kotlin.test.assertFailsWith
import kotlin.test.Test

class DownloadSizeLimitsTest {
    @Test fun declaredAndStreamingLimitsAreEnforced() {
        DownloadSizeLimits.checkLength(-1, 10)
        DownloadSizeLimits.checkLength(10, 10)
        assertFailsWith<IllegalArgumentException> { DownloadSizeLimits.checkLength(11, 10) }
        DownloadSizeLimits.checkChunk(9, 1, 10)
        assertFailsWith<IllegalArgumentException> { DownloadSizeLimits.checkChunk(9, 2, 10) }
        assertFailsWith<IllegalArgumentException> { DownloadSizeLimits.checkChunk(Long.MAX_VALUE, 1, 10) }
    }
}
