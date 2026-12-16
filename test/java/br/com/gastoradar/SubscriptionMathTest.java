package br.com.gastoradar;

/** Pure-Java tests for SubscriptionMath (no Android, no JUnit dependency). */
public class SubscriptionMathTest {
    private static int passed = 0, failed = 0;

    private static void check(String name, double expected, double actual) {
        if (Math.abs(expected - actual) < 0.001) {
            System.out.println("  PASS " + name);
            passed++;
        } else {
            System.out.println("  FAIL " + name + ": expected=" + expected + " actual=" + actual);
            failed++;
        }
    }

    public static void main(String[] args) {
        check("monthly_mensal_returnsSameAmount", 100.0, SubscriptionMath.monthly(100.0, "Mensal", 30));
        check("monthly_semanal_convertsWeeklyToMonthly", 52.0 / 12.0, SubscriptionMath.monthly(1.0, "Semanal", 30));
        check("monthly_anual_dividesBy12", 120.0 / 12.0, SubscriptionMath.monthly(120.0, "Anual", 30));
        check("monthly_personalizada_usesIntervalDays", 60.0 * 30.0 / 15.0, SubscriptionMath.monthly(60.0, "Personalizada", 15));
        check("monthly_personalizada_guardsAgainstZeroInterval", 100.0 * 30.0 / 1.0, SubscriptionMath.monthly(100.0, "Personalizada", 0));
        check("annualProjection_multipliesBy12", 100.0 * 12.0, SubscriptionMath.annualProjection(100.0));
        System.out.println("\n=== SubscriptionMath: " + passed + " passed, " + failed + " failed ===");
        if (failed > 0) System.exit(1);
    }
}
