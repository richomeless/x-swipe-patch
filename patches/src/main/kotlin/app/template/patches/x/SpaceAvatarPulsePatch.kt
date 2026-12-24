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
private const val TRANSITIONS = "Landroidx/compose/animation/core/g;"
private const val INFINITE = "Landroidx/compose/animation/core/r0;"
private const val SPEC = "Landroidx/compose/animation/core/n0;"
private const val STATE = "Landroidx/compose/animation/core/o0;"
private const val COMPOSER_IMPL = "Landroidx/compose/runtime/r0;"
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
            ImmutableMethodImplementation(16, emptyList(), emptyList(), emptyList())
        ).toMutable()

        // e = muted, f = talking.
        // While talking the scale runs 1.0 <-> 1.16, 280 ms each way, like X's own talking icon.
        // Each branch has its own group, because the animation exists only while talking.
        pulse.addInstructions(
            0,
            """
                const/high16 v8, 0x3f800000
                move-object v9, p2
                check-cast v9, $COMPOSER_IMPL
                iget-boolean v0, p1, $PARTICIPANT->e:Z
                if-nez v0, :idle
                iget-boolean v0, p1, $PARTICIPANT->f:Z
                if-eqz v0, :idle

                const v0, 0x5853a001
                invoke-virtual { v9, v0 }, $COMPOSER_IMPL->n0(I)V
                const-string v0, "xsPulse"
                const/4 v2, 0x0
                invoke-static { v0, p2, v2 }, $TRANSITIONS->p(Ljava/lang/String;${COMPOSER}I)$INFINITE
                move-result-object v10
                const/16 v0, 0x118
                const/4 v1, 0x0
                sget-object v2, Landroidx/compose/animation/core/f0;->d:Landroidx/compose/animation/core/x;
                const/4 v3, 0x2
                invoke-static { v0, v1, v2, v3 }, $TRANSITIONS->t(IILandroidx/compose/animation/core/d0;I)Landroidx/compose/animation/core/r2;
                move-result-object v0
                sget-object v1, Landroidx/compose/animation/core/c1;->Reverse:Landroidx/compose/animation/core/c1;
                const-wide/16 v2, 0x0
                const/4 v4, 0x4
                invoke-static { v0, v1, v2, v3, v4 }, $TRANSITIONS->n(Landroidx/compose/animation/core/c0;Landroidx/compose/animation/core/c1;JI)$SPEC
                move-result-object v3
                move-object v0, v10
                const/high16 v1, 0x3f800000
                const v2, 0x3f947ae1
                const-string v4, "xsPulseScale"
                move-object/from16 v5, p2
                const/16 v6, 0x71b8
                const/4 v7, 0x0
                invoke-static/range { v0 .. v7 }, $TRANSITIONS->d(${INFINITE}FF${SPEC}Ljava/lang/String;${COMPOSER}II)$STATE
                move-result-object v0
                invoke-virtual { v0 }, $STATE->getValue()Ljava/lang/Object;
                move-result-object v0
                check-cast v0, Ljava/lang/Float;
                invoke-virtual { v0 }, Ljava/lang/Float;->floatValue()F
                move-result v8
                const/4 v0, 0x0
                invoke-virtual { v9, v0 }, $COMPOSER_IMPL->u(Z)V
                goto :apply

                :idle
                const v0, 0x5853a002
                invoke-virtual { v9, v0 }, $COMPOSER_IMPL->n0(I)V
                const/4 v0, 0x0
                invoke-virtual { v9, v0 }, $COMPOSER_IMPL->u(Z)V

                :apply
                invoke-static { p0, v8, v8 }, $SCALE_CLASS->j(${MODIFIER}FF)$MODIFIER
                move-result-object v0
                return-object v0
            """
        )
        room.methods.add(pulse)
    }
}
