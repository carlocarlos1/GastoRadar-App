package br.com.gastoradar;

/** Recurring price conversions, kept independent from Android UI code. */
final class SubscriptionMath {
    private SubscriptionMath() {}

    static double monthly(double amount, String frequency, int intervalDays) {
        switch (frequency) {
            case "Semanal": return amount * 52.0 / 12.0;
            case "Anual": return amount / 12.0;
            case "Personalizada": return amount * 30.0 / Math.max(1, intervalDays);
            default: return amount;
        }
    }

    static double annualProjection(double monthlyEquivalent) {
        return monthlyEquivalent * 12.0;
    }
}
