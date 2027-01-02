package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch

private const val PERF_CLASS = "Lapp/template/extension/xswipe/PerfDiag;"

private object PerfDiagAppFingerprint : Fingerprint(
    definingClass = "Lcom/x/android/XApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf(),
)

/**
 * DIAG ONLY (diag branch, never dev/main): always-on performance logger meant to stay
 * selected for days. Aggregated frame stats every 5s, main-thread stall watchdog with
 * stack sampling, memory/GC/CPU/network sample every 10s, lifecycle and volume-down
 * MARKs, to folder /storage/emulated/0/1/ (if writable,
 * else the app's external files dir; first log line names the path) and logcat tag
 * XPerfDiag. Standalone: no ScrollDiag/PagerSpeed in this diag build.
 * Consumes no events; main thread does no file I/O.
 */
@Suppress("unused")
val performanceDiagnosticsPatch = bytecodePatch(
    name = "Performance diagnostics",
    description = "Diagnostic only: always-on performance log (frames, stalls, memory, GC, CPU, network) to /storage/emulated/0/1/. Volume down marks a slow moment.",
    default = true
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        PerfDiagAppFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $PERF_CLASS->install(Landroid/app/Application;)V"
        )
    }
}
