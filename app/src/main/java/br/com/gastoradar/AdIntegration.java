package br.com.gastoradar;

import android.app.Activity;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.view.ViewGroup;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.MobileAds;

/** Optional banner-provider seam. No ad is rendered until a real provider is installed. */
final class AdIntegration {
    interface Provider { void placeBanner(Activity activity, ViewGroup host); }
    static final String TEST_BANNER_UNIT_ID = "ca-app-pub-3940256099942544/9214589741";
    private static volatile Provider provider;
    private static boolean initializationStarted;
    private AdIntegration() {}

    static void installProvider(Provider value) { provider = value; }
    static boolean isConfigured() { return provider != null; }
    /** Configures only Google's test creative. It makes no request until a Free slot is explicitly mounted. */
    static void installDevelopmentProvider() {
        installProvider((activity, host) -> {
            AdView banner = new AdView(activity);
            int widthDp = Math.max(1, (int)(activity.getResources().getDisplayMetrics().widthPixels / activity.getResources().getDisplayMetrics().density) - 32);
            banner.setAdUnitId(TEST_BANNER_UNIT_ID);
            banner.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp));
            host.removeAllViews();
            host.addView(banner, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            synchronized (AdIntegration.class) {
                if (!initializationStarted) {
                    initializationStarted = true;
                    MobileAds.initialize(activity, status -> banner.loadAd(new AdRequest.Builder().build()));
                    return;
                }
            }
            banner.loadAd(new AdRequest.Builder().build());
        });
    }
    static void placeFreeBanner(Activity activity, ViewGroup host, boolean pro) {
        Provider current = provider;
        if (pro || current == null) return;
        current.placeBanner(activity, host);
    }
}
