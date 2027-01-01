/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.patches.music.misc.originaltitles

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml
import app.morphe.patches.all.misc.resources.addResourcesPatch
import app.morphe.patches.music.layout.miniplayer.MiniPlayerConstructorFingerprint
import app.morphe.patches.music.misc.extension.sharedExtensionPatch
import app.morphe.patches.music.misc.innertube.internalResponsePatch
import app.morphe.patches.music.misc.playservice.is_9_39_or_greater
import app.morphe.patches.music.misc.playservice.versionCheckPatch
import app.morphe.patches.music.misc.settings.PreferenceScreen
import app.morphe.patches.music.misc.settings.settingsPatch
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import app.morphe.patches.music.video.information.musicVideoInformationPatch
import app.morphe.patches.shared.misc.mediasession.addSetMetadataTransformHook
import app.morphe.patches.shared.misc.mediasession.addSetPlaybackStateHook
import app.morphe.patches.shared.misc.mediasession.mediaSessionHookPatch
import app.morphe.patches.shared.misc.settings.preference.SwitchPreference
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val MANAGER_CLASS =
    "Lapp/morphe/extension/music/patches/originaltitles/OriginalMetadataManager;"
private const val ORIGINAL_UI_CLASS =
    "Lapp/morphe/extension/music/patches/originaltitles/OriginalTitlesUi;"
private const val ORIGINAL_TITLES_VIEW_TAG =
    "app.morphe.extension.music.patches.originaltitles.OriginalTitlesView"

val restoreOriginalTitlesPatch = patch(
    name = "Restore original titles",
    description = "Adds options to show original-language release names (song, artist, album) and to restore original video titles for the currently playing track instead of auto-translated ones.",
) {
    dependsOn(
        sharedExtensionPatch,
        settingsPatch,
        addResourcesPatch,
        musicVideoInformationPatch,
        internalResponsePatch,
        mediaSessionHookPatch,
        versionCheckPatch,
    )

    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    execute {
        PreferenceScreen.GENERAL.addPreferences(
            SwitchPreference("morphe_music_restore_original_release_names", summary = true),
            SwitchPreference("morphe_music_restore_original_titles", summary = true),
        )

        addSetMetadataTransformHook(
            "$MANAGER_CLASS->transformMetadata(" +
                    "Landroid/media/session/MediaSession;Landroid/media/MediaMetadata;" +
                    ")Landroid/media/MediaMetadata;"
        )
        addSetPlaybackStateHook(
            "$MANAGER_CLASS->onSetPlaybackState(Landroid/media/session/PlaybackState;)V"
        )

        // Watch the main player title and artist views so the rewrite also appears in the UI.
        val playerLayouts = mutableListOf("res/layout/watch_while_layout.xml")
        if (is_9_39_or_greater) {
            playerLayouts += "res/layout/watch_while_layout_player.xml"
        }
        playerLayouts.forEach { playerLayout ->
            resourceXml(playerLayout).use { layout ->
                val container = layout.elementByAttributeOrNull(
                    "android:id",
                    "@id/title_and_artist_container"
                ) ?: layout.elementByAttribute("android:id", "@id/current_song_view")
                var artistRow = layout.elementByAttribute("android:id", "@id/artist")
                while (artistRow.parent != container) artistRow = artistRow.parent!!
                container.insertChild(artistRow.index + 1, ORIGINAL_TITLES_VIEW_TAG) {
                    setAttribute("android:layout_width", "0dp")
                    setAttribute("android:layout_height", "0dp")
                    setAttribute("android:visibility", "gone")
                }
            }
        }

        // Capture the miniplayer title and subtitle when its view is created.
        MiniPlayerConstructorFingerprint.let {
            val findViewByIdIndex = it.instructionMatches[1].index
            val parentViewRegister = it.method
                .getInstruction<FiveRegisterInstruction>(findViewByIdIndex).registerC
            it.method.addInstruction(
                it.instructionMatches.first().index,
                "invoke-static { v$parentViewRegister }, " +
                        "$ORIGINAL_UI_CLASS->onMiniplayerViewCreated(Landroid/view/View;)V"
            )
        }
    }
}
