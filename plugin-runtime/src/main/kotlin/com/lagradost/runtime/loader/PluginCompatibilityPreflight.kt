package com.lagradost.runtime.loader

import java.io.File

/**
 * Advisory compatibility assessment. Never treats a symbol count as proof of
 * working Android behavior, and never emits plugin-controlled text into logs.
 */
object PluginCompatibilityPreflight {
    data class Summary(val classesScanned: Int, val counts: Map<PluginAbiAnalyzer.Kind, Int>) {
        val totalIssues: Int get() = counts.values.sum()
        fun diagnostic(): String =
            "classes=$classesScanned potentialIssues=$totalIssues " +
                PluginAbiAnalyzer.Kind.entries.joinToString(" ") { it.name + "=" + (counts[it] ?: 0) }
    }

    fun inspect(archive: File): Summary {
        com.lagradost.runtime.security.PluginArchiveLimits.verify(archive)
        val report = PluginAbiAnalyzer.scan(archive)
        return Summary(report.classesScanned, report.issues.groupingBy { it.kind }.eachCount())
    }
}

/** Safe categorical diagnostics; exception text can contain private URLs or data. */
object PluginFailureDiagnostics {
    enum class Category {
        DEX_CONVERSION,
        JVM_METHOD_LIMIT,
        JVM_HEAP,
        MISSING_METHOD,
        MISSING_FIELD,
        MISSING_CLASS,
        JVM_VERIFICATION,
        CLASS_VERSION,
        BINARY_LINKAGE,
        SECURITY,
        IO,
        CANCELLED,
        INITIALIZATION,
    }

    fun classify(error: Throwable): Category {
        val chain = generateSequence(error) { it.cause }.take(32).toList()
        return when {
            chain.any { it is kotlinx.coroutines.CancellationException } -> Category.CANCELLED
            chain.any { it is OutOfMemoryError } -> Category.JVM_HEAP
            chain.any { it is PluginDexMethodTooLargeException } -> Category.JVM_METHOD_LIMIT
            chain.any { it is PluginDexConversionException } -> Category.DEX_CONVERSION
            chain.any { it is NoSuchMethodError } -> Category.MISSING_METHOD
            chain.any { it is NoSuchFieldError } -> Category.MISSING_FIELD
            chain.any { it is NoClassDefFoundError || it is ClassNotFoundException } -> Category.MISSING_CLASS
            chain.any { it is UnsupportedClassVersionError } -> Category.CLASS_VERSION
            chain.any { it is VerifyError || it is ClassFormatError } -> Category.JVM_VERIFICATION
            chain.any { it is LinkageError } -> Category.BINARY_LINKAGE
            chain.any { it is SecurityException } -> Category.SECURITY
            chain.any { it is java.io.IOException } -> Category.IO
            else -> Category.INITIALIZATION
        }
    }
}
