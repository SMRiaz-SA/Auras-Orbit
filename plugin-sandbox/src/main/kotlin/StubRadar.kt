import com.lagradost.runtime.loader.PluginAbiAnalyzer
import java.io.File

/** A diagnostic, not a claim of functional Android compatibility. */
object StubRadar {
    fun scanForMissingStubs(jarFile: File): String {
        val report = PluginAbiAnalyzer.scan(jarFile)
        return buildString {
            appendLine("--- PLUGIN BINARY COMPATIBILITY REPORT ---")
            appendLine("Classes scanned: " + report.classesScanned)
            appendLine("Potential host API issues: " + report.issues.size)
            report.issues.forEach {
                appendLine(" - " + it.kind + ": " + it.symbol + " (referenced by " + it.caller + ")")
            }
            appendLine("Direct Android/AndroidX and CloudStream bytecode references only.")
            appendLine("Resolved members may still be stubs; optional paths, reflection, permissions, and runtime behavior require separate tests.")
        }
    }
}
