package br.com.gastoradar;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Executes the same idempotent ledger operation used by the calendar. */
public final class PaymentActionReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !"br.com.gastoradar.action.MARK_PAID".equals(intent.getAction())) return;
        String subId = intent.getStringExtra("sub_id");
        String chargeDate = intent.getStringExtra("charge_date");
        int notificationId = intent.getIntExtra("notification_id", 0);
        PaymentLedger.Result result = PaymentLedger.markPaid(context, subId, chargeDate, true);
        if (notificationId != 0) {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) manager.cancel(notificationId);
        }
        if (result.status == PaymentLedger.RECORDED || result.status == PaymentLedger.ALREADY_RECORDED) {
            LocalNotifications.cancelNotificationsForCharge(context, subId, chargeDate);
            LocalNotifications.scheduleAll(context);
            context.sendBroadcast(new Intent("br.com.gastoradar.action.PAYMENT_UPDATED").setPackage(context.getPackageName()));
        }
    }
}
