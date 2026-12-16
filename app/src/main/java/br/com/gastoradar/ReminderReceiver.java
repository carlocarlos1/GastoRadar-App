package br.com.gastoradar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Handles local reminder alarms and restores them after device/time changes. */
public class ReminderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        String action=intent==null?null:intent.getAction();
        if(Intent.ACTION_BOOT_COMPLETED.equals(action)||Intent.ACTION_TIME_CHANGED.equals(action)||Intent.ACTION_TIMEZONE_CHANGED.equals(action)||Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)){
            LocalNotifications.restore(context);return;
        }
        LocalNotifications.receive(context,intent);
    }
}
