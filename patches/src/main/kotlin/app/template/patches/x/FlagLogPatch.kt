package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val FLAG_LOG = "Lapp/template/extension/xswipe/FlagLog;"
private const val REPOSITORY = "Lcom/x/featureswitches/FeatureSwitchesRepositoryImpl;"

private object FlagGetFingerprint : Fingerprint(
    definingClass = REPOSITORY,
    name = "getBoolean",
    returnType = "Z",
    parameters = listOf("Ljava/lang/String;", "Z"),
)

private object FlagPeekFingerprint : Fingerprint(
    definingClass = REPOSITORY,
    name = "peekBoolean",
    returnType = "Z",
    parameters = listOf("Ljava/lang/String;", "Z"),
)

@Suppress("unused")
val flagLogPatch = bytecodePatch(
    name = "Diagnostic: log feature switches",
    description = "Temporary. Writes each feature switch X reads to logcat under the tag XFlags.",
    default = true
) {
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        listOf(FlagGetFingerprint, FlagPeekFingerprint).forEach { fingerprint ->
            fingerprint.method.apply {
                val returns = implementation!!.instructions.toList().withIndex()
                    .filter { it.value.opcode == Opcode.RETURN }
                    .map { it.index to (it.value as OneRegisterInstruction).registerA }

                // Back to front so earlier indexes stay valid. Replacing keeps jump targets.
                returns.reversed().forEach { (index, register) ->
                    replaceInstruction(index, "invoke-static/range {v$register .. v$register}, $FLAG_LOG->value(Z)V")
                    addInstructions(index + 1, "return v$register")
                }

                addInstructions(0, "invoke-static/range {p1 .. p1}, $FLAG_LOG->key(Ljava/lang/String;)V")
            }
        }
    }
}
