package com.lagradost.cloudstream3.desktop.download

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppDownloadLoggingTest {
    @Test fun downloadDiagnosticsDoNotIncludePrivatePathsOrTitles() {
        // The download requires GitHub release metadata, so guard its log statements
        // directly without performing a network request or installing an executable.
        val source = File(
            "src/main/kotlin/com/lagradost/cloudstream3/desktop/download/AppDownloadManager.kt",
        ).readText()
        val logStatements = source.lineSequence().filter { "AppLogger." in it }.toList()
        assertTrue(logStatements.any { "Download completed" in it })
        assertTrue(logStatements.any { "Download cancelled" in it })
        assertFalse(
            logStatements.any { line ->
                listOf("targetFile", "tempFile", "title", "absolutePath", "url").any { it in line }
            },
        )
    }
}
