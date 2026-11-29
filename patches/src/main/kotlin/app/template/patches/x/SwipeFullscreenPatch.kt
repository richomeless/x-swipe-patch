package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.patch

private const val EXTENSION_CLASS = "Lapp/template/extension/xswipe/SwipeFullscreenPatch"

private val COMPATIBILITY_X = Compatibility(
    name = "X",
    packageName = "com.twitter.android",
    apkFileType = ApkFileType.APKM,
    appIconColor = 0x000000,
    targets = listOf(
        AppTarget(version = "12.46.1-prod.01")
    )
)

/**
 * Event handler lambda of the X video viewer (androidx.compose.runtime.p2 after R8 merging).
 * The only constructor of that class with these 9 captured parameters. X 12.46.1-prod.01 only.
 * (12.43.0 used androidx.compose.material3.m3 with m1/k/t1/n; the names change every release.)
 */
private object ViewerHandlerConstructorFingerprint : Fingerprint(
    definingClass = "Landroidx/compose/runtime/p2;",
    name = "<init>",
    returnType = "V",
    parameters = listOf(
        "Landroidx/compose/runtime/n1;",
        "Lcom/x/video/tab/m;",
        "Lkotlin/jvm/functions/Function1;",
        "Landroidx/compose/runtime/n1;",
        "Landroidx/compose/runtime/n1;",
        "Landroidx/compose/runtime/u1;",
        "Lkotlinx/coroutines/channels/m;",
        "Landroidx/compose/runtime/n1;",
        "Landroidx/compose/runtime/n1;",
    ),
)

private object ApplicationOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/x/android/XApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf(),
)

@Suppress("unused")
val swipeFullscreenPatch = patch(
    name = "Swipe to fullscreen",
    description = "In the video viewer, swipe up to enter fullscreen landscape and swipe down to return to portrait.",
    default = true
) {
    compatibleWith(COMPATIBILITY_X)

    extendWith("extensions/extension.mpe")

    execute {
        // 1) Install the touch interceptor when the app starts.
        ApplicationOnCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $EXTENSION_CLASS;->install(Landroid/app/Application;)V"
        )

        // 2) Capture the viewer event handler and the "fullscreen clicked" event (m7.a).
        //    Insert-only before return-void, reusing the existing local register v0.
        val constructor = ViewerHandlerConstructorFingerprint.method
        val returnIndex = constructor.implementation!!.instructions.count() - 1
        constructor.addInstructions(
            returnIndex,
            """
                invoke-static {p0}, $EXTENSION_CLASS;->register(Ljava/lang/Object;)V
                sget-object v0, Lcom/x/video/tab/m7;->a:Lcom/x/video/tab/m7;
                invoke-static {v0}, $EXTENSION_CLASS;->setEvent(Ljava/lang/Object;)V
            """
        )
    }
}
