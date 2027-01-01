/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;

/** Invisible marker view added to the player layout to watch its title and artist texts. */
@SuppressLint("AppCompatCustomView")
public final class OriginalTitlesView extends TextView {

    private static final int TITLE_ID = ResourceUtils.getIdentifier(ResourceType.ID, "title");
    private static final int ARTIST_ID = ResourceUtils.getIdentifier(ResourceType.ID, "artist");

    public OriginalTitlesView(Context context) {
        super(context);
        setVisibility(GONE);
    }

    public OriginalTitlesView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setVisibility(GONE);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        try {
            OriginalTitlesUi.addPlayerView(this);
            View parent = (View) getParent();
            TextView title = parent.findViewById(TITLE_ID);
            TextView artist = parent.findViewById(ARTIST_ID);
            OriginalTitlesUi.onPlayerViewAttached(title, artist);
        } catch (Exception ex) {
            Logger.printException(() -> "OriginalTitlesView attach failure", ex);
        }
    }
}
