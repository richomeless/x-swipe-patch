package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags

private const val PROFILE_SWIPE_CLASS = "Lapp/template/extension/xswipe/ProfileSwipe;"

/**
 * X's swipe-left-to-open-profile gesture modifier in the video player
 * (com.x.video.tab.z5.y in 12.54.3/12.54.4, l5.m in 12.53; the shape below is
 * unique in all three versions, and profile swipe is its only caller).
 * Parameter 3 is the enabled flag: false returns the input Modifier unchanged,
 * with the composer group properly started and ended, so no touch detector is
 * installed for the gesture.
 */
private object ProfileSwipeGestureFingerprint : Fingerprint(
    definingClass = "Lcom/x/video/tab/",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC, AccessFlags.FINAL),
    returnType = "Landroidx/compose/ui/Modifier;",
    parameters = listOf(
        "Landroidx/compose/ui/Modifier;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Z",
        "Lkotlin/jvm/functions/Function1;",
        "Lkotlin/jvm/functions/Function1;",
        "Lkotlin/jvm/functions/Function0;",
        "Landroidx/compose/runtime/Composer;",
    ),
)

@Suppress("unused")
val disableSwipeToProfilePatch = bytecodePatch(
    name = "Disable swipe to profile",
    description = "Swipe left in the video player no longer opens the author's profile. " +
        "Turn it back on in Extras > Video viewer > Disable swipe to profile.",
    default = true
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    finalize {
        markSettingsPresent("profileSwipePresent")
    }

    execute {
        // p3 is the enabled flag. The extension forces it off while the
        // "Disable swipe to profile" switch in Extras is on (the default)
        // and hands X's own value back while it is off, so the switch works
        // without restarting X. Boolean in, boolean out: no cast needed.
        ProfileSwipeGestureFingerprint.method.addInstructions(
            0,
            """
                invoke-static { p3 }, $PROFILE_SWIPE_CLASS->gate(Z)Z
                move-result p3
            """
        )
    }
}
