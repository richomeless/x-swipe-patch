package app.template.patches.x

import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val SHOW_MORE_CLASS = "Lapp/template/extension/xswipe/ShowMore;"

// X's "Show more" size animation, names as in X 12.54.3-prod.01: e.b(distance) builds the
// spring, f.M0 draws the post body while it runs.
private const val SPEC_CLASS = "Lcom/x/urt/items/post/expand/e;"
private const val NODE_CLASS = "Lcom/x/urt/items/post/expand/f;"
// The post body composable, and the flag it checks before applying e.a (off by default in X).
// j7 in 12.54.3, i7 in 12.54.4; the flag field is a:Z in both.
private val POST_CLASSES = listOf(
    "Lcom/x/urt/items/post/j7;",
    "Lcom/x/urt/items/post/i7;",
)

@Suppress("unused")
val smoothShowMorePatch = bytecodePatch(
    name = "Smooth show more",
    description = "Animation when expanding and collapsing posts",
    default = true
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    finalize {
        markSettingsPresent("showMorePresent")
    }

    execute {
        val postClass = POST_CLASSES.first { type ->
            mutableClassDefBy(type).methods.any { method ->
                method.implementation?.instructions?.any {
                    (it as? ReferenceInstruction)?.reference?.toString()
                        ?.startsWith("$SPEC_CLASS->a(") == true
                } == true
            }
        }
        val body = mutableClassDefBy(postClass).methods.first { method ->
            method.implementation?.instructions?.any {
                (it as? ReferenceInstruction)?.reference?.toString()?.startsWith("$SPEC_CLASS->a(") == true
            } == true
        }
        val read = body.implementation!!.instructions.indexOfFirst {
            it.opcode == Opcode.IGET_BOOLEAN &&
                (it as ReferenceInstruction).reference.toString() == "$postClass->a:Z"
        }
        check(read >= 0) { "Smooth show more: animation flag not found" }
        val flag = (body.implementation!!.instructions.elementAt(read) as OneRegisterInstruction).registerA
        body.addInstructions(
            read + 1,
            """
                invoke-static {v$flag}, $SHOW_MORE_CLASS->animate(Z)Z
                move-result v$flag
            """
        )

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

        // X starts its crossfade from H1; take it over.
        val swap = mutableClassDefBy(NODE_CLASS).methods.first { it.name == "H1" }
        swap.addInstructions(
            0,
            """
                invoke-static/range {p0 .. p0}, $SHOW_MORE_CLASS->handOver(Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :original
                return-void
                :original
                nop
            """
        )

        val draw = mutableClassDefBy(NODE_CLASS).methods.first { it.name == "M0" }
        val returns = draw.implementation!!.instructions.withIndex()
            .filter { it.value.opcode == Opcode.RETURN_VOID }
            .map { it.index }
        check(returns.isNotEmpty()) { "Smooth show more: draw exit not found" }
        // Last first, so earlier indexes stay valid.
        returns.asReversed().forEach {
            draw.addInstructions(it, "invoke-static {}, $SHOW_MORE_CLASS->end()V")
        }
        draw.addInstructions(
            0,
            "invoke-static {p0, p1}, $SHOW_MORE_CLASS->begin(Ljava/lang/Object;Ljava/lang/Object;)V"
        )
    }
}
