package app.template.patches.x

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

// Names are obfuscated and belong to X 12.53.0-prod.01.
private const val ROOM_CLASS = "Lcom/x/spaces/ui/room/b;"
private const val PARTICIPANT = "Lcom/x/spaces/model/u;"
private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
private const val ANIMATE_CLASS = "Landroidx/compose/animation/core/j;"
private const val ANIMATE_STATE = "Landroidx/compose/animation/core/h;"
private const val SCALE_CLASS = "Landroidx/compose/ui/draw/j;"
private const val PULSE = "xsPulse"

private fun Instruction.reference() = (this as? ReferenceInstruction)?.reference?.toString().orEmpty()

@Suppress("unused")
val spaceAvatarPulsePatch = patch(
    name = "Speaker avatar pulse",
    description = "Experimental: in a Space, a speaker's picture grows and shrinks with their voice.",
    default = false
) {
    category("Spaces")
    compatibleWith(COMPATIBILITY_X)

    execute {
        val room = mutableClassDefBy(ROOM_CLASS)

        // The participant cell.
        val cell = room.methods.first { method ->
            method.name == "L" && method.parameterTypes.firstOrNull()?.toString() == PARTICIPANT
        }
        val code = cell.implementation!!.instructions.toList()

        // The avatar size modifier: size(64.dp).
        val size = code.indexOfFirst {
            it.reference().startsWith("Landroidx/compose/foundation/layout/v3;->q($MODIFIER")
        }
        require(size >= 0) { "Speaker avatar pulse: avatar not found" }

        val before = code.subList(0, size)
        val modifierRegister = (code[size + 1] as OneRegisterInstruction).registerA
        val participantRegister = (before.last {
            it.reference().startsWith("$PARTICIPANT->c:")
        } as TwoRegisterInstruction).registerB
        val composerRegister = (before.last {
            it.reference().startsWith("Landroidx/compose/runtime/i;->I($COMPOSER")
        } as FiveRegisterInstruction).registerC

        require(maxOf(modifierRegister, participantRegister, composerRegister) < 16) {
            "Speaker avatar pulse: unexpected registers"
        }

        // Scale is added before the circle clip, so the whole circle grows.
        cell.addInstructions(
            size + 2,
            """
                invoke-static { v$modifierRegister, v$participantRegister, v$composerRegister }, $ROOM_CLASS->$PULSE($MODIFIER$PARTICIPANT$COMPOSER)$MODIFIER
                move-result-object v$modifierRegister
            """
        )

        val pulse = ImmutableMethod(
            ROOM_CLASS,
            PULSE,
            listOf(MODIFIER, PARTICIPANT, COMPOSER).map { ImmutableMethodParameter(it, null, null) },
            MODIFIER,
            0x9, // public static
            null,
            null,
            ImmutableMethodImplementation(13, emptyList(), emptyList(), emptyList())
        ).toMutable()

        // e = muted, f = talking, g = audio level (0..1).
        // Talking: 1.03 + 0.09 * sqrt(min(level / 0.3, 1)). Otherwise 1.0.
        pulse.addInstructions(
            0,
            """
                const/high16 v0, 0x3f800000
                iget-boolean v1, p1, $PARTICIPANT->e:Z
                if-nez v1, :animate
                iget-boolean v1, p1, $PARTICIPANT->f:Z
                if-eqz v1, :animate
                iget v1, p1, $PARTICIPANT->g:F
                const v2, 0x3e99999a
                div-float v1, v1, v2
                const/4 v2, 0x0
                invoke-static { v1, v2 }, Ljava/lang/Math;->max(FF)F
                move-result v1
                invoke-static { v1, v0 }, Ljava/lang/Math;->min(FF)F
                move-result v1
                float-to-double v2, v1
                invoke-static { v2, v3 }, Ljava/lang/Math;->sqrt(D)D
                move-result-wide v2
                double-to-float v1, v2
                const v2, 0x3db851ec
                mul-float v1, v1, v2
                const v2, 0x3f83d70a
                add-float v0, v1, v2
                :animate
                const/4 v1, 0x0
                const/4 v2, 0x0
                const/4 v3, 0x0
                move-object/from16 v4, p2
                const/4 v5, 0x0
                const/16 v6, 0x1a
                invoke-static/range { v0 .. v6 }, $ANIMATE_CLASS->b(FLandroidx/compose/animation/core/o;Ljava/lang/String;Lkotlin/jvm/functions/Function1;${COMPOSER}II)$ANIMATE_STATE
                move-result-object v0
                invoke-virtual { v0 }, $ANIMATE_STATE->getValue()Ljava/lang/Object;
                move-result-object v0
                check-cast v0, Ljava/lang/Float;
                invoke-virtual { v0 }, Ljava/lang/Float;->floatValue()F
                move-result v0
                invoke-static { p0, v0, v0 }, $SCALE_CLASS->j(${MODIFIER}FF)$MODIFIER
                move-result-object v0
                return-object v0
            """
        )
        room.methods.add(pulse)
    }
}
