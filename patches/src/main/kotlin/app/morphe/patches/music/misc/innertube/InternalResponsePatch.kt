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
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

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

        val playerToByteArray = generateSequence(classDefBy(PLAYER_RESPONSE_PROTO)) { classDef ->
            classDef.superclass?.let { classDefByOrNull(it) }
        }.flatMap { it.methods }.first { method ->
            method.name == "toByteArray" && method.parameterTypes.isEmpty()
                    && method.returnType == "[B"
        }
        val serializePlayerResponseMethod = mutableClassDefBy(EXTENSION_CLASS).methods.first {
            it.name == "serializePlayerResponse" && it.parameterTypes.size == 1
        }
        serializePlayerResponseMethod.addInstructions(
            0,
            """
                check-cast p0, $PLAYER_RESPONSE_PROTO
                invoke-virtual { p0 }, ${playerToByteArray.definingClass}->toByteArray()[B
                move-result-object p0
                return-object p0
            """
        )

        WatchNextResponseModelConstructorFingerprint.method.addInstruction(
            0,
            "invoke-static { p1 }, $EXTENSION_CLASS->captureWatchNextResponse(Ljava/lang/Object;)V"
        )

        // Player responses reach the app through several request paths. Most call the instance
        // parser directly (or through w), while some model constructors call x. Hook both parser
        // implementations, guarded by the player response proto type, instead of only w/x.
        val parseHelper = mutableClassDefBy(PROTOBUF_PARSE_HELPER)
        val parseHooks = listOf(
            "u" to false,
            "x" to true,
        )
        val parseMethods = parseHooks.map { (name, isStatic) ->
            val matches = parseHelper.methods.filter { method ->
                AccessFlags.STATIC.isSet(method.accessFlags) == isStatic
                        && method.name == name
                        && method.returnType == PROTOBUF_MESSAGE_LITE
                        && method.parameterTypes.size == 2
                        && method.parameterTypes[0] == "[B"
                        && method.parameterTypes[1] == PROTOBUF_MESSAGE_LITE
            }
            require(matches.size == 1) {
                "Expected one $name player response parse method in $PROTOBUF_PARSE_HELPER, " +
                        "found ${matches.size}"
            }
            matches.single()
        }
        parseMethods.forEach { method ->
            val isStatic = AccessFlags.STATIC.isSet(method.accessFlags)
            val bytesRegister = if (isStatic) "p0" else "p1"
            val defaultRegister = if (isStatic) "p1" else "p2"
            method.addInstructions(
                0,
                """
                    instance-of t0, $defaultRegister, $PLAYER_RESPONSE_PROTO
                    if-eqz t0, :skip_capture_player_response
                    invoke-static { $bytesRegister }, $EXTENSION_CLASS->capturePlayerResponse([B)V
                    :skip_capture_player_response
                    nop
                """
            )
        }

        fun referencesField(method: Method, definingClass: String, name: String): Boolean =
            method.implementation?.instructions?.any { instruction ->
                instruction is ReferenceInstruction
                        && (instruction.reference as? FieldReference)?.let { reference ->
                    reference.definingClass == definingClass && reference.name == name
                } == true
            } == true

        fun referencesMethod(method: Method, definingClass: String, name: String): Boolean =
            method.implementation?.instructions?.any { instruction ->
                instruction is ReferenceInstruction
                        && (instruction.reference as? MethodReference)?.let { reference ->
                    reference.definingClass == definingClass && reference.name == name
                } == true
            } == true

        fun isPlayerResponseModelParser(method: Method): Boolean =
            AccessFlags.STATIC.isSet(method.accessFlags)
                    && method.parameterTypes.size == 2
                    && method.parameterTypes[0].toString() == "[B"
                    && method.parameterTypes[1].toString() == "J"
                    && referencesField(method, PLAYER_RESPONSE_PROTO, "a")

        val playerResponseModel = mutableClassDefBy { classDef ->
            classDef.methods.any { method ->
                isPlayerResponseModelParser(method)
                        && referencesField(method, PROTOBUF_PARSE_HELPER, "f")
            }
        }
        val inlinedModelParsers = playerResponseModel.methods.filter { method ->
            isPlayerResponseModelParser(method)
                    && !referencesMethod(method, PROTOBUF_PARSE_HELPER, "w")
        }
        require(inlinedModelParsers.isNotEmpty()) {
            "Expected a cached player response model parser in " +
                    "${playerResponseModel.type}, found ${inlinedModelParsers.size}"
        }
        inlinedModelParsers.forEach { method ->
            method.addInstructions(
                0,
                """
                    invoke-static { p0 }, $EXTENSION_CLASS->capturePlayerResponse([B)V
                """
            )
        }

        playerResponseModel.methods.filter { method ->
            method.name == "<init>"
                    && method.parameterTypes.isNotEmpty()
                    && method.parameterTypes[0].toString() == PLAYER_RESPONSE_PROTO
        }.forEach { method ->
            method.addInstructions(
                0,
                """
                    invoke-static { p1 }, $EXTENSION_CLASS->capturePlayerResponseObject(Ljava/lang/Object;)V
                """
            )
        }
    }
}
