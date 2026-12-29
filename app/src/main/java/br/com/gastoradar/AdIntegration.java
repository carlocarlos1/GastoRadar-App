package br.com.gastoradar;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;

/** Test-only Google Mobile Ads integration. */
final class AdIntegration {
    interface Provider { void placeBanner(Activity activity, ViewGroup host); }

    static final String TEST_BANNER_UNIT_ID = "ca-app-pub-3940256099942544/9214589741";
    private static final String TAG = "GastoRadarAds";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArrayList<PendingBanner> WAITING = new ArrayList<>();
    private static volatile Provider provider;
    private static boolean initializationStarted;
    private static volatile boolean sdkReady;

    private AdIntegration() {}

    static void installProvider(Provider value) { provider = value; }
    static boolean isConfigured() { return provider != null; }

    /** Installs Google's demo banner and initializes the SDK once from Application.onCreate(). */
    static void installDevelopmentProvider(Context context) {
        Log.i(TAG, "Installing Google demo banner provider; live production IDs are disabled");
        installProvider(AdIntegration::createTestBanner);
        synchronized (AdIntegration.class) {
            if (initializationStarted) {
                Log.i(TAG, "Mobile Ads SDK initialization already started");
                return;
            }
            initializationStarted = true;
        }
        Log.i(TAG, "Initializing Mobile Ads SDK with the Google demo App ID from AndroidManifest.xml");
        try {
            MobileAds.initialize(context.getApplicationContext(), status -> {
                Log.i(TAG, "Mobile Ads SDK initialization completed; adapters="
                        + (status == null ? "unknown" : status.getAdapterStatusMap()));
                MAIN.post(() -> {
                    ArrayList<PendingBanner> ready;
                    synchronized (AdIntegration.class) {
                        sdkReady = true;
                        ready = new ArrayList<>(WAITING);
                        WAITING.clear();
                    }
                    Log.i(TAG, "SDK ready; resuming " + ready.size() + " queued banner request(s)");
                    for (PendingBanner item : ready) loadIfAllowed(item);
                });
            });
        } catch (RuntimeException error) {
            synchronized (AdIntegration.class) { initializationStarted = false; }
            Log.e(TAG, "Mobile Ads SDK initialization threw before completion", error);
        }
    }

