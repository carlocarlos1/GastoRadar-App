package br.com.gastoradar;

import java.util.Calendar;

/** Pure-Java tests for BillingSchedule (no Android, no JUnit dependency). */
public class BillingScheduleTest {
    private static int passed = 0, failed = 0;

    private static Calendar cal(int y, int m, int d) {
        Calendar c = Calendar.getInstance();
        c.set(y, m - 1, d);
        return c;
    }

    private static void check(String name, int expected, int actual) {
        if (expected == actual) {
            System.out.println("  PASS " + name);
            passed++;
        } else {
            System.out.println("  FAIL " + name + ": expected=" + expected + " actual=" + actual);
            failed++;
        }
    }

    public static void main(String[] args) {
        Calendar due;
        due = cal(2024, 1, 15);
        BillingSchedule.advance(due, "Mensal", 30, 0, 0);
        check("advance_mensal_sameDayNextMonth_year", 2024, due.get(Calendar.YEAR));
        check("advance_mensal_sameDayNextMonth_month", Calendar.FEBRUARY, due.get(Calendar.MONTH));
        check("advance_mensal_sameDayNextMonth_day", 15, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 1, 31);
        BillingSchedule.advance(due, "Mensal", 30, 0, 0);
        check("advance_mensal_clampsToLastDay_year", 2024, due.get(Calendar.YEAR));
        check("advance_mensal_clampsToLastDay_month", Calendar.FEBRUARY, due.get(Calendar.MONTH));
        check("advance_mensal_clampsToLastDay_day", 29, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 1, 10);
        BillingSchedule.advance(due, "Mensal", 30, 25, 0);
        check("advance_mensal_usesCycleDay_day", 25, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 1, 15);
        BillingSchedule.advance(due, "Semanal", 30, 0, 0);
        check("advance_semanal_adds7Days_day", 22, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 1, 15);
        BillingSchedule.advance(due, "Personalizada", 10, 0, 0);
        check("advance_personalizada_addsIntervalDays_day", 25, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 1, 15);
        BillingSchedule.advance(due, "Personalizada", 0, 0, 0);
        check("advance_personalizada_guardsAgainstZeroInterval_day", 16, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 3, 15);
        BillingSchedule.advance(due, "Anual", 30, 0, 0);
        check("advance_anual_sameDayNextYear_year", 2025, due.get(Calendar.YEAR));
        check("advance_anual_sameDayNextYear_month", Calendar.MARCH, due.get(Calendar.MONTH));
        check("advance_anual_sameDayNextYear_day", 15, due.get(Calendar.DAY_OF_MONTH));

        due = cal(2024, 2, 29);
        BillingSchedule.advance(due, "Anual", 30, 0, 0);
        check("advance_anual_clampsFeb29ToFeb28_year", 2025, due.get(Calendar.YEAR));
        check("advance_anual_clampsFeb29ToFeb28_month", Calendar.FEBRUARY, due.get(Calendar.MONTH));
        check("advance_anual_clampsFeb29ToFeb28_day", 28, due.get(Calendar.DAY_OF_MONTH));

        System.out.println("\n=== BillingSchedule: " + passed + " passed, " + failed + " failed ===");
        if (failed > 0) System.exit(1);
    }
}
