/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/5451
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.ui;

import android.graphics.Color;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.theme.ThemeUtils;

/** Resolves the selected text colour slot into an opaque ARGB colour. */
final class LyricsTextColor {

    static final int DEFAULT_SLOT = 0;
    static final int AUTO_SLOT = 1;
    /** First preset slot, plain white like the default. */
    static final int WHITE_PRESET_SLOT = 2;

    private LyricsTextColor() {
    }

    /** Slot 0: plain white, the default and the reset target. */
    static int defaultWhite() {
        return 0xFFFFFFFF;
    }

    /** Slot 1: the album-sampled colour; live text follows the current track's palette. */
    static int auto() {
        if (!LyricsPaletteCache.hasExtractedPalette()) {
            return readableFallback();
        }
        return 0xFF000000 | LyricsPaletteCache.albumPalette().secondaryTextColor();
    }

    private static int readableFallback() {
        final int foreground = ThemeUtils.getAppForegroundColor();
        final int r = Color.red(foreground);
        final int g = Color.green(foreground);
        final int b = Color.blue(foreground);
        final int accent = Color.rgb(
                Math.min(0xC0, Math.max(0x40, (r + 0x30) & 0xFF)),
                Math.min(0xC0, Math.max(0x40, (g + 0x30) & 0xFF)),
                Math.min(0xC0, Math.max(0x40, (b + 0x30) & 0xFF)));
        return 0xFF000000 | accent;
    }

    static int resolve(int slot, @Nullable String customColor) {
        if (slot == DEFAULT_SLOT) {
            return defaultWhite();
        }
        if (slot == AUTO_SLOT) {
            return auto();
        }
        if (slot > AUTO_SLOT) {
            return LyricsShareCardRenderer.textColorPreset(slot);
        }
        if (customColor != null) {
            try {
                return Color.parseColor(customColor) | 0xFF000000;
            } catch (IllegalArgumentException ex) {
                Logger.printDebug(() -> "Invalid custom text color: " + customColor, ex);
            }
        }
        return defaultWhite();
    }
}
