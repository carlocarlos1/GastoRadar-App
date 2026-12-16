package br.com.gastoradar;

import android.app.Activity;
import android.view.ViewGroup;

/** Optional banner-provider seam. No ad is rendered until a real provider is installed. */
final class AdIntegration {
    interface Provider { void placeBanner(Activity activity, ViewGroup host); }
    private static volatile Provider provider;
    private AdIntegration() {}

    static void installProvider(Provider value) { provider = value; }
    static boolean isConfigured() { return provider != null; }
    static void placeFreeBanner(Activity activity, ViewGroup host, boolean pro) {
        Provider current = provider;
        if (pro || current == null) return;
        current.placeBanner(activity, host);
    }
}
