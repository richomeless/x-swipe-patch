package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.patch

private const val PIP_EXTENSION_CLASS = "Lapp/template/extension/xswipe/PipTogglePatch"

private val COMPATIBILITY_X_PIP = Compatibility(
    name = "X",
    packageName = "com.twitter.android",
    apkFileType = ApkFileType.APKM,
    appIconColor = 0x000000,
    targets = listOf(
        AppTarget(version = "12.46.1-prod.01")
    )
)

private object PipApplicationOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/x/android/XApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf(),
)

@Suppress("unused")
val pipTogglePatch = patch(
    name = "PiP / background toggle",
    description = "Adds a button in the video viewer's top bar to choose picture-in-picture or background play, and enters PiP automatically when you press Home.",
    default = true
) {
    compatibleWith(COMPATIBILITY_X_PIP)

    extendWith("extensions/extension.mpe")

    execute {
        PipApplicationOnCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $PIP_EXTENSION_CLASS;->install(Landroid/app/Application;)V"
        )
    }
}
