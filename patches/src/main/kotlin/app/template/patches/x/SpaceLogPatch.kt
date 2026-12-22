package app.template.patches.x

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode

private const val MESSAGE_CLASS = "Lcom/x/thrift/periscope/api/chatman/Message;"
private const val SPACE_LOG_CLASS = "Lapp/template/extension/xswipe/SpaceLog;"

@Suppress("unused")
val spaceLogPatch = patch(
    name = "Spaces event log",
    description = "Diagnostic only: saves Spaces events (including names and chat text) to a file in Downloads.",
    default = false
) {
    compatibleWith(COMPATIBILITY_X)

    // Brings in the shared extension code.
    dependsOn(smoothSpacesPatch)

    execute {
        var hooked = 0
        for (method in mutableClassDefBy(MESSAGE_CLASS).methods) {
            if (method.name != "<init>") continue
            val instructions = method.implementation?.instructions?.toList() ?: continue
            for (index in instructions.indices.reversed()) {
                if (instructions[index].opcode != Opcode.RETURN_VOID) continue
                // Replace keeps jump labels on the hook; the return is added back after it.
                method.replaceInstruction(
                    index,
                    "invoke-static/range {p0 .. p0}, $SPACE_LOG_CLASS->message(Ljava/lang/Object;)V"
                )
                method.addInstructions(index + 1, "return-void")
                hooked++
            }
        }
        check(hooked > 0) { "Spaces event log: Message constructor not found" }

        // The decoder of incoming events reads the type of every message.
        val getType = mutableClassDefBy(MESSAGE_CLASS).methods.first { it.name.startsWith("getType") }
        getType.addInstructions(0, "invoke-static/range {p0 .. p0}, $SPACE_LOG_CLASS->message(Ljava/lang/Object;)V")

        // One line at app start proves that file writing works.
        val onCreate = mutableClassDefBy("Lcom/x/android/XApplication;").methods.first { it.name == "onCreate" }
        onCreate.addInstructions(0, "invoke-static/range {p0 .. p0}, $SPACE_LOG_CLASS->message(Ljava/lang/Object;)V")

        // Listeners: speaking data arrives as timed metadata inside the audio stream.
        val onMetadata = mutableClassDefBy("Lcom/x/spaces/audio/c;").methods.first { method ->
            method.parameterTypes.map { it.toString() } == listOf("Landroidx/media3/common/c1;")
        }
        onMetadata.addInstructions(0, "invoke-static/range {p1 .. p1}, $SPACE_LOG_CLASS->message(Ljava/lang/Object;)V")

        // Every new participant state (includes the mic state shown on screen).
        var states = 0
        for (method in mutableClassDefBy("Lcom/x/spaces/participant/r;").methods) {
            if (method.name != "<init>") continue
            val instructions = method.implementation?.instructions?.toList() ?: continue
            for (index in instructions.indices.reversed()) {
                if (instructions[index].opcode != Opcode.RETURN_VOID) continue
                method.replaceInstruction(
                    index,
                    "invoke-static/range {p0 .. p0}, $SPACE_LOG_CLASS->message(Ljava/lang/Object;)V"
                )
                method.addInstructions(index + 1, "return-void")
                states++
            }
        }
        check(states > 0) { "Spaces event log: participant state not found" }
    }
}
