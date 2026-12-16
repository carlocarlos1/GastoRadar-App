package br.com.gastoradar;

import android.app.Activity;
import android.content.Context;

/** Subscription access is always derived from a configured payment provider's validation. */
final class PlanAccess {
    static final int FREE_ACTIVE_LIMIT = 5;

    interface Provider {
        /** Must verify a currently valid purchase with the billing provider or trusted backend. */
        boolean hasValidProSubscription(Context context);
        /** Starts the provider's purchase UI. A return from this method does not grant Pro. */
        void launchProPurchase(Activity activity);
        /** Opens the provider's subscription-management UI. */
        void launchSubscriptionManagement(Activity activity);
    }

    private static volatile Provider provider;
    private PlanAccess() {}

    static void installProvider(Provider value) { provider = value; }
    static boolean isConfigured() { return provider != null; }
    static boolean isPro(Context context) {
        Provider current = provider;
        if (current == null) return false;
        try { return current.hasValidProSubscription(context); }
        catch (RuntimeException ignored) { return false; }
    }
    static boolean beginPurchase(Activity activity) {
        Provider current = provider;
        if (current == null) return false;
        try { current.launchProPurchase(activity); return true; }
        catch (RuntimeException ignored) { return false; }
    }
    static boolean manageSubscription(Activity activity) {
        Provider current = provider;
        if (current == null || !isPro(activity)) return false;
        try { current.launchSubscriptionManagement(activity); return true; }
        catch (RuntimeException ignored) { return false; }
    }
}
