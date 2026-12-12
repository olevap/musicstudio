package it.musicmatch.mobile;

import android.app.Activity;
import android.view.View;

/** Margini per barra di stato e di navigazione (Android 15+ disegna sotto le barre). */
public final class DspUi {
    @SuppressWarnings("deprecation")
    public static void edgeToEdge(Activity a) {
        View content = a.findViewById(android.R.id.content);
        content.setBackgroundColor(0xFF0E1318);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        content.requestApplyInsets();
    }
}
