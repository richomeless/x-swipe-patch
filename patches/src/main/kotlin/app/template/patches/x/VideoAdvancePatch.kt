package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val VIDEO_ADVANCE_CLASS = "Lapp/template/extension/xswipe/VideoAdvance;"

/**
 * X's swipe-to-dismiss nested-scroll connection for the video pager
 * (com.x.video.tab.t4 in 12.54.3/12.54.4, w3 in 12.53), onPreScroll.
 * The shape below is unique in all three versions: it is the only
 * public-final (source, Offset) -> Offset method under com.x.video.tab.
 * (Parameter order is source first in this Compose version, as X's own
 * body checks source == 1 for a finger drag.)
 *
 * Deliberately NOT the pager's userScrollEnabled flag: holding the pager
 * that way stops nested-scroll dispatch, and the dismiss pull only ever
 * starts from the pager's overscroll leftover in this connection's
 * onPostScroll, so dismiss starves. Answering onPreScroll instead keeps
 * the pager scrollable and the dispatch alive; the extension consumes
 * the vertical drag before the pager can advance and feeds drag-down
 * into X's own dismiss offset. See VideoAdvance.java.
 */
private object DismissConnectionPreScrollFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
    returnType = "J",
    parameters = listOf("I", "J"),
)

/**
 * The same connection's onPreFling. The bare shape also matches an
 * unrelated suspend method in 12.53, so the holder class must implement
 * the nested-scroll connection interface and carry the engaged boolean;
 * with that, the match is unique in all three versions.
 */
private object DismissConnectionPreFlingFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
    returnType = "Ljava/lang/Object;",
    parameters = listOf("J", "Lkotlin/coroutines/Continuation;"),
    custom = { _, classDef ->
        classDef.interfaces.any { it.startsWith("Landroidx/compose/ui/input/nestedscroll/") } &&
            classDef.fields.any { it.type == "Z" }
    },
)

@Suppress("unused")
val disableVideoAdvancePatch = bytecodePatch(
    name = "Disable video advance",
    description = "Swiping up or down in the video player no longer moves to the next or " +
        "previous video. Swipe down to dismiss still works. " +
        "Turn it back on in Extras > Video viewer > Disable video advance.",
    // Not default-selected, unlike most of this bundle: it changes the
    // player's core navigation, so it stays opt-in until its dismiss
    // behaviour is confirmed on a device. Once selected, the Extras
    // switch defaults on like the others.
    default = false
) {
    category("Video & audio")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    finalize {
        markSettingsPresent("videoAdvancePresent")
    }

    execute {
        // p0 = connection, p1 = source, p2/p3 = available Offset.
        // The extension returns the consumed Offset, or Long.MIN_VALUE to
        // run X's own body untouched (switch off, animation source, or any
        // shape it does not recognise). v0-v4 are dead locals at entry in
        // all three versions (13 registers, 4 ins).
        DismissConnectionPreScrollFingerprint.method.addInstructions(
            0,
            """
                invoke-static/range {p0 .. p3}, $VIDEO_ADVANCE_CLASS->preScroll(Ljava/lang/Object;IJ)J
                move-result-wide v0
                const-wide v2, -0x8000000000000000L
                cmp-long v4, v0, v2
                if-eqz v4, :xs_advance_stock
                return-wide v0
                :xs_advance_stock
                nop
            """
        )

        // onPreFling: without this, a fast swipe could still advance on
        // velocity alone through the pager's snap, even though the drag
        // itself was consumed above. The extension eats the vertical
        // velocity only while no dismiss pull is engaged; engaged, X's
        // own body is the dismiss decision and runs untouched. Optional:
        // if the Velocity value class cannot be read out of X's own
        // method, the drag block above still applies and only fling
        // advance remains possible, so this never fails the build.
        runCatching {
            val fling = DismissConnectionPreFlingFingerprint.method
            val velocityClasses = fling.implementation?.instructions
                ?.mapNotNull { instruction ->
                    val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                    reference?.definingClass?.takeIf {
                        reference.name == "<init>" &&
                            reference.parameterTypes.map { type -> type.toString() } == listOf("J") &&
                            it.startsWith("Landroidx/compose/ui/unit/")
                    }
                }
                ?.distinct()
                .orEmpty()
            check(velocityClasses.size == 1) {
                "expected one Velocity class, found $velocityClasses"
            }
            val velocityClass = velocityClasses.single()
                .removePrefix("L").removeSuffix(";").replace('/', '.')
            // p0 = connection, p1/p2 = velocity, p3 = continuation.
            // v0/v1 are dead locals at entry (6 registers, 4 ins).
            fling.addInstructions(
                0,
                """
                    const-string v0, "$velocityClass"
                    invoke-static {p0, p1, p2, v0}, $VIDEO_ADVANCE_CLASS->preFling(Ljava/lang/Object;JLjava/lang/String;)Ljava/lang/Object;
                    move-result-object v0
                    if-eqz v0, :xs_advance_fling_stock
                    return-object v0
                    :xs_advance_fling_stock
                    nop
                """
            )
        }.onFailure {
            println("Disable video advance: fling guard skipped (${it.message})")
        }
    }
}
