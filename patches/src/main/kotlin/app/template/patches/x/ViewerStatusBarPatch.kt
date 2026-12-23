package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/**
 * The video viewer's top bar (X 12.53.0-prod.01). It calls the immersive chrome
 * layer `com.x.ui.immersive.chrome.b.d(boolean, ...)` with the "hide system bars"
 * flag hardcoded to false — the photo viewer passes true at its top layer, which
 * is why photos hide the status/navigation bars with the controls and restore
 * them on exit, and videos do not.
 */
private object ViewerTopBarFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/de;",
    name = "I",
    returnType = "V",
    parameters = listOf(
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlinx/coroutines/flow/n2;",
        "Lkotlin/jvm/functions/Function0;",
        "Z",
        "Lcom/x/media/playback/timedisplay/f;",
        "Lkotlin/jvm/functions/Function1;",
        "Lkotlin/jvm/functions/Function1;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function1;",
        "Ljava/lang/String;",
        "Lkotlin/jvm/functions/Function0;",
        "Landroidx/compose/ui/Modifier;",
        "Landroidx/compose/runtime/Composer;",
        "I",
    ),
)

private const val BARS_CLASS = "Lapp/template/extension/xswipe/ViewerBars;"

/**
 * FeedDismissed event (swipe/back exit), created by the dismiss callback
 * after the throw flight. Backup restore point for back/close exits; on its
 * own it was too late for single-video posts, whose short flight to a large
 * inline rect ends before the returning inset, shifting the timeline.
 */
private object FeedDismissedFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/s8;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Lcom/x/video/tab/c2;"),
)

/**
 * Merged onReleased handler for the video pull-to-dismiss (tag 18, receiver
 * is the pull controller d4). It decides dismiss vs snap-back and launches
 * the flight; hooking its return lets the extension restore the bars at the
 * decision, before the flight, masked by the whole animation like the
 * photo viewer. The extension checks the tag/receiver/dismissing flag, so
 * other merged cases and snap-backs are untouched.
 */
private object PullReleasedFingerprint : Fingerprint(
    definingClass = "Lcom/x/ui/common/media/editor/captions/tray/i;",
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
    description = "In the video viewer, the status bar hides when the controls hide and returns when they show, like the photo viewer.",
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

        FeedDismissedFingerprint.method.apply {
            val last = implementation!!.instructions.toList().lastIndex
            addInstructions(last, "invoke-static {}, $BARS_CLASS->showBarsEarly()V")
        }

        PullReleasedFingerprint.method.apply {
            // Insert before every return so the decision check runs however
            // the merged handler exits. Descending order keeps indices valid.
            val returns = implementation!!.instructions.toList()
                .mapIndexedNotNull { index, instruction ->
                    index.takeIf { instruction.opcode == Opcode.RETURN_OBJECT }
                }
            check(returns.isNotEmpty()) { "No return found in onReleased handler" }
            returns.asReversed().forEach { index ->
                addInstructions(
                    index,
                    "invoke-static/range {p0 .. p0}, $BARS_CLASS->onPullReleased(Ljava/lang/Object;)V"
                )
            }
        }

        ViewerTopBarFingerprint.method.apply {
            val instructions = implementation!!.instructions.toList()
            val invoke = instructions.indexOfFirst {
                (it.opcode == Opcode.INVOKE_STATIC || it.opcode == Opcode.INVOKE_STATIC_RANGE) &&
                    ((it as ReferenceInstruction).reference as MethodReference).let { ref ->
                        ref.definingClass == "Lcom/x/ui/immersive/chrome/b;" && ref.name == "d"
                    }
            }
            check(invoke >= 0) { "Immersive chrome call not found in video top bar" }
            val flagRegister = when (val instruction = instructions[invoke]) {
                is FiveRegisterInstruction -> instruction.registerC
                is RegisterRangeInstruction -> instruction.startRegister
                else -> error("Unexpected chrome call instruction: $instruction")
            }
            // Flip "hide system bars" to true, exactly like the photo viewer.
            // X's own DisposableEffect then hides the bars with the controls and
            // restores them when the viewer leaves composition — no extension
            // state machine (the old ViewerBars hooks are retired).
            addInstructions(invoke, "const/4 v$flagRegister, 0x1")
        }
    }
}
