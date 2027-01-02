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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import app.morphe.extension.assistant.captions.CaptionEngine;
import app.morphe.extension.music.patches.lyrics.derive.MlKitTranscription;
import app.morphe.extension.music.patches.lyrics.derive.QuickLRCClient;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.ui.ChoiceGroup;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.utils.ActivityUtils;
import app.morphe.extension.transcribe.SharedOnnxRuntime;
import app.morphe.extension.transcribe.TranscribeModelManager;
import app.morphe.extension.transcribe.TranscribeModelPack;
import app.morphe.extension.transcribe.TranscriptionLanguage;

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

        final boolean runtimeInstalled = SharedOnnxRuntime.isRuntimeInstalled(context);
        final boolean busy = SharedOnnxRuntime.isDownloading()
                || TranscribeModelManager.isDownloading();

        TextView header = CustomDialog.createSecondaryText(context,
                String.format(Locale.getDefault(), str("morphe_music_lyrics_models_summary"),
                        SharedOnnxRuntime.formatSize(context,
                                SharedOnnxRuntime.getDownloadSizeBytes())), 13);
        header.setPadding(Dim.dp16, 0, Dim.dp16, Dim.dp8);
        rows.addView(header);

        addSectionTitle(context, rows, "morphe_music_lyrics_models_section_features");
        // Word alignment and singer identification have no switches of their own: each
        // runs whenever its packs are downloaded, and degrades to line-level lyrics
        // (with a notice) when they are not.
        rows.addView(createSwitchRow(context,
                str("morphe_music_lyrics_local_transcribe_title"),
                Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get(),
                Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED::save));

        addSectionTitle(context, rows, "morphe_music_lyrics_models_section_required");
        addRuntimeRow(context, rows, busy, runtimeInstalled);
        for (TranscribeModelPack pack : TranscribeModelPack.ALL) {
            if (pack.getKind() == TranscribeModelPack.Kind.VAD) {
                addPackRow(context, rows, pack, busy, runtimeInstalled);
            }
        }
        addMlKitRow(context, rows, busy);

        addSectionTitle(context, rows, "morphe_music_lyrics_models_section_separation");
        addSeparationSection(context, rows, busy, runtimeInstalled);

        addSectionTitle(context, rows, "morphe_music_lyrics_models_section_asr");
        addAsrSection(context, rows, busy, runtimeInstalled);

        addSectionTitle(context, rows, "morphe_music_lyrics_models_section_alignment");
        List<TranscribeModelPack> aligners =
                new ArrayList<>(TranscribeModelPack.getAlignmentPacks());
        aligners.sort(Comparator.comparing(pack -> TranscriptionLanguage
                .fromCode(pack.getLanguageCode()).getDisplayName()));
        for (TranscribeModelPack pack : aligners) {
            addPackRow(context, rows, pack, busy, runtimeInstalled);
        }

        addSectionTitle(context, rows, "morphe_music_lyrics_models_section_extensions");
        for (TranscribeModelPack pack : TranscribeModelPack.ALL) {
            if (pack.getKind() == TranscribeModelPack.Kind.SPEAKER_SEGMENTATION
                    || pack.getKind() == TranscribeModelPack.Kind.SPEAKER_EMBEDDING) {
                addPackRow(context, rows, pack, busy, runtimeInstalled);
            }
        }
    }

    private static void addSectionTitle(Context context, LinearLayout rows, String key) {
        TextView title = CustomDialog.createSectionTitle(context, str(key));
        title.setPadding(Dim.dp16, title.getPaddingTop(), Dim.dp16,
                title.getPaddingBottom());
        rows.addView(title);
    }

    private static void addRuntimeRow(Context context, LinearLayout rows, boolean busy,
                                      boolean runtimeInstalled) {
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
    }

    /** One downloadable pack row: cancel while downloading, delete when installed, download otherwise. */
    private static void addPackRow(Context context, LinearLayout rows, TranscribeModelPack pack,
                                   boolean busy, boolean runtimeInstalled) {
        final boolean installed = TranscribeModelManager.isPackInstalled(context, pack);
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
            addRow(context, rows, labelFor(pack),
                    str("morphe_music_lyrics_model_state_installed"),
                    str("morphe_settings_delete"), !busy,
                    v -> Utils.runOnBackgroundThread(() -> {
                        TranscribeModelManager.deletePack(context, pack);
                        refresh(context);
                    }));
        } else {
            String subtitle = !runtimeInstalled
                    ? str("morphe_music_lyrics_model_runtime_required")
                    : sizeText;
            addRow(context, rows, labelFor(pack), subtitle,
                    str("morphe_settings_assistant_model_download_confirm"),
                    runtimeInstalled && !busy,
                    v -> startPackDownload(context, pack, null));
        }
    }

    /**
     * The ML Kit speech fallback: offered only as the last route, so its row mirrors the
     * runtime row (check/download) rather than the selectable pack rows. On devices without
     * AICore/Play Services (including MicroG builds) it reports unavailable and stays inert.
     */
    private static void addMlKitRow(Context context, LinearLayout rows, boolean busy) {
        String locale = MlKitTranscription.deviceLocale();
        if (locale == null) {
            return;
        }
        MlKitTranscription.refreshAvailabilityAsync(context, locale);
        String label = str("morphe_music_lyrics_model_mlkit_speech");
        String downloadLabel = str("morphe_settings_assistant_model_download_confirm");
        if (MlKitTranscription.isDownloading()) {
            addRow(context, rows, label,
                    str("morphe_music_lyrics_model_mlkit_downloading"), downloadLabel, false,
                    v -> { });
            return;
        }
        CaptionEngine.Availability status = MlKitTranscription.cachedStatus(locale);
        if (status == CaptionEngine.Availability.READY) {
            addRow(context, rows, label, str("morphe_music_lyrics_model_state_installed"),
                    str("morphe_music_lyrics_model_selected"), false, v -> { });
        } else if (status == CaptionEngine.Availability.NEEDS_DOWNLOAD) {
            addRow(context, rows, label, str("morphe_music_lyrics_model_mlkit_not_downloaded"),
                    downloadLabel, !busy,
                    v -> MlKitTranscription.downloadAsync(context, locale,
                            () -> refresh(context)));
        } else if (status == CaptionEngine.Availability.DOWNLOADING) {
            addRow(context, rows, label,
                    str("morphe_music_lyrics_model_mlkit_downloading"), downloadLabel, false,
                    v -> { });
        } else if (status == CaptionEngine.Availability.UNAVAILABLE) {
            addRow(context, rows, label, str("morphe_music_lyrics_model_mlkit_unavailable"),
                    downloadLabel, false, v -> { });
        } else {
            addRow(context, rows, label, str("morphe_music_lyrics_model_mlkit_checking"),
                    downloadLabel, false, v -> { });
        }
    }

    private static void addAsrSection(Context context, LinearLayout rows, boolean busy,
                                      boolean runtimeInstalled) {
        TranscribeModelPack selectedAsr = TranscribeModelManager.getSelectedAsrPack();
        addAsrGroup(context, rows, TranscribeModelPack.getMultilingualAsrPacks(),
                runtimeInstalled);
        TextView perLanguage = CustomDialog.createSecondaryText(context,
                str("morphe_music_lyrics_models_section_per_language_asr"), 13);
        perLanguage.setPadding(Dim.dp16, Dim.dp8, Dim.dp16, Dim.dp4);
        rows.addView(perLanguage);
        addAsrGroup(context, rows, TranscribeModelPack.getTinyAsrPacks(),
                runtimeInstalled);
        addAsrActionRows(context, rows, selectedAsr, busy, runtimeInstalled);
    }

    private static void addAsrGroup(Context context, LinearLayout rows,
                                    java.util.List<TranscribeModelPack> packs,
                                    boolean runtimeInstalled) {
        TranscribeModelPack selectedAsr = TranscribeModelManager.getSelectedAsrPack();
        ChoiceGroup<TranscribeModelPack> group = ChoiceGroup.list(context,
                pack -> onAsrPicked(context, pack));
        group.setOptions(packs,
                pack -> labelFor(pack) + (pack.isBeta() ? " · Beta" : ""));
        group.setChecked(packs.contains(selectedAsr) ? selectedAsr : null);
        for (TranscribeModelPack pack : packs) {
            group.setSummary(pack, asrSummary(context, pack, runtimeInstalled));
        }
        rows.addView(group.getView());
    }

    /**
     * The selected pack's own action (download/delete), a cancel row for whichever pack is
     * actually downloading, and a delete row for every other installed pack so the choice
     * list never strands a several-hundred-MB download the user wants gone.
     */
    private static void addAsrActionRows(Context context, LinearLayout rows,
                                         TranscribeModelPack selectedAsr, boolean busy,
                                         boolean runtimeInstalled) {
        TranscribeModelPack downloading = TranscribeModelManager.getDownloadingPack();
        if (downloading != null) {
            addRow(context, rows, labelFor(downloading), packStatus(),
                    str("morphe_settings_assistant_model_cancel"), true,
                    v -> {
                        TranscribeModelManager.cancelDownload();
                        refresh(context);
                    });
        } else {
            addAsrActionRow(context, rows, selectedAsr, busy, runtimeInstalled);
        }
        for (TranscribeModelPack pack : TranscribeModelPack.getAsrPacks()) {
            if (pack.equals(selectedAsr) || pack == downloading
                    || !TranscribeModelManager.isPackInstalled(context, pack)) {
                continue;
            }
            boolean supported = TranscribeModelManager.isAsrPackSupported(context, pack);
            addRow(context, rows, labelFor(pack),
                    supported ? str("morphe_music_lyrics_model_state_installed")
                            : str("morphe_music_lyrics_model_unsupported"),
                    str("morphe_settings_delete"), !busy,
                    v -> Utils.runOnBackgroundThread(() -> {
                        TranscribeModelManager.deletePack(context, pack);
                        refresh(context);
                    }));
        }
    }

    private static String asrSummary(Context context, TranscribeModelPack pack,
                                     boolean runtimeInstalled) {
        if (TranscribeModelManager.getDownloadingPack() == pack) {
            return packStatus();
        }
        boolean installed = TranscribeModelManager.isPackInstalled(context, pack);
        boolean supported = TranscribeModelManager.isAsrPackSupported(context, pack);
        if (installed) {
            if (pack.equals(TranscribeModelManager.getSelectedAsrPack())) {
                return str("morphe_music_lyrics_model_selected");
            }
            return supported
                    ? str("morphe_music_lyrics_model_state_installed")
                    : str("morphe_music_lyrics_model_unsupported");
        }
        if (!runtimeInstalled) {
            return str("morphe_music_lyrics_model_runtime_required");
        }
        if (!supported) {
            return str("morphe_music_lyrics_model_unsupported");
        }
        return SharedOnnxRuntime.formatSize(context, pack.getTotalDownloadSizeBytes());
    }

    private static void addAsrActionRow(Context context, LinearLayout rows,
                                        TranscribeModelPack pack, boolean busy,
                                        boolean runtimeInstalled) {
        final boolean installed = TranscribeModelManager.isPackInstalled(context, pack);
        final boolean supported = TranscribeModelManager.isAsrPackSupported(context, pack);
        final String sizeText = SharedOnnxRuntime.formatSize(context,
                pack.getTotalDownloadSizeBytes());
        final boolean active = TranscribeModelManager.getDownloadingPack() == pack;

        if (active) {
            addRow(context, rows, labelFor(pack), packStatus(),
                    str("morphe_settings_assistant_model_cancel"), true,
                    v -> {
                        TranscribeModelManager.cancelDownload();
                        refresh(context);
                    });
        } else if (installed) {
            addRow(context, rows, labelFor(pack),
                    supported ? str("morphe_music_lyrics_model_selected")
                            : str("morphe_music_lyrics_model_unsupported"),
                    str("morphe_settings_delete"), !busy,
                    v -> Utils.runOnBackgroundThread(() -> {
                        TranscribeModelManager.deletePack(context, pack);
                        refresh(context);
                    }));
        } else {
            String subtitle = !runtimeInstalled
                    ? str("morphe_music_lyrics_model_runtime_required")
                    : !supported
                      ? str("morphe_music_lyrics_model_unsupported")
                      : sizeText;
            addRow(context, rows, labelFor(pack), subtitle,
                    str("morphe_settings_assistant_model_download_confirm"),
                    runtimeInstalled && supported && !busy,
                    v -> startPackDownload(context, pack,
                            () -> TranscribeModelManager.selectAsrPack(pack)));
        }
    }

    private static void onAsrPicked(Context context, TranscribeModelPack pack) {
        if (TranscribeModelManager.isDownloading() || SharedOnnxRuntime.isDownloading()) {
            refresh(context);
            return;
        }
        if (!TranscribeModelManager.isAsrPackSupported(context, pack)) {
            Utils.showToastShort(str(SharedOnnxRuntime.isRuntimeInstalled(context)
                    ? "morphe_music_lyrics_model_unsupported"
                    : "morphe_music_lyrics_model_runtime_required"));
            refresh(context);
            return;
        }
        if (TranscribeModelManager.isPackInstalled(context, pack)) {
            TranscribeModelManager.selectAsrPack(pack);
            refresh(context);
        } else {
            startPackDownload(context, pack,
                    () -> TranscribeModelManager.selectAsrPack(pack));
        }
    }

    private static void addSeparationSection(Context context, LinearLayout rows, boolean busy,
                                             boolean runtimeInstalled) {
        TranscribeModelPack selected = TranscribeModelManager.getSelectedSeparationPack();
        ChoiceGroup<TranscribeModelPack> group = ChoiceGroup.list(context,
                pack -> onSeparationPicked(context, pack));
        group.setOptions(TranscribeModelPack.getSeparationPacks(),
                pack -> labelFor(pack) + (pack.isBeta() ? " · Beta" : ""));
        group.setChecked(selected);
        for (TranscribeModelPack pack : TranscribeModelPack.getSeparationPacks()) {
            group.setSummary(pack, separationSummary(context, pack, runtimeInstalled));
        }
        rows.addView(group.getView());
        addSeparationActionRows(context, rows, selected, busy, runtimeInstalled);
    }

    /**
     * The selected separation pack's own action (download/delete), a cancel row while it
     * downloads, and a delete row for every other installed separation pack.
     */
    private static void addSeparationActionRows(Context context, LinearLayout rows,
                                                TranscribeModelPack selected, boolean busy,
                                                boolean runtimeInstalled) {
        TranscribeModelPack downloading = TranscribeModelManager.getDownloadingPack();
        if (downloading != null && downloading.getKind() == TranscribeModelPack.Kind.SEPARATION) {
            addRow(context, rows, labelFor(downloading), packStatus(),
                    str("morphe_settings_assistant_model_cancel"), true,
                    v -> {
                        TranscribeModelManager.cancelDownload();
                        refresh(context);
                    });
        } else {
            addSeparationActionRow(context, rows, selected, busy, runtimeInstalled);
        }
        for (TranscribeModelPack pack : TranscribeModelPack.getSeparationPacks()) {
            if (pack.equals(selected) || pack == downloading
                    || !TranscribeModelManager.isPackInstalled(context, pack)) {
                continue;
            }
            boolean supported = TranscribeModelManager.isSeparationPackSupported(context, pack);
            addRow(context, rows, labelFor(pack),
                    supported ? str("morphe_music_lyrics_model_state_installed")
                            : str("morphe_music_lyrics_model_unsupported"),
                    str("morphe_settings_delete"), !busy,
                    v -> Utils.runOnBackgroundThread(() -> {
                        TranscribeModelManager.deletePack(context, pack);
                        refresh(context);
                    }));
        }
    }

    private static String separationSummary(Context context, TranscribeModelPack pack,
                                            boolean runtimeInstalled) {
        if (TranscribeModelManager.getDownloadingPack() == pack) {
            return packStatus();
        }
        boolean installed = TranscribeModelManager.isPackInstalled(context, pack);
        boolean supported = TranscribeModelManager.isSeparationPackSupported(context, pack);
        if (installed) {
            if (pack.equals(TranscribeModelManager.getSelectedSeparationPack())) {
                return str("morphe_music_lyrics_model_selected");
            }
            return supported
                    ? str("morphe_music_lyrics_model_state_installed")
                    : str("morphe_music_lyrics_model_unsupported");
        }
        if (!runtimeInstalled) {
            return str("morphe_music_lyrics_model_runtime_required");
        }
        if (!supported) {
            return str("morphe_music_lyrics_model_unsupported");
        }
        return SharedOnnxRuntime.formatSize(context, pack.getTotalDownloadSizeBytes());
    }

    private static void addSeparationActionRow(Context context, LinearLayout rows,
                                               TranscribeModelPack pack, boolean busy,
                                               boolean runtimeInstalled) {
        final boolean installed = TranscribeModelManager.isPackInstalled(context, pack);
        final boolean supported = TranscribeModelManager.isSeparationPackSupported(context, pack);
        final String sizeText = SharedOnnxRuntime.formatSize(context,
                pack.getTotalDownloadSizeBytes());
        final boolean active = TranscribeModelManager.getDownloadingPack() == pack;

        if (active) {
            addRow(context, rows, labelFor(pack), packStatus(),
                    str("morphe_settings_assistant_model_cancel"), true,
                    v -> {
                        TranscribeModelManager.cancelDownload();
                        refresh(context);
                    });
        } else if (installed) {
            addRow(context, rows, labelFor(pack),
                    supported ? str("morphe_music_lyrics_model_selected")
                            : str("morphe_music_lyrics_model_unsupported"),
                    str("morphe_settings_delete"), !busy,
                    v -> Utils.runOnBackgroundThread(() -> {
                        TranscribeModelManager.deletePack(context, pack);
                        refresh(context);
                    }));
        } else {
            String subtitle = !runtimeInstalled
                    ? str("morphe_music_lyrics_model_runtime_required")
                    : !supported
                      ? str("morphe_music_lyrics_model_unsupported")
                      : sizeText;
            addRow(context, rows, labelFor(pack), subtitle,
                    str("morphe_settings_assistant_model_download_confirm"),
                    runtimeInstalled && supported && !busy,
                    v -> startPackDownload(context, pack,
                            () -> TranscribeModelManager.selectSeparationPack(pack)));
        }
    }

    private static void onSeparationPicked(Context context, TranscribeModelPack pack) {
        if (TranscribeModelManager.isDownloading() || SharedOnnxRuntime.isDownloading()) {
            refresh(context);
            return;
        }
        if (!TranscribeModelManager.isSeparationPackSupported(context, pack)) {
            Utils.showToastShort(str(SharedOnnxRuntime.isRuntimeInstalled(context)
                    ? "morphe_music_lyrics_model_unsupported"
                    : "morphe_music_lyrics_model_runtime_required"));
            refresh(context);
            return;
        }
        if (TranscribeModelManager.isPackInstalled(context, pack)) {
            TranscribeModelManager.selectSeparationPack(pack);
            refresh(context);
        } else {
            startPackDownload(context, pack,
                    () -> TranscribeModelManager.selectSeparationPack(pack));
        }
    }

    private static void startPackDownload(Context context, TranscribeModelPack pack,
                                          @Nullable Runnable onCompletedExtra) {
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
                        if (onCompletedExtra != null) {
                            onCompletedExtra.run();
                        }
                    }

                    @Override
                    public void onFailed(@Nullable String message) {
                        showFailure(context, message);
                    }

                    @Override
                    public void onPaused() {
                        Utils.showToastShort(str("morphe_music_lyrics_model_paused"));
                        refresh(context);
                    }
                });
        refresh(context);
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
        if (pack == TranscribeModelPack.UVR_MDX_NET_INST_HQ_4) {
            return str("morphe_music_lyrics_model_uvr_inst_hq_4");
        }
        if (pack == TranscribeModelPack.KIM_INST_UVR) {
            return str("morphe_music_lyrics_model_kim_inst");
        }
        if (pack == TranscribeModelPack.QWEN3_ASR_0_6B_INT8) {
            return str("morphe_music_lyrics_model_qwen3");
        }
        if (pack.getKind() == TranscribeModelPack.Kind.ALIGNMENT) {
            // The section already says these align words; the row only names the language.
            return TranscriptionLanguage.fromCode(pack.getLanguageCode()).getDisplayName();
        }
        if (pack == TranscribeModelPack.WHISPER_LARGE_V3_TURBO) {
            return str("morphe_music_lyrics_model_whisper_turbo");
        }
        if (pack == TranscribeModelPack.SENSE_VOICE_INT8) {
            return str("morphe_music_lyrics_model_sense_voice");
        }
        if (pack == TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8) {
            return str("morphe_music_lyrics_model_parakeet_v3");
        }
        if (pack == TranscribeModelPack.GIGAAM_MULTILINGUAL_V2) {
            return str("morphe_music_lyrics_model_gigaam_ml");
        }
        if (TranscribeModelPack.getTinyAsrPacks().contains(pack)) {
            String language = pack.getLanguageCodes().isEmpty() ? ""
                    : TranscriptionLanguage.fromCode(pack.getLanguageCodes().get(0))
                            .getDisplayName();
            String script = pack.getId().contains("zh-hant") ? "-Hant"
                    : pack.getId().contains("zh-hans") ? "-Hans" : "";
            return str("morphe_music_lyrics_model_tiny_asr") + " (" + language + script + ")";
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
