/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/6988
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.assistant;

import android.content.Context;
import android.os.ParcelFileDescriptor;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import app.morphe.extension.assistant.captions.CaptionEngine;
import app.morphe.extension.assistant.captions.CaptionEngines;
import app.morphe.extension.assistant.captions.CaptionWord;
import app.morphe.extension.shared.Logger;

/**
 * Public bridge that lets the lyrics extension transcribe a whole track with the Gemini Nano
 * speech recognizer. It deliberately exposes only ML Kit-free types and blocking calls, so
 * callers cannot disturb the captions lifecycle.
 *
 * <p>Every method must be called off the main thread: ML Kit blocks while it connects to
 * AICore. All failures degrade to {@link CaptionEngine.Availability#UNAVAILABLE} / null / false
 * instead of throwing, matching how the lyrics generative bridge reports an absent Nano.
 */
public final class LyricsSpeechBridge {

    /** One finalized recognition segment: its text plus per-word start offsets when available. */
    public static final class Segment {
        public final String text;
        public final List<CaptionWord> words;

        public Segment(String text, List<CaptionWord> words) {
            this.text = text == null ? "" : text;
            this.words = words == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(words));
        }
    }

    private static final long STATUS_TIMEOUT_MS = 15_000L;
    private static final long DOWNLOAD_TIMEOUT_MS = 15 * 60_000L;

    private LyricsSpeechBridge() {
    }

    /** @return A stable model name for logs, credits and cache keys. */
    public static String modelName() {
        return "mlkit-gemini-nano-speech";
    }

    /**
     * @return Availability of the speech model for the locale, blocking off the main thread.
     *         {@code UNAVAILABLE} covers no AICore / no Play Services (e.g. MicroG builds).
     */
    public static CaptionEngine.Availability checkStatusBlocking(Context context, String locale) {
        CaptionEngine engine = null;
        try {
            engine = CaptionEngines.createNanoEngine(context.getApplicationContext());
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<CaptionEngine.Availability> result = new AtomicReference<>();
            CaptionEngine captured = engine;
            captured.checkStatus(locale, availability -> {
                result.set(availability);
                latch.countDown();
            });
            if (!latch.await(STATUS_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return CaptionEngine.Availability.UNAVAILABLE;
            }
            CaptionEngine.Availability availability = result.get();
            return availability != null ? availability : CaptionEngine.Availability.UNAVAILABLE;
        } catch (Throwable ex) {
            Logger.printDebug(() -> "LyricsSpeechBridge checkStatus unavailable: " + ex);
            return CaptionEngine.Availability.UNAVAILABLE;
        } finally {
            closeQuietly(engine);
        }
    }

    /** Downloads the speech model for the locale (blocking; off the main thread only). */
    public static boolean downloadBlocking(Context context, String locale) {
        CaptionEngine engine = null;
        try {
            engine = CaptionEngines.createNanoEngine(context.getApplicationContext());
            CountDownLatch latch = new CountDownLatch(1);
            AtomicBoolean completed = new AtomicBoolean(false);
            CaptionEngine captured = engine;
            captured.download(locale, new CaptionEngine.DownloadCallback() {
                @Override
                public void onComplete() {
                    completed.set(true);
                    latch.countDown();
                }

                @Override
                public void onError() {
                    latch.countDown();
                }
            });
            return latch.await(DOWNLOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS) && completed.get();
        } catch (Throwable ex) {
            Logger.printDebug(() -> "LyricsSpeechBridge download failed: " + ex);
            return false;
        } finally {
            closeQuietly(engine);
        }
    }

    /**
     * Transcribes one whole track from 16 kHz mono 16-bit PCM bytes, written to the recognizer
     * faster than real time. Word timestamps are offsets from the start of the PCM.
     *
     * @return Finalized segments in order, or null when recognition failed or was canceled.
     */
    @Nullable
    public static List<Segment> transcribeBlocking(Context context, String locale,
                                                   byte[] pcm16le,
                                                   @Nullable BooleanSupplier isCancelled) {
        CaptionEngine engine = null;
        ParcelFileDescriptor[] pipe = null;
        Thread writer = null;
        try {
            engine = CaptionEngines.createNanoEngine(context.getApplicationContext());
            pipe = ParcelFileDescriptor.createPipe();
            ParcelFileDescriptor readFd = pipe[0];
            ParcelFileDescriptor writeFd = pipe[1];
            List<Segment> segments = Collections.synchronizedList(new ArrayList<>());
            AtomicBoolean failed = new AtomicBoolean(false);
            CountDownLatch done = new CountDownLatch(1);
            BooleanSupplier cancelled = isCancelled != null ? isCancelled : () -> false;
            CaptionEngine captured = engine;
            Thread writerThread = new Thread(() -> {
                try (OutputStream out =
                             new ParcelFileDescriptor.AutoCloseOutputStream(writeFd)) {
                    out.write(pcm16le);
                    out.flush();
                } catch (IOException ex) {
                    Logger.printDebug(() -> "LyricsSpeechBridge pipe write failed: " + ex);
                }
            }, "lyrics-speech-write");
            writer = writerThread;
            captured.start(readFd, locale, new CaptionEngine.Listener() {
                @Override
                public void onPartial(String text) {
                }

                @Override
                public void onFinal(String text) {
                    if (text != null && !text.trim().isEmpty()) {
                        segments.add(new Segment(text, Collections.emptyList()));
                    }
                }

                @Override
                public void onFinalWords(String text, List<CaptionWord> words) {
                    String segmentText = text != null && !text.trim().isEmpty()
                            ? text : joinWords(words);
                    if (!segmentText.trim().isEmpty()) {
                        segments.add(new Segment(segmentText, words));
                    }
                }

                @Override
                public void onDone() {
                    done.countDown();
                }

                @Override
                public void onError(boolean noSpeech) {
                    failed.set(true);
                    done.countDown();
                }
            });
            writerThread.start();
            while (true) {
                if (done.await(500, TimeUnit.MILLISECONDS)) {
                    break;
                }
                if (cancelled.getAsBoolean()) {
                    captured.stop();
                    return null;
                }
            }
            if (failed.get()) {
                return null;
            }
            synchronized (segments) {
                return new ArrayList<>(segments);
            }
        } catch (Throwable ex) {
            Logger.printDebug(() -> "LyricsSpeechBridge transcribe failed: " + ex);
            return null;
        } finally {
            if (writer != null) {
                try {
                    writer.join(2000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            closeQuietly(engine);
            // The engine closes the read end; close the write end if the writer never ran.
            if (pipe != null) {
                try {
                    pipe[1].close();
                } catch (Throwable ignored) {
                    // Already closed by the writer thread.
                }
            }
        }
    }

    private static String joinWords(List<CaptionWord> words) {
        if (words == null || words.isEmpty()) {
            return "";
        }
        StringBuilder joined = new StringBuilder();
        for (CaptionWord word : words) {
            String text = word.getText() == null ? "" : word.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (joined.length() > 0 && needsSpace(joined.charAt(joined.length() - 1),
                    text.charAt(0))) {
                joined.append(' ');
            }
            joined.append(text);
        }
        return joined.toString();
    }

    private static boolean needsSpace(char previous, char next) {
        return (Character.isLetterOrDigit(previous) && Character.isLetterOrDigit(next))
                && (previous < 128 && next < 128);
    }

    private static void closeQuietly(@Nullable CaptionEngine engine) {
        if (engine != null) {
            try {
                engine.close();
            } catch (Throwable ex) {
                Logger.printDebug(() -> "LyricsSpeechBridge close failed: " + ex);
            }
        }
    }
}
