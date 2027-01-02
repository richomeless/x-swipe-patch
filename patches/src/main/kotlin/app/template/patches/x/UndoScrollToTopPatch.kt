package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch

private const val UNDO_CLASS = "Lapp/template/extension/xswipe/UndoScrollToTop;"

private object UndoScrollAppFingerprint : Fingerprint(
    definingClass = "Lcom/x/android/XApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf(),
)

/**
 * LazyListState's three scroll-to-item entry points, hooked at entry so the
 * extension can snapshot the position before a jump to item 0:
 *  - f(II, Continuation) animateScrollToItem (suspend, state machine body)
 *  - k(II, Continuation) scrollToItem (suspend)
 *  - j(II) requestScrollToItem (synchronous; also what restore calls, with a
 *    non-zero target, so it cannot re-trigger the capture)
 * Class and method letters verified in dex for 12.53.0 (lazy/o0),
 * 12.54.3 and 12.54.4 (both lazy/q0); only the class name moved.
 */
private fun lazyScrollMethod(className: String, name: String, suspend: Boolean) = Fingerprint(
    definingClass = className,
    name = name,
    returnType = if (suspend) "Ljava/lang/Object;" else "V",
    parameters = if (suspend) {
        listOf("I", "I", "Lkotlin/coroutines/Continuation;")
    } else {
        listOf("I", "I")
    },
)

@Suppress("unused")
val undoScrollToTopPatch = bytecodePatch(
    name = "Undo scroll to top",
    description = "After tapping Home to scroll back to the top, a Return pill " +
        "appears above the bottom bar and takes you back to where you were. " +
        "Turn it off in Extras > Timeline > Undo scroll to top.",
    default = true
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    finalize {
        markSettingsPresent("undoScrollPresent")
    }

    execute {
        UndoScrollAppFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $UNDO_CLASS->install(Landroid/app/Application;)V"
        )

        val className = when {
            lazyScrollMethod("Landroidx/compose/foundation/lazy/o0;", "j", false).methodOrNull != null ->
                "Landroidx/compose/foundation/lazy/o0;"
            lazyScrollMethod("Landroidx/compose/foundation/lazy/q0;", "j", false).methodOrNull != null ->
                "Landroidx/compose/foundation/lazy/q0;"
            else -> error("Undo scroll to top: LazyListState not found in this X version")
        }

        // p0 = LazyListState, p1 = target index, p2 = target offset in all
        // three. Void call, no move-result, no register type changes.
        for ((name, suspend) in listOf("f" to true, "k" to true, "j" to false)) {
            lazyScrollMethod(className, name, suspend).method.addInstructions(
                0,
                "invoke-static {p0, p1, p2}, $UNDO_CLASS->onScrollRequest(Ljava/lang/Object;II)V"
            )
        }
    }
}
