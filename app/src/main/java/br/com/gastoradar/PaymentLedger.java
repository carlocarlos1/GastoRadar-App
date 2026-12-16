package br.com.gastoradar;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

/** Single idempotent ledger path shared by the calendar UI and notification action. */
final class PaymentLedger {
    static final int RECORDED=1, ALREADY_RECORDED=2, REJECTED=0;
    static final class Result { final int status; final String nextDate; Result(int s,String n){status=s;nextDate=n;} }
    private static final Object LOCK=new Object();
    private PaymentLedger(){}

    static String chargeId(String subId,String date){return subId+"@"+date;}

    static Result markPaid(Context context,String subId,String chargeDate,boolean fromReminder){
        synchronized(LOCK){
            try{
                String normalized=normalize(chargeDate);if(subId==null||subId.isEmpty()||normalized.isEmpty())return new Result(REJECTED,"");
                SharedPreferences prefs=context.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE);JSONArray subs=new JSONArray(prefs.getString("subs","[]"));JSONObject sub=null;
                for(int i=0;i<subs.length();i++){JSONObject candidate=subs.optJSONObject(i);if(candidate!=null&&subId.equals(candidate.optString("id"))){sub=candidate;break;}}
                if(sub==null||!"Ativa".equals(sub.optString("status")))return new Result(REJECTED,"");
                String id=chargeId(subId,normalized);JSONArray ledger=new JSONArray(prefs.getString("calendar_payments","[]"));
                for(int i=0;i<ledger.length();i++){JSONObject payment=ledger.optJSONObject(i);if(payment==null)continue;if(id.equals(payment.optString("chargeId"))||(subId.equals(payment.optString("subId"))&&normalized.equals(normalize(payment.optString("date")))))return new Result(ALREADY_RECORDED,sub.optString("date"));}
                String start=normalize(sub.optString("date"));if(start.isEmpty()||!isValidOccurrence(start,normalized,sub))return new Result(REJECTED,"");
                if(fromReminder){String expected=LocalNotifications.expectedChargeDate(sub,System.currentTimeMillis());if(!normalized.equals(expected))return new Result(REJECTED,"");}
                else if(dateMillis(normalized)>dateMillis(today()))return new Result(REJECTED,"");
                Calendar due=parse(start),paid=parse(normalized);if(due==null||paid==null)return new Result(REJECTED,"");int cycleDay=sub.optInt("cycleDay",0),originalDay=due.get(Calendar.DAY_OF_MONTH);String frequency=sub.optString("freq","Mensal");if("Mensal".equals(frequency)&&cycleDay==0){cycleDay=originalDay;sub.put("cycleDay",cycleDay);}int guard=0;while(!due.after(paid)&&guard++<1200)BillingSchedule.advance(due,frequency,sub.optInt("days",30),cycleDay,originalDay);if(guard>=1200)return new Result(REJECTED,"");String next=format(due);
                JSONObject payment=new JSONObject();payment.put("chargeId",id);payment.put("subId",subId);payment.put("date",normalized);payment.put("amount",sub.optDouble("value",0));payment.put("completedAt",System.currentTimeMillis());ledger.put(payment);sub.put("date",next);
                boolean committed=prefs.edit().putString("subs",subs.toString()).putString("calendar_payments",ledger.toString()).putLong("payments_revision",prefs.getLong("payments_revision",0)+1).commit();if(!committed)return new Result(REJECTED,"");
                LocalNotifications.cancelNotificationsForCharge(context,subId,normalized);LocalNotifications.scheduleAll(context);return new Result(RECORDED,next);
            }catch(Exception ignored){return new Result(REJECTED,"");}
        }
    }

    private static boolean isValidOccurrence(String start,String target,JSONObject sub){Calendar due=parse(start),wanted=parse(target);if(due==null||wanted==null||wanted.before(due))return false;int cycleDay=sub.optInt("cycleDay",0),originalDay=due.get(Calendar.DAY_OF_MONTH),guard=0;String frequency=sub.optString("freq","Mensal");while(due.before(wanted)&&guard++<1200)BillingSchedule.advance(due,frequency,sub.optInt("days",30),cycleDay,originalDay);return due.equals(wanted);}
    static String normalize(String value){if(value==null)return "";if(value.matches("\\d{4}-\\d{2}-\\d{2}"))return value;try{return format(new SimpleDateFormat("dd/MM/yyyy",Locale.US).parse(value));}catch(Exception ignored){return "";}}
    static Calendar parse(String value){try{Calendar c=Calendar.getInstance();c.setTime(new SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(value));c.set(Calendar.HOUR_OF_DAY,0);c.set(Calendar.MINUTE,0);c.set(Calendar.SECOND,0);c.set(Calendar.MILLISECOND,0);return c;}catch(Exception ignored){return null;}}
    static String format(Calendar value){return new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(value.getTime());}
    private static String format(java.util.Date value){return new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(value);}
    static String today(){return format(Calendar.getInstance());}
    static long dateMillis(String value){Calendar c=parse(value);return c==null?Long.MAX_VALUE:c.getTimeInMillis();}
}
