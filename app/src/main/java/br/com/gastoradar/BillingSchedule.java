package br.com.gastoradar;

import java.util.Calendar;

/** Pure recurring-date rules shared by the calendar and locally testable. */
final class BillingSchedule {
    private BillingSchedule() {}

    static void advance(Calendar due, String frequency, int intervalDays, int cycleDay, int originalDay) {
        if ("Semanal".equals(frequency)) {
            due.add(Calendar.DAY_OF_MONTH, 7);
        } else if ("Personalizada".equals(frequency)) {
            due.add(Calendar.DAY_OF_MONTH, Math.max(1, intervalDays));
        } else if ("Anual".equals(frequency)) {
            int month = due.get(Calendar.MONTH);
            int day = originalDay > 0 ? originalDay : due.get(Calendar.DAY_OF_MONTH);
            due.add(Calendar.YEAR, 1);
            due.set(Calendar.MONTH, month);
            due.set(Calendar.DAY_OF_MONTH, Math.min(day, due.getActualMaximum(Calendar.DAY_OF_MONTH)));
        } else {
            int day = cycleDay > 0 ? cycleDay : (originalDay > 0 ? originalDay : due.get(Calendar.DAY_OF_MONTH));
            due.add(Calendar.MONTH, 1);
            due.set(Calendar.DAY_OF_MONTH, Math.min(day, due.getActualMaximum(Calendar.DAY_OF_MONTH)));
        }
    }
}
