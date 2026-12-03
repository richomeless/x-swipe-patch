package app.template.patches.x

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS = "Lapp/template/extension/xswipe/SwipeFullscreenPatch"
private const val AMBIENT_CLASS = "Lapp/template/extension/xswipe/AmbientGlow"
private const val ORIENTATION_CLASS = "Lapp/template/extension/xswipe/OrientationFollow"
private const val AUDIO_BYPASS_CLASS = "Lapp/template/extension/xswipe/AudioFocusBypass;"
private const val AUDIO_MANAGER = "Landroid/media/AudioManager;"

internal val COMPATIBILITY_X = Compatibility(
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

/**
 * Merges the extension (Java code) into the app once, for whichever of the patches below is
 * selected. Not selectable on its own (no name).
 */
private val xExtensionPatch = bytecodePatch {
    extendWith("extensions/extension.mpe")
}

@Suppress("unused")
val swipeFullscreenPatch = patch(
    name = "Swipe to fullscreen",
    description = "In the video viewer, swipe up to enter fullscreen landscape and swipe down to return to portrait.",
    default = true
) {
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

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

@Suppress("unused")
val ambientModePatch = patch(
    name = "Ambient mode",
    description = "Soft glow around the video in the X video viewer, using the video's own colours (like Glass Player). Works on its own, without the swipe patch.",
    default = false
) {
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        ApplicationOnCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $AMBIENT_CLASS;->install(Landroid/app/Application;)V"
        )
    }
}

@Suppress("unused")
val followRotationPatch = patch(
    name = "Follow device rotation",
    description = "Fullscreen landscape follows how the phone is held: with the right side of the phone down the video enters reverse landscape, and flipping the phone 180 degrees in fullscreen flips the video with it, both ways. Works together with \"Swipe to fullscreen\".",
    default = false
) {
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        ApplicationOnCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, $ORIENTATION_CLASS;->install(Landroid/app/Application;)V"
        )
    }
}

/** One AudioManager audio-focus call that is redirected to AudioFocusBypass. */
private class AudioFocusCall(
    val name: String,
    val parameters: List<String>,
    val returnType: String,
    val staticSignature: String,
)

private val AUDIO_FOCUS_CALLS = listOf(
    AudioFocusCall(
        name = "requestAudioFocus",
        parameters = listOf("Landroid/media/AudioManager\$OnAudioFocusChangeListener;", "I", "I"),
        returnType = "I",
        staticSignature = "requestAudioFocus(Landroid/media/AudioManager;Landroid/media/AudioManager\$OnAudioFocusChangeListener;II)I",
    ),
    AudioFocusCall(
        name = "requestAudioFocus",
        parameters = listOf("Landroid/media/AudioFocusRequest;"),
        returnType = "I",
        staticSignature = "requestAudioFocus(Landroid/media/AudioManager;Landroid/media/AudioFocusRequest;)I",
    ),
    AudioFocusCall(
        name = "abandonAudioFocus",
        parameters = listOf("Landroid/media/AudioManager\$OnAudioFocusChangeListener;"),
        returnType = "I",
        staticSignature = "abandonAudioFocus(Landroid/media/AudioManager;Landroid/media/AudioManager\$OnAudioFocusChangeListener;)I",
    ),
    AudioFocusCall(
        name = "abandonAudioFocusRequest",
        parameters = listOf("Landroid/media/AudioFocusRequest;"),
        returnType = "I",
        staticSignature = "abandonAudioFocusRequest(Landroid/media/AudioManager;Landroid/media/AudioFocusRequest;)I",
    ),
)

/** The audio-focus call an instruction makes on AudioManager, or null if it is not one. */
private fun audioFocusCallOf(instruction: Any): AudioFocusCall? {
    val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    if (reference.definingClass != AUDIO_MANAGER) return null
    val parameters = reference.parameterTypes.map { it.toString() }
    return AUDIO_FOCUS_CALLS.firstOrNull { it.name == reference.name && it.parameters == parameters }
}

@Suppress("unused")
val keepAudioPlayingPatch = patch(
    name = "Keep audio playing",
    description = "X videos no longer take audio focus from other apps and no longer stop when another app plays audio, so X can play together with music, other players or MixedAudio.",
    default = false
) {
    compatibleWith(COMPATIBILITY_X)

    dependsOn(xExtensionPatch)

    execute {
        // Every call to AudioManager.requestAudioFocus / abandonAudioFocus in the whole app is
        // redirected to AudioFocusBypass (matched by the framework call, never obfuscated), so no
        // player, ad or library path can still ask the system for focus. Each call is replaced in
        // place by an invoke-static with the same registers (the receiver becomes the first
        // argument), so the code after it is untouched.
        var replaced = 0

        classDefForEach { classDef ->
            val hasCall = classDef.methods.any { method ->
                method.implementation?.instructions?.any { audioFocusCallOf(it) != null } == true
            }
            if (!hasCall) return@classDefForEach

            for (method in mutableClassDefBy(classDef).methods) {
                val instructions = method.implementation?.instructions?.toList() ?: continue
                for ((index, instruction) in instructions.withIndex()) {
                    val call = audioFocusCallOf(instruction) ?: continue
                    val target = "$AUDIO_BYPASS_CLASS->${call.staticSignature}"
                    val replacement = when (instruction) {
                        is FiveRegisterInstruction -> {
                            val registers = listOf(
                                instruction.registerC, instruction.registerD, instruction.registerE,
                                instruction.registerF, instruction.registerG,
                            ).take(instruction.registerCount)
                            "invoke-static { ${registers.joinToString(", ") { "v$it" }} }, $target"
                        }
                        is RegisterRangeInstruction -> {
                            val first = instruction.startRegister
                            val last = first + instruction.registerCount - 1
                            "invoke-static/range { v$first .. v$last }, $target"
                        }
                        else -> continue
                    }
                    method.replaceInstruction(index, replacement)
                    replaced++
                }
            }
        }

        // Fail loudly instead of producing an APK where nothing changed.
        check(replaced > 0) { "Keep audio playing: no AudioManager audio-focus call found in this X version" }
    }
}
