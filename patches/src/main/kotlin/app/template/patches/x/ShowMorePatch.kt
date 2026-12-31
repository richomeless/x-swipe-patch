package app.template.patches.x

import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val SHOW_MORE_CLASS = "Lapp/template/extension/xswipe/ShowMore;"

// X's "Show more" size animation, names as in X 12.54.3-prod.01: e.b(distance) builds the
// spring, f.E1 draws the fade of the new text over 150 px.
private const val SPEC_CLASS = "Lcom/x/urt/items/post/expand/e;"
private const val NODE_CLASS = "Lcom/x/urt/items/post/expand/f;"
private val X_FADE_PX = 150f.toRawBits()

@Suppress("unused")
val smoothShowMorePatch = bytecodePatch(
    name = "Smooth show more",
    description = "iPhone-like animation when expanding and collapsing posts",
    default = true
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        val spec = mutableClassDefBy(SPEC_CLASS).methods.first {
            it.returnType == "Landroidx/compose/animation/core/t1;"
        }
        val index = spec.implementation!!.instructions.indexOfFirst { it.opcode == Opcode.DOUBLE_TO_FLOAT }
        check(index >= 0) { "Smooth show more: spring stiffness not found" }
        val stiffness = (spec.implementation!!.instructions.elementAt(index) as OneRegisterInstruction).registerA
        spec.addInstructions(
            index + 1,
            """
                invoke-static {v$stiffness}, $SHOW_MORE_CLASS->stiffness(F)F
                move-result v$stiffness
            """
        )

        val draw = mutableClassDefBy(NODE_CLASS).methods.first { it.name == "E1" }
        val fade = draw.implementation!!.instructions.indexOfFirst {
            (it as? NarrowLiteralInstruction)?.narrowLiteral == X_FADE_PX
        }
        check(fade >= 0) { "Smooth show more: fade distance not found" }
        val register = (draw.implementation!!.instructions.elementAt(fade) as OneRegisterInstruction).registerA
        draw.replaceInstruction(fade, "invoke-static {}, $SHOW_MORE_CLASS->fade()F")
        draw.addInstructions(fade + 1, "move-result v$register")
    }
}
