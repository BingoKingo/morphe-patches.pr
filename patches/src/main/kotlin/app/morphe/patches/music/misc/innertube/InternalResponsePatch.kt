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

private const val PROTOBUF_PARSE_HELPER = "Laiwu;"
private const val PLAYER_RESPONSE_PROTO = "Lamzs;"
private const val PROTOBUF_MESSAGE_LITE = "Lcom/google/protobuf/MessageLite;"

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

        // Player responses reach the app through several request paths, but all of them parse
        // the raw bytes with the same protobuf helper. Hook that helper, guarded by the player
        // response proto type, instead of only the model parse methods used by some paths.
        val parseHelper = mutableClassDefBy(PROTOBUF_PARSE_HELPER)
        val parseMethods = parseHelper.methods.filter { method ->
            AccessFlags.STATIC.isSet(method.accessFlags)
                    && method.name in setOf("w", "x")
                    && method.returnType == PROTOBUF_MESSAGE_LITE
                    && method.parameterTypes.size == 2
                    && method.parameterTypes[0] == "[B"
                    && method.parameterTypes[1] == PROTOBUF_MESSAGE_LITE
        }
        require(parseMethods.size == 2) {
            "Expected w/x player response parse methods in $PROTOBUF_PARSE_HELPER, " +
                    "found ${parseMethods.size}"
        }
        parseMethods.forEach { method ->
            method.addInstructions(
                0,
                """
                    instance-of t0, p1, $PLAYER_RESPONSE_PROTO
                    if-eqz t0, :skip_capture_player_response
                    invoke-static { p0 }, $EXTENSION_CLASS->capturePlayerResponse([B)V
                    :skip_capture_player_response
                    nop
                """
            )
        }
    }
}
