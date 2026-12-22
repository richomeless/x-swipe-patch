package app.template.patches.x

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch

private const val SPACE_DELAY_CLASS = "Lapp/template/extension/xswipe/SpaceDelay;"

@Suppress("unused")
val spaceMicSyncPatch = patch(
    name = "Sync Spaces mic with audio",
    description = "Experimental: when listening to a Space, mic on/off changes appear when the matching audio is heard.",
    default = true
) {
    compatibleWith(COMPATIBILITY_X)

    // Brings in the shared extension code.
    dependsOn(smoothSpacesPatch)

    execute {
        // The stream metadata carries the time it was sent.
        val onMetadata = mutableClassDefBy("Lcom/x/spaces/audio/c;").methods.first { method ->
            method.parameterTypes.map { it.toString() } == listOf("Landroidx/media3/common/c1;")
        }
        onMetadata.addInstructions(0, "invoke-static/range {p1 .. p1}, $SPACE_DELAY_CLASS->metadata(Ljava/lang/Object;)V")

        val bus = mutableClassDefBy("Lcom/x/utils/b;").methods

        // Non-suspending send.
        bus.first { it.name == "c" && it.returnType == "Z" }.addInstructions(
            0,
            """
                invoke-static {p0, p1}, $SPACE_DELAY_CLASS->hold(Ljava/lang/Object;Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :xs_send
                return v0
                :xs_send
                nop
            """
        )

        // Suspending send.
        bus.first { it.name == "b" && it.parameterTypes.size == 2 }.addInstructions(
            0,
            """
                invoke-static {p0, p1}, $SPACE_DELAY_CLASS->hold(Ljava/lang/Object;Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :xs_send
                sget-object v0, Lkotlin/Unit;->a:Lkotlin/Unit;
                return-object v0
                :xs_send
                nop
            """
        )
    }
}
