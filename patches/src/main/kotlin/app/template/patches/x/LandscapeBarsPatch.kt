package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val LANDSCAPE_BARS_CLASS =
    "Lapp/template/extension/xswipe/LandscapeBars;"

/**
 * The video viewer's top bar proper (X 12.53.0-prod.01). Unlike de.I, which
 * returns early unless orientation is VERTICAL, this top bar composes in
 * both orientations. Its 9th parameter is the orientation provider it
 * already invokes and compares against e1.HORIZONTAL for padding, and it
 * calls the immersive chrome layer
 * `com.x.ui.immersive.chrome.b.d(boolean, ...)` with the "hide system bars"
 * flag hardcoded to false (registers v0..v8, flag in v0, changed-mask in v7).
 */
private object LandscapeTopBarFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/topbar/e;",
    name = "a",
    returnType = "V",
    parameters = listOf(
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lcom/x/ui/immersive/chrome/w0;",
        "Lcom/x/video/tab/clip/g;",
        "Lkotlin/jvm/functions/Function0;",
        "Z",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function1;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lcom/x/subscriptions/m0;",
        "Landroidx/compose/ui/Modifier;",
        "Z",
        "Lcom/x/video/tab/h2;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function1;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlinx/coroutines/flow/e3;",
        "Landroidx/compose/runtime/Composer;",
        "I",
    ),
)

@Suppress("unused")
val landscapeBarsPatch = bytecodePatch(
    name = "Hide bars in landscape fullscreen",
    description = "In landscape fullscreen, the status bar and navigation bar hide with the video controls, so the video fills the whole screen. Portrait is unchanged.",
    default = true
) {
    category("Video & audio")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        LandscapeTopBarFingerprint.method.apply {
            val instructions = implementation!!.instructions.toList()
            val invoke = instructions.indexOfFirst {
                (it.opcode == Opcode.INVOKE_STATIC ||
                    it.opcode == Opcode.INVOKE_STATIC_RANGE) &&
                    ((it as ReferenceInstruction).reference as MethodReference).let { ref ->
                        ref.definingClass == "Lcom/x/ui/immersive/chrome/b;" &&
                            ref.name == "d"
                    }
            }
            check(invoke >= 0) { "Immersive chrome call not found in video top bar" }
            val flagRegister = when (val instruction = instructions[invoke]) {
                is FiveRegisterInstruction -> instruction.registerC
                is RegisterRangeInstruction -> instruction.startRegister
                else -> error("Unexpected chrome call instruction: $instruction")
            }
            // The changed-mask is the 8th argument of the chrome call.
            val maskRegister = flagRegister + 7
            // Replace the hardcoded false flag with "viewer is horizontal",
            // read from the orientation provider (9th parameter, p8). X's own
            // DisposableEffect then hides status+navigation bars with the
            // controls in landscape and restores them on exit or rotate-back;
            // portrait gets false, exactly like stock. Clearing the low
            // changed-mask bits stops Compose keeping the stale constant
            // across rotation instead of re-evaluating the flag.
            addInstructions(
                invoke,
                """
                    move-object/from16 v$flagRegister, p8
                    invoke-static { v$flagRegister }, $LANDSCAPE_BARS_CLASS->isHorizontal(Ljava/lang/Object;)Z
                    move-result v$flagRegister
                    and-int/lit8 v$maskRegister, v$maskRegister, -0x7
                """
            )
        }
    }
}
