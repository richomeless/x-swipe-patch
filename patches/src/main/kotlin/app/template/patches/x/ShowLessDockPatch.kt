package app.template.patches.x

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.mutableClassDefBy

// X 12.54: showless/k.e turns the floating bar's dock into the "Show less" position, which moves
// the button into the Spaces bar's row. Without a dock it sits above the whole bottom bar.
private const val SHOW_LESS_CLASS = "Lcom/x/urt/items/post/showless/k;"

@Suppress("unused")
private val showLessAboveSpacesPatch = bytecodePatch(
    name = "Show less above Spaces bar",
    description = "Keeps the Show less button above the floating navigation bar while a Space is playing",
    default = true
) {
    category("Interface")
    compatibleWith(COMPATIBILITY_X)

    execute {
        val dock = mutableClassDefBy(SHOW_LESS_CLASS).methods.first {
            it.name == "e" && it.parameterTypes.map(CharSequence::toString) == listOf("Lcom/x/ui/common/d1;")
        }
        dock.addInstructions(
            0,
            """
                const/4 v0, 0x0
                return-object v0
            """
        )
    }
}