    static void placeFreeBanner(Activity activity, ViewGroup host, boolean pro) {
        Provider current = provider;
        if (pro) { Log.i(TAG, "Banner request skipped: caller marked the plan Pro"); return; }
        if (current == null) { Log.e(TAG, "Banner request skipped: no ad provider is installed"); return; }
        if (activity == null || host == null) { Log.e(TAG, "Banner request skipped: Activity or host is null"); return; }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.d(TAG, "Banner request moved to the main thread");
            MAIN.post(() -> placeFreeBanner(activity, host, pro));
            return;
        }
        if (!activityUsable(activity)) { Log.i(TAG, "Banner request skipped: Activity is finishing or destroyed"); return; }
        if (PlanAccess.isPro(activity)) { Log.i(TAG, "Banner request skipped: current backend entitlement is Pro"); return; }
        current.placeBanner(activity, host);
    }

    private static void createTestBanner(Activity activity, ViewGroup host) {
        if (PlanAccess.isPro(activity)) { Log.i(TAG, "Banner creation skipped: current backend entitlement is Pro"); return; }
        if (!activityUsable(activity)) { Log.i(TAG, "Banner creation skipped: Activity is finishing or destroyed"); return; }
        if (!host.isAttachedToWindow()) { Log.i(TAG, "Banner creation skipped: host is not attached to a window"); return; }
        for (int i = 0; i < host.getChildCount(); i++) {
            if (host.getChildAt(i) instanceof AdView) {
                Log.i(TAG, "Banner creation skipped: this slot already has an AdView");
                return;
            }
        }

        AdView banner = new AdView(activity);
        banner.setAdUnitId(TEST_BANNER_UNIT_ID);
        float density = activity.getResources().getDisplayMetrics().density;
        int availableWidthPx = host.getWidth() - host.getPaddingLeft() - host.getPaddingRight();
        int widthDp = Math.max(1, Math.round(availableWidthPx / density));
        banner.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp));
        host.removeAllViews();
        host.setVisibility(View.VISIBLE);
        host.addView(banner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        Log.i(TAG, "AdView created: unit=" + TEST_BANNER_UNIT_ID + ", width=" + widthDp
                + "dp, host=" + host.getWidth() + "x" + host.getHeight() + "px");
        banner.setAdListener(new AdListener() {
            @Override public void onAdLoaded() {
                MAIN.post(() -> {
                    if (bannerUsable(activity, host, banner)) {
                        host.setVisibility(View.VISIBLE);
                        Log.i(TAG, "onAdLoaded: test banner visible; AdView=" + banner.getWidth()
                                + "x" + banner.getHeight() + "px, host=" + host.getWidth()
                                + "x" + host.getHeight() + "px");
                    } else {
                        Log.w(TAG, "onAdLoaded arrived after Activity/host became unusable; destroying banner");
                        destroyBanner(host);
                    }
                });
            }

            @Override public void onAdFailedToLoad(LoadAdError error) {
                Log.e(TAG, "Test banner failed: code=" + error.getCode()
                        + ", domain=" + error.getDomain() + ", message=" + error.getMessage()
                        + ", responseInfo=" + error.getResponseInfo());
                MAIN.post(() -> {
                    if (banner.getParent() == host) {
                        host.setVisibility(View.GONE);
                        Log.w(TAG, "Banner hidden after load failure; inspect the error above for network/configuration/fill details");
                    }
                });
            }

            @Override public void onAdClicked() { Log.i(TAG, "Test banner clicked"); }
            @Override public void onAdImpression() { Log.i(TAG, "Test banner impression recorded"); }
        });

        PendingBanner pending = new PendingBanner(activity, host, banner);
        synchronized (AdIntegration.class) {
            if (!sdkReady) {
                enqueueLocked(pending);
                Log.i(TAG, "Banner request queued until Mobile Ads SDK initialization completes");
                return;
            }
        }
        loadIfAllowed(pending);
    }

    private static void loadIfAllowed(PendingBanner pending) {
        Activity activity = pending.activity.get();
        ViewGroup host = pending.host.get();
        AdView banner = pending.banner.get();
        if (activity == null || host == null || banner == null) return;
        if (!bannerUsable(activity, host, banner)) {
            Log.i(TAG, "Banner load skipped: Activity/host is not attached or is no longer usable");
            destroyBanner(host);
            return;
        }
        if (PlanAccess.isPro(activity)) {
            Log.i(TAG, "Banner load skipped: backend entitlement is Pro");
            destroyBanner(host);
            return;
        }
        if (activity instanceof MainActivity && !((MainActivity) activity).isResumedForAds()) {
            synchronized (AdIntegration.class) { enqueueLocked(pending); }
            Log.i(TAG, "Banner request queued: MainActivity is paused");
            return;
        }
        if (pending.loadStarted) return;
        pending.loadStarted = true;
        Log.i(TAG, "Requesting Google demo banner " + TEST_BANNER_UNIT_ID + "; slot="
                + host.getWidth() + "x" + host.getHeight() + "px, attached=" + host.isAttachedToWindow()
                + ", plan=FREE");
        banner.loadAd(new AdRequest.Builder().build());
    }

    private static boolean bannerUsable(Activity activity, ViewGroup host, AdView banner) {
        return activityUsable(activity) && host.isAttachedToWindow() && banner.getParent() == host;
    }

    private static boolean activityUsable(Activity activity) {
        return !activity.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed());
    }

    static void pauseBanner(ViewGroup host) {
        AdView banner = findBanner(host);
        if (banner != null) banner.pause();
    }

    static void resumeBanner(ViewGroup host, boolean pro) {
        if (host == null) return;
        AdView banner = findBanner(host);
        if (banner == null) return;
        if (pro) {
            destroyBanner(host);
            return;
        }
        banner.resume();
        PendingBanner pending = null;
        synchronized (AdIntegration.class) {
            for (PendingBanner item : WAITING) if (item.host.get() == host) { pending = item; break; }
        }
        if (pending != null) loadIfAllowed(pending);
    }

    static void destroyBanner(ViewGroup host) {
        if (host == null) return;
        synchronized (AdIntegration.class) {
            Iterator<PendingBanner> iterator = WAITING.iterator();
            while (iterator.hasNext()) {
                PendingBanner item = iterator.next();
                if (item.host.get() == host) iterator.remove();
            }
        }
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            View child = host.getChildAt(i);
            if (child instanceof AdView) {
                AdView banner = (AdView) child;
                banner.pause();
                banner.destroy();
            }
        }
        host.removeAllViews();
        host.setVisibility(View.GONE);
    }

    private static AdView findBanner(ViewGroup host) {
        if (host == null) return null;
        for (int i = 0; i < host.getChildCount(); i++) {
            View child = host.getChildAt(i);
            if (child instanceof AdView) return (AdView) child;
        }
        return null;
    }

    private static void enqueueLocked(PendingBanner pending) {
        for (PendingBanner item : WAITING) if (item.banner.get() == pending.banner.get()) return;
        WAITING.add(pending);
    }

    private static final class PendingBanner {
        final WeakReference<Activity> activity;
        final WeakReference<ViewGroup> host;
        final WeakReference<AdView> banner;
        boolean loadStarted;

        PendingBanner(Activity activity, ViewGroup host, AdView banner) {
            this.activity = new WeakReference<>(activity);
            this.host = new WeakReference<>(host);
            this.banner = new WeakReference<>(banner);
        }
    }
}
