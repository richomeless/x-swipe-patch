package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch

private const val FRAME_DIAG_CLASS = "Lapp/template/extension/xswipe/FrameDiag;"

private object FrameDiagAppFingerprint : Fingerprint(
    definingClass = "Lcom/x/android/XApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf(),
)

/**
 * Opt-in frame-drop diagnostic patch.
 * Attaches Window.OnFrameMetricsAvailableListener on a background thread and logs
 * slow frames (>=16.7ms) plus 10-second summaries with phase breakdowns to logcat
 * (tag: XFrameDiag) and Download/x-frame-diag.txt.
 */
@Suppress("unused")
val frameDropDiagPatch = bytecodePatch(
    name = "Frame drop diagnostics",
    description = "Logs slow frames (>=16.7ms) and 10-second summaries to Download/x-frame-diag.txt and logcat tag XFrameDiag to diagnose scroll jank.",
    default = false
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        FrameDiagAppFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $FRAME_DIAG_CLASS->install(Landroid/app/Application;)V"
        )
    }
}
