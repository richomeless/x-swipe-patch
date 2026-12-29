package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val SEE_THROUGH_CLASS =
    "Lapp/template/extension/xswipe/SeeThroughSpaces;"
private const val MODIFIER_CLASS = "Landroidx/compose/ui/Modifier;"
private const val COMPOSER_CLASS = "Landroidx/compose/runtime/Composer;"

/**
 * The reusable glass chrome modifier (X 12.53.0-prod.01, classes3). Its
 * second parameter is the Haze state (dev.chrisbanes.haze.i1) the screen
 * behind the chrome is recorded into; capturing it is what lets the room
 * blur that same backdrop. 26 registers, 5 ins: p1 is the state.
 */
private object GlassChromeFingerprint : Fingerprint(
    definingClass = "Lcom/x/ui/common/glass/s;",
    name = "m",
    returnType = MODIFIER_CLASS,
    parameters = listOf(
        MODIFIER_CLASS,
        "Ldev/chrisbanes/haze/i1;",
        COMPOSER_CLASS,
        "I",
        "I",
    ),
)

/**
 * The Spaces room (classes13). The modifier parameter is copied to v12 at
 * entry and only consumed at 0x4c8, `invoke-interface {v12, v4},
 * Modifier.T(Modifier)`, where the root layout chain starts. One branch
 * (the side-pane semantics path) jumps straight to that invoke, so the
 * transform is inserted right after the recomposition skip check
 * (ComposerImpl.d0 + if-eqz) instead: every path to the root passes it, the
 * changed-check on the original modifier has already run, and v12 is
 * untouched in between.
 */
private object SpacesRoomFingerprint : Fingerprint(
    definingClass = "Lcom/x/spaces/ui/room/b;",
    name = "f0",
    returnType = "V",
    parameters = listOf(
        "Lcom/x/spaces/room/component/c2;",
        MODIFIER_CLASS,
        COMPOSER_CLASS,
        "I",
    ),
)

/**
 * The navigation host surface (classes3): every destination is composed
 * inside a Material3 Surface (androidx.compose.material3.yb.a, invoked as a
 * range v7..v19). The child holder (com.arkivanov.decompose.b, copied to v2
 * at entry and still live at the invoke) carries the destination config in
 * field a; a Space is com.x.navigation.vs. Stock already passes color 0
 * (transparent) in v9/v10 with the color default bit (4) clear in the mask
 * v19 = 122, so this hook re-asserts exactly that for Spaces only, in case
 * the opaque paint is ever moved here; it changes nothing today.
 */
private object NavigationHostFingerprint : Fingerprint(
    definingClass = "Lcom/x/subscriptions/j;",
    name = "r",
    returnType = "V",
    parameters = listOf(
        "Lcom/x/compose/core/q3;",
        "Lcom/x/sharedtransitions/d4;",
        "Lcom/arkivanov/decompose/b;",
        "Lcom/x/main/leftover/c;",
        COMPOSER_CLASS,
        "I",
    ),
)

@Suppress("unused")
val seeThroughSpacesPatch = bytecodePatch(
    name = "See-through Spaces",
    description = "Experimental: a Space becomes frosted glass, blurring whatever is behind it instead of covering it with a solid background.",
    default = false
) {
    category("Xperimental")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        // Capture the haze state whenever the glass chrome composes.
        GlassChromeFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p1 .. p1}, $SEE_THROUGH_CLASS->capture(Ljava/lang/Object;)V"
        )

        SpacesRoomFingerprint.method.apply {
            val instructions = implementation!!.instructions.toList()

            // The root chain: Modifier.T(modifier) with the room modifier as
            // receiver. Its register is the one to transform.
            val root = instructions.indexOfFirst {
                it.opcode == Opcode.INVOKE_INTERFACE &&
                    ((it as ReferenceInstruction).reference as MethodReference).let { ref ->
                        ref.definingClass == MODIFIER_CLASS && ref.name == "T"
                    }
            }
            check(root >= 0) { "See-through Spaces: room root modifier not found" }
            val modifierRegister =
                (instructions[root] as FiveRegisterInstruction).registerC
            check(modifierRegister < 16) {
                "See-through Spaces: unexpected room modifier register v$modifierRegister"
            }

            // Insert after the skip check: d0(changed, dirty), move-result,
            // if-eqz -> skip. The first d0 in the method is that check.
            val skipCheck = instructions.indexOfFirst {
                (it.opcode == Opcode.INVOKE_VIRTUAL ||
                    it.opcode == Opcode.INVOKE_VIRTUAL_RANGE) &&
                    ((it as ReferenceInstruction).reference as MethodReference).let { ref ->
                        ref.definingClass == "Landroidx/compose/runtime/r0;" &&
                            ref.name == "d0"
                    }
            }
            check(skipCheck >= 0 && skipCheck < root) {
                "See-through Spaces: room skip check not found"
            }
            check(instructions[skipCheck + 2].opcode == Opcode.IF_EQZ) {
                "See-through Spaces: unexpected room skip check shape"
            }

            addInstructions(
                skipCheck + 3,
                """
                    invoke-static { v$modifierRegister }, $SEE_THROUGH_CLASS->apply(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$modifierRegister
                    check-cast v$modifierRegister, $MODIFIER_CLASS
                """
            )
        }

        NavigationHostFingerprint.method.apply {
            val instructions = implementation!!.instructions.toList()

            // The child holder register, from the first read of its config
            // field (iget-object v0, v2, decompose/b.a). It is still the
            // holder at the Surface invoke below.
            val configRead = instructions.indexOfFirst {
                it.opcode == Opcode.IGET_OBJECT &&
                    ((it as ReferenceInstruction).reference as FieldReference).let { ref ->
                        ref.definingClass == "Lcom/arkivanov/decompose/b;" &&
                            ref.name == "a"
                    }
            }
            check(configRead >= 0) { "See-through Spaces: navigation child not found" }
            val holderRegister =
                (instructions[configRead] as TwoRegisterInstruction).registerB

            val surface = instructions.indexOfFirst {
                (it.opcode == Opcode.INVOKE_STATIC ||
                    it.opcode == Opcode.INVOKE_STATIC_RANGE) &&
                    ((it as ReferenceInstruction).reference as MethodReference).let { ref ->
                        ref.definingClass == "Landroidx/compose/material3/yb;" &&
                            ref.name == "a"
                    }
            }
            check(surface > configRead) { "See-through Spaces: host surface not found" }
            // Range v7..v19: color is the wide pair at +2, the defaults mask
            // is the last register at +12. v20 is dead here (last used as a
            // temporary for the content lambda) and serves as scratch.
            val startRegister =
                (instructions[surface] as RegisterRangeInstruction).startRegister
            val colorRegister = startRegister + 2
            val maskRegister = startRegister + 12
            val scratchRegister = maskRegister + 1

            addInstructionsWithLabels(
                surface,
                """
                    iget-object v$scratchRegister, v$holderRegister, Lcom/arkivanov/decompose/b;->a:Ljava/lang/Object;
                    instance-of v$scratchRegister, v$scratchRegister, Lcom/x/navigation/vs;
                    if-eqz v$scratchRegister, :sts_done
                    const-wide/16 v$colorRegister, 0x0
                    const/16 v$scratchRegister, -0x5
                    and-int v$maskRegister, v$maskRegister, v$scratchRegister
                """,
                ExternalLabel("sts_done", getInstruction(surface))
            )
        }
    }
}
