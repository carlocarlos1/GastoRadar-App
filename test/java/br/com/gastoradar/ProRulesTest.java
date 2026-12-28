package br.com.gastoradar;

/** Scenario checks for plan gates and weekly in-app promotion rules. */
public final class ProRulesTest {
    private static int checks;
    private static void expect(boolean condition, String scenario) {
        checks++;
        if (!condition) throw new AssertionError(scenario);
    }
    public static void main(String[] args) {
        expect(ProRules.canRegisterSubscription(false, 4), "Free can add its fifth subscription");
        expect(!ProRules.canRegisterSubscription(false, 5), "Free cannot add a sixth subscription");
        expect(ProRules.canRegisterSubscription(true, 50), "verified Pro is unlimited");
        expect(ProRules.canUseProFeature(true), "verified Pro can use the waste detector");
        expect(!ProRules.canUseProFeature(false), "Free cannot use Pro tools");
        expect(ProRules.hasProAccess(true, true), "active backend entitlement grants Pro");
        expect(!ProRules.hasProAccess(false, true), "local/stale entitlement cannot grant Pro alone");
        expect(!ProRules.hasProAccess(true, false), "backend denial blocks Pro");
        long now = 20L * ProRules.PROMO_INTERVAL_MS;
        expect(ProRules.shouldShowWeeklyPromo(false, true, true, now, 0), "verified Free can receive first promo");
        expect(!ProRules.shouldShowWeeklyPromo(false, true, true, now, now - ProRules.PROMO_INTERVAL_MS + 1), "promo respects seven day limit");
        expect(ProRules.shouldShowWeeklyPromo(false, true, true, now, now - ProRules.PROMO_INTERVAL_MS), "promo returns at seven days");
        expect(!ProRules.shouldShowWeeklyPromo(true, true, true, now, 0), "Pro never receives promo");
        expect(!ProRules.shouldShowWeeklyPromo(false, false, true, now, 0), "opt-out suppresses promo");
        expect(!ProRules.shouldShowWeeklyPromo(false, true, false, now, 0), "unknown entitlement suppresses promo");
        System.out.println("ProRules scenarios passed: " + checks);
    }
}
