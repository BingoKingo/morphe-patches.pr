/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.settings.preference;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.content.Context;
import android.preference.Preference;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.function.Consumer;

import app.morphe.extension.music.patches.lyrics.derive.QuickLRCClient;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.utils.ActivityUtils;
import app.morphe.extension.transcribe.SharedOnnxRuntime;
import app.morphe.extension.transcribe.TranscribeModelManager;
import app.morphe.extension.transcribe.TranscribeModelPack;

/** Secondary dialog for the on-device transcription fallback and its models. */
@SuppressWarnings("deprecation")
public final class LocalTranscribeModelsPreference extends Preference {

    @Nullable
    private static LinearLayout activeContent;

    public LocalTranscribeModelsPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onClick() {
        showModelsDialog(getContext());
    }

    /** Opens the fallback configuration dialog. */
    public static void showModelsDialog(Context context) {
        if (!(context instanceof Activity activity) || !ActivityUtils.isActive(activity)
                || activeContent != null) {
            return;
        }
        // On-device transcription is part of the QuickLRC feature: without that switch (and
        // key) on, its switches and model downloads mean nothing.
        if (!QuickLRCClient.isConfigured()) {
            Utils.showToastShort(str("morphe_music_lyrics_local_requires_quicklrc"));
            return;
        }
        final Context appContext = activity.getApplicationContext();
        LinearLayout content = new LinearLayout(appContext);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, Dim.dp8, 0, Dim.dp8);
        activeContent = content;
        rebuildRows(appContext);

