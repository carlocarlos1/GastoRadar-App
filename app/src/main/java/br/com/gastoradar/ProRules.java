package br.com.gastoradar;

/** Pure plan rules shared by the app and its local scenario tests. */
final class ProRules {
    static final int FREE_SUBSCRIPTION_LIMIT = 5;
    static final long PROMO_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L;

    private ProRules() {}

    static boolean canRegisterSubscription(boolean verifiedPro, int registeredCount) {
        return verifiedPro || registeredCount < FREE_SUBSCRIPTION_LIMIT;
    }

    static boolean hasProAccess(boolean verifiedPro, boolean backendHasAccess) {
        return verifiedPro && backendHasAccess;
    }

    static boolean canUseProFeature(boolean verifiedPro) {
        return verifiedPro;
    }

    static boolean shouldShowWeeklyPromo(boolean verifiedPro, boolean enabled,
            boolean entitlementKnown, long now, long lastShown) {
        return !verifiedPro && enabled && entitlementKnown
                && (lastShown <= 0 || now - lastShown >= PROMO_INTERVAL_MS);
    }
}
