/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.patches.music.misc.innertube

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.classDefBy
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patches.music.misc.album.WatchNextResponseModelConstructorFingerprint
import app.morphe.patches.music.misc.extension.sharedExtensionPatch
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import com.android.tools.smali.dexlib2.AccessFlags

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/music/patches/innertube/InternalResponseStore;"

private const val PLAYER_RESPONSE_INTERFACE = "Lwvb;"
private const val PLAYER_RESPONSE_IMPLEMENTOR = "Lwve;"

/**
 * Captures the player and watch-next responses the app receives, so the extension can reuse
 * them instead of repeating the same YouTube requests.
 */
@Suppress("unused")
val internalResponsePatch = patch(
    description = "Captures the app's own player and watch-next responses for extension features."
) {
    dependsOn(sharedExtensionPatch)

    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    execute {
        val responseClass = WatchNextResponseModelConstructorFingerprint.method
            .parameterTypes.single().toString()

        val toByteArray = generateSequence(classDefBy(responseClass)) { classDef ->
            classDef.superclass?.let { classDefByOrNull(it) }
        }.flatMap { it.methods }.first { method ->
            method.name == "toByteArray" && method.parameterTypes.isEmpty()
                    && method.returnType == "[B"
        }

        val serializeMethod = mutableClassDefBy(EXTENSION_CLASS).methods.first {
            it.name == "serializeMessage" && it.parameterTypes.size == 1
        }
        serializeMethod.addInstructions(
            0,
            """
                check-cast p0, $responseClass
                invoke-virtual { p0 }, ${toByteArray.definingClass}->toByteArray()[B
                move-result-object p0
                return-object p0
            """
        )

        WatchNextResponseModelConstructorFingerprint.method.addInstruction(
            0,
            "invoke-static { p1 }, $EXTENSION_CLASS->captureWatchNextResponse(Ljava/lang/Object;)V"
        )

        val playerResponseClass = mutableClassDefBy(PLAYER_RESPONSE_IMPLEMENTOR)
        val parseMethods = playerResponseClass.methods.filter { method ->
            AccessFlags.STATIC.isSet(method.accessFlags)
                    && method.returnType == PLAYER_RESPONSE_INTERFACE
                    && method.parameterTypes.size == 2
                    && method.parameterTypes[0] == "[B"
                    && method.parameterTypes[1] == "J"
        }
        require(parseMethods.isNotEmpty()) {
            "No player response parse methods found in $PLAYER_RESPONSE_IMPLEMENTOR"
        }
        parseMethods.forEach { method ->
            method.addInstruction(
                0,
                "invoke-static { p0 }, $EXTENSION_CLASS->capturePlayerResponse([B)V"
            )
        }
    }
}
