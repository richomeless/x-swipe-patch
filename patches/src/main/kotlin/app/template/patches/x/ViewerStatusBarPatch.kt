package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

private const val BARS_CLASS = "Lapp/template/extension/xswipe/ViewerBars;"
private const val CHROME_VISIBILITY = "Lcom/x/ui/immersive/chrome/x0;"

/** A derived state of the video viewer that reads the chrome visibility (X 12.53.0-prod.01). */
private object ViewerChromeReadFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/gd;",
    name = "invoke",
    returnType = "Ljava/lang/Object;",
    parameters = listOf(),
)

/**
 * The per-page viewer composable; it reads the chrome visibility on every recomposition,
 * unlike the derived state above, which only re-runs when something reads it.
 */
private object ViewerPageChromeFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/nc;",
    name = "invoke",
    returnType = "Ljava/lang/Object;",
    parameters = listOf("Ljava/lang/Object;", "Ljava/lang/Object;"),
)

/**
 * Another per-page viewer composable (the other entry path into the immersive viewer);
 * same chrome read pattern as nc: Function0.invoke() compared against x0.VISIBLE.
 */
private object ViewerPageChrome2Fingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/ic;",
    name = "invoke",
    returnType = "Ljava/lang/Object;",
    parameters = listOf("Ljava/lang/Object;", "Ljava/lang/Object;"),
)

/** Derived state reading the same chrome visibility (case 0 of a merged lambda). */
private object ViewerChromeDerivedFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/bc;",
    name = "invoke",
    returnType = "Ljava/lang/Object;",
    parameters = listOf(),
)

/**
 * Merged viewer-event handler (tag 7); its invoke receives every viewer event,
 * including FeedDismissed (swipe/back) and CloseClicked, so exiting the viewer
 * while the chrome is hidden restores the status bar immediately.
 */
private object ViewerEventFingerprint : Fingerprint(
    definingClass = "Landroidx/compose/material3/g3;",
    name = "invoke",
    returnType = "Ljava/lang/Object;",
    parameters = listOf("Ljava/lang/Object;"),
)

private object ViewerBarsAppFingerprint : Fingerprint(
    definingClass = "Lcom/x/android/XApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf(),
)

@Suppress("unused")
val viewerStatusBarPatch = bytecodePatch(
    name = "Hide status bar with video controls",
    description = "In the video viewer, the status bar hides when the controls hide and returns when they show.",
    default = true
) {
    category("Video & audio")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        ViewerBarsAppFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $BARS_CLASS->install(Landroid/app/Application;)V"
        )

        ViewerEventFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p1 .. p1}, $BARS_CLASS->onViewerEvent(Ljava/lang/Object;)V"
        )

        ViewerChromeReadFingerprint.method.apply {
            val instructions = implementation!!.instructions.toList()
            val cast = instructions.indexOfFirst {
                it.opcode == Opcode.CHECK_CAST &&
                    ((it as ReferenceInstruction).reference as TypeReference).type == CHROME_VISIBILITY
            }
            val register = (instructions[cast] as OneRegisterInstruction).registerA
            addInstructions(
                cast + 1,
                "invoke-static/range {v$register .. v$register}, $BARS_CLASS->onChrome(Ljava/lang/Object;)V"
            )
        }

        listOf(
            ViewerPageChromeFingerprint,
            ViewerPageChrome2Fingerprint,
            ViewerChromeDerivedFingerprint,
        ).forEach { fingerprint -> fingerprint.method.apply {
            val instructions = implementation!!.instructions.toList()
            // `this.a.invoke() == x0.VISIBLE`: the register loaded just before the
            // sget-object of VISIBLE holds the current chrome visibility.
            val sget = instructions.indexOfFirst {
                it.opcode == Opcode.SGET_OBJECT &&
                    ((it as ReferenceInstruction).reference as FieldReference).definingClass == CHROME_VISIBILITY
            }
            val register = (instructions[sget - 1] as OneRegisterInstruction).registerA
            addInstructions(
                sget,
                "invoke-static/range {v$register .. v$register}, $BARS_CLASS->onChrome(Ljava/lang/Object;)V"
            )
        } }
    }
}