        CustomDialog built = new CustomDialog.Builder(activity)
                .setTitle(str("morphe_music_lyrics_models_title"))
                .setOkButton()
                .build();
        built.getDialog().setOnDismissListener(dialog -> {
            if (activeContent == content) {
                activeContent = null;
            }
        });
        built.addScrollableContent(content);
        try {
            built.show();
        } catch (WindowManager.BadTokenException ex) {
            activeContent = null;
            Logger.printDebug(() -> "Transcription models dialog could not be shown", ex);
        }
    }

    private static void rebuildRows(Context context) {
        LinearLayout rows = activeContent;
        if (rows == null) {
            return;
        }
        rows.removeAllViews();
        rows.addView(createSwitchRow(context,
                str("morphe_music_lyrics_local_transcribe_title"),
                Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get(),
                Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED::save));
        Switch wordLevelSwitch = createSwitchRow(context,
                str("morphe_music_lyrics_local_word_level_title"),
                Settings.LYRICS_LOCAL_WORD_LEVEL_ENABLED.get(),
                Settings.LYRICS_LOCAL_WORD_LEVEL_ENABLED::save);
        // Word timestamps are a property of the local run, so without local transcription
        // the switch has nothing to act on.
        wordLevelSwitch.setEnabled(Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get());
        rows.addView(wordLevelSwitch);
        Switch diarizationSwitch = createSwitchRow(context,
                str("morphe_music_lyrics_diarization_title"),
                Settings.LYRICS_DIARIZATION_ENABLED.get(),
                Settings.LYRICS_DIARIZATION_ENABLED::save);
        diarizationSwitch.setEnabled(Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get());
        rows.addView(diarizationSwitch);

        final boolean runtimeInstalled = SharedOnnxRuntime.isRuntimeInstalled(context);
        final boolean busy = SharedOnnxRuntime.isDownloading()
                || TranscribeModelManager.isDownloading();

        TextView header = CustomDialog.createSecondaryText(context,
                String.format(Locale.getDefault(), str("morphe_music_lyrics_models_summary"),
                        SharedOnnxRuntime.formatSize(context,
                                SharedOnnxRuntime.getDownloadSizeBytes())), 13);
        header.setPadding(Dim.dp16, 0, Dim.dp16, Dim.dp8);
        rows.addView(header);

        final String runtimeSize = SharedOnnxRuntime.formatSize(context,
                SharedOnnxRuntime.getDownloadSizeBytes());
        if (SharedOnnxRuntime.isDownloading()) {
            addRow(context, rows, str("morphe_music_lyrics_model_runtime"),
                    runtimeStatus(), str("morphe_settings_assistant_model_cancel"), true,
                    v -> {
                        SharedOnnxRuntime.cancelDownload();
                        refresh(context);
                    });
        } else if (runtimeInstalled) {
            addRow(context, rows, str("morphe_music_lyrics_model_runtime"),
                    str("morphe_music_lyrics_model_state_installed"),
                    str("morphe_settings_delete"), !busy,
                    v -> {
                        SharedOnnxRuntime.deleteRuntime(context);
                        refresh(context);
                    });
        } else {
            addRow(context, rows, str("morphe_music_lyrics_model_runtime"), runtimeSize,
                    str("morphe_settings_assistant_model_download_confirm"), !busy,
                    v -> {
                        SharedOnnxRuntime.startDownload(context, false,
                                new SharedOnnxRuntime.DownloadListener() {
                                    @Override
                                    public void onProgress(int percent) {
                                        refresh(context);
                                    }

                                    @Override
                                    public void onVerifying() {
                                        refresh(context);
                                    }

                                    @Override
                                    public void onCompleted() {
                                        refresh(context);
                                    }

                                    @Override
                                    public void onFailed(@Nullable String message) {
                                        showFailure(context, message);
                                    }

                                    @Override
                                    public void onPaused() {
                                        Utils.showToastShort(
                                                str("morphe_music_lyrics_model_paused"));
                                        refresh(context);
                                    }
                                });
                        refresh(context);
                    });
        }

        TranscribeModelPack selectedAsr = TranscribeModelManager.getSelectedAsrPack();
        for (TranscribeModelPack pack : TranscribeModelPack.ALL) {
            final boolean installed = TranscribeModelManager.isPackInstalled(context, pack);
            final boolean selectable = pack.getKind() == TranscribeModelPack.Kind.ASR;
            final boolean isSelected = pack.equals(selectedAsr);
            final boolean supported = !selectable
                    || TranscribeModelManager.isAsrPackSupported(context, pack);
            final String sizeText = SharedOnnxRuntime.formatSize(context,
                    pack.getTotalDownloadSizeBytes())
                    + (pack.isBeta() ? " · Beta" : "");
            final boolean active = TranscribeModelManager.getDownloadingPack() == pack;

            if (active) {
                addRow(context, rows, labelFor(pack), packStatus(),
                        str("morphe_settings_assistant_model_cancel"), true,
                        v -> {
                            TranscribeModelManager.cancelDownload();
                            refresh(context);
                        });
            } else if (installed) {
                String subtitle = selectable && isSelected
                        ? str("morphe_music_lyrics_model_selected")
                        : !selectable || supported
                          ? str("morphe_music_lyrics_model_state_installed")
                          : str("morphe_music_lyrics_model_unsupported");
                boolean canUse = selectable && !isSelected && supported;
                addRow(context, rows, labelFor(pack), subtitle,
                        canUse ? str("morphe_music_lyrics_model_select")
                               : str("morphe_settings_delete"),
                        !busy,
                        v -> {
                            if (canUse) {
                                TranscribeModelManager.selectAsrPack(pack);
                                refresh(context);
                            } else {
                                Utils.runOnBackgroundThread(() -> {
                                    TranscribeModelManager.deletePack(context, pack);
                                    refresh(context);
                                });
                            }
                        });
            } else {
                String subtitle = selectable && !runtimeInstalled
                        ? str("morphe_music_lyrics_model_runtime_required")
                        : !supported
                          ? str("morphe_music_lyrics_model_unsupported")
                          : sizeText;
                boolean canDownload = supported && runtimeInstalled;
                addRow(context, rows, labelFor(pack), subtitle,
                        str("morphe_settings_assistant_model_download_confirm"),
                        canDownload && !busy,
                        v -> {
                            if (!canDownload) {
                                return;
                            }
                            TranscribeModelManager.startDownload(context, pack, false,
                                    new TranscribeModelManager.DownloadListener() {
                                        @Override
                                        public void onProgress(int percent) {
                                            refresh(context);
                                        }

                                        @Override
                                        public void onVerifying() {
                                            refresh(context);
                                        }

                                        @Override
                                        public void onExtracting() {
                                            refresh(context);
                                        }

                                        @Override
                                        public void onCompleted() {
                                            refresh(context);
                                        }

                                        @Override
                                        public void onFailed(@Nullable String message) {
                                            showFailure(context, message);
                                        }

                                        @Override
                                        public void onPaused() {
                                            Utils.showToastShort(
                                                    str("morphe_music_lyrics_model_paused"));
                                            refresh(context);
                                        }
                                    });
                            refresh(context);
                        });
            }
        }
    }

    private static Switch createSwitchRow(Context context, String label, boolean checked,
                                          Consumer<Boolean> onChange) {
        Switch switchV = CustomDialog.createSwitch(context, label, checked);
        switchV.setPadding(Dim.dp16, 0, Dim.dp16, 0);
        switchV.setOnCheckedChangeListener((v, isChecked) -> onChange.accept(isChecked));
        return switchV;
    }

    private static void addRow(Context context, LinearLayout rows, String label, String subtitle,
                               String actionLabel, boolean actionEnabled,
                               View.OnClickListener action) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Dim.dp16, Dim.dp8, Dim.dp16, Dim.dp8);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(CustomDialog.createText(context, label, 15));
        texts.addView(CustomDialog.createSecondaryText(context, subtitle, 12));
        row.addView(texts);

        Button button = CustomDialog.createButton(context, actionLabel, null);
        CustomDialog.setEnabled(button, actionEnabled);
        button.setOnClickListener(action);
        row.addView(button);
        rows.addView(row);
    }

    private static String labelFor(TranscribeModelPack pack) {
        if (pack == TranscribeModelPack.SILERO_VAD) {
            return str("morphe_music_lyrics_model_vad");
        }
        if (pack == TranscribeModelPack.SPLEETER_2STEMS_FP16) {
            return str("morphe_music_lyrics_model_separation");
        }
        if (pack == TranscribeModelPack.QWEN3_ASR_0_6B_INT8) {
            return str("morphe_music_lyrics_model_qwen3");
        }
        if (pack.getKind() == TranscribeModelPack.Kind.ALIGNMENT) {
            return str("morphe_music_lyrics_model_align_" + pack.getLanguageCode());
        }
        if (pack == TranscribeModelPack.WHISPER_LARGE_V3_TURBO) {
            return str("morphe_music_lyrics_model_whisper_turbo");
        }
        if (pack == TranscribeModelPack.PYANNOTE_SEGMENTATION_3_0) {
            return str("morphe_music_lyrics_model_pyannote");
        }
        if (pack == TranscribeModelPack.SPEAKER_EMBEDDING_3DSPEAKER) {
            return str("morphe_music_lyrics_model_speaker_embedding");
        }
        return str("morphe_music_lyrics_model_cohere");
    }

    private static String runtimeStatus() {
        if (SharedOnnxRuntime.isDownloadVerifying()) {
            return str("morphe_settings_assistant_model_verifying");
        }
        return String.format(Locale.getDefault(),
                str("morphe_music_lyrics_model_state_downloading"),
                SharedOnnxRuntime.getDownloadPercent());
    }

    private static String packStatus() {
        if (TranscribeModelManager.isDownloadVerifying()) {
            return str("morphe_settings_assistant_model_verifying");
        }
        if (TranscribeModelManager.isDownloadExtracting()) {
            return str("morphe_music_lyrics_model_state_extracting");
        }
        return String.format(Locale.getDefault(),
                str("morphe_music_lyrics_model_state_downloading"),
                TranscribeModelManager.getDownloadPercent());
    }

    private static void showFailure(Context context, @Nullable String message) {
        if (message != null && !message.isEmpty()) {
            Utils.showToastShort(message);
        }
        refresh(context);
    }

    private static void refresh(Context context) {
        Utils.runOnMainThread(() -> rebuildRows(context));
    }
}
