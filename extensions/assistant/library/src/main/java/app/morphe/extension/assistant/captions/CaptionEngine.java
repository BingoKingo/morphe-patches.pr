/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/6988
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.assistant.captions;

import android.os.ParcelFileDescriptor;

import java.util.List;

/**
 * Speech recognizer that makes captions. All methods must be called on the main thread,
 * and all callbacks run on it. After {@link #close()} no callback is called.
 */
public interface CaptionEngine {

    enum Availability {
        UNAVAILABLE,
        NEEDS_DOWNLOAD,
        DOWNLOADING,
        READY
    }

    interface StatusCallback {
        void onStatus(Availability availability);
    }

    interface DownloadCallback {
        void onComplete();

        void onError();
    }

    interface Listener {
        void onPartial(String text);

        void onFinal(String text);

        /**
         * Final text with per-word start offsets when the engine provides them. The default
         * delegates to {@link #onFinal(String)}; engines with word timing override it.
         */
        default void onFinalWords(String text, List<CaptionWord> words) {
            onFinal(text);
        }

        void onDone();

        /**
         * @param noSpeech If the engine stopped only because it did not hear any speech.
         */
        void onError(boolean noSpeech);
    }

    void checkStatus(String language, StatusCallback callback);

    void download(String language, DownloadCallback callback);

    /**
     * Stops the previous run, and recognizes the sound of a pipe until it ends.
     *
     * @param audioReadFd Closed by the engine.
     */
    void start(ParcelFileDescriptor audioReadFd, String language, Listener listener);

    /**
     * Stops without calling the listener again.
     */
    void stop();

    void close();
}
