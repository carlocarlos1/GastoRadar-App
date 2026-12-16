package br.com.gastoradar;

import android.app.Activity;
import android.content.Context;

/** Short-lived in-memory view of the entitlement returned by the trusted backend. */
final class MercadoPagoBilling {
    private static volatile String userId="", status="inactive", periodEnd="";
    private static volatile boolean allowed;
    private static volatile long checkedAt;
    private MercadoPagoBilling() {}

    static void clear(){userId="";status="inactive";periodEnd="";allowed=false;checkedAt=0;}
    static void update(String uid,String nextStatus,String end,boolean hasAccess){
        userId=uid==null?"":uid;status=nextStatus==null?"inactive":nextStatus;periodEnd=end==null?"":end;
        allowed=hasAccess;checkedAt=System.currentTimeMillis();
    }
    static boolean hasAccess(Context context){
        SupabaseClient.Account account=SupabaseClient.account(context);
        return account!=null&&!account.userId.isEmpty()&&account.userId.equals(userId)
                && checkedAt>0&&System.currentTimeMillis()-checkedAt<120_000L&&allowed;
    }
    static String status(Context context){
        SupabaseClient.Account account=SupabaseClient.account(context);
        if(account==null||!account.userId.equals(userId)||checkedAt==0||System.currentTimeMillis()-checkedAt>=120_000L)return "unknown";
        return status;
    }
    static String periodEnd(Context context){return status(context).equals("unknown")?"":periodEnd;}
    static void startPurchase(Activity activity){if(activity instanceof MainActivity)((MainActivity)activity).startMercadoPagoSubscription();}
    static void manage(Activity activity){if(activity instanceof MainActivity)((MainActivity)activity).cancelMercadoPagoSubscription();}
}
