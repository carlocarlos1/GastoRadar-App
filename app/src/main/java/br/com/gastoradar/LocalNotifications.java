package br.com.gastoradar;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;

/** Per-subscription charge reminders and notification actions. */
final class LocalNotifications {
    static final int ADVANCE=3, ONE_DAY=1, DUE_TODAY=0, TEST=9, PRICE_DROP=10, TRIAL_END=11;
    private static final int LEGACY_FIVE_DAYS=5;
    private static final String PREFS="gasto_radar";
    private static final String[] TYPES={"radar_classico","neon_pulse","coin_chime","sino_suave","digital_ping"};
    private LocalNotifications(){}

    static void scheduleAll(Context context){
        synchronized(LocalNotifications.class){
            try{
                SharedPreferences prefs=prefs(context);JSONArray subs=new JSONArray(prefs.getString("subs","[]"));HashSet<String> activeIds=new HashSet<>();
                for(int i=0;i<subs.length();i++){
                    JSONObject sub=subs.optJSONObject(i);if(sub==null)continue;String id=sub.optString("id");if(id.isEmpty())continue;activeIds.add(id);
                    String oldDate=prefs.getString("reminder_due_"+id,"");String oldFingerprint=prefs.getString("reminder_fingerprint_"+id,"");boolean active="Ativa".equals(sub.optString("status"))&&!sub.optString("date").isEmpty();String due=active?expectedChargeDate(sub,System.currentTimeMillis()):"";String fingerprint=active?fingerprint(sub,prefs):"inactive";
                    if(!oldDate.equals(due)||!oldFingerprint.equals(fingerprint)){if(!oldDate.isEmpty())cancelNotificationsForCharge(context,id,oldDate);else if(!due.isEmpty())cancelNotificationsForCharge(context,id,due);if(!due.isEmpty())clearSentForCharge(prefs,id,due);}
                    cancelAlarms(context,id);
                    if("Ativa".equals(sub.optString("status"))&&prefs.getBoolean("notify_trial_end",true)&&!sub.optString("trialEndDate").isEmpty())scheduleTrialEnd(context,sub,prefs);
                    if(active&&!due.isEmpty()){
                        prefs.edit().putString("reminder_due_"+id,due).putString("reminder_fingerprint_"+id,fingerprint).apply();
                        JSONObject scheduled=new JSONObject(sub.toString());scheduled.put("date",due);
                        boolean first=prefs.getBoolean("notify_first_reminder",prefs.getBoolean("notify_five_days",prefs.getBoolean("reminders",true)));
                        boolean rest=prefs.getBoolean("notify_due_today",prefs.getBoolean("reminders",true));
                        if(first)scheduleOne(context,scheduled,ADVANCE,prefs);
                        if(rest){scheduleOne(context,scheduled,ONE_DAY,prefs);scheduleOne(context,scheduled,DUE_TODAY,prefs);}
                    }else{prefs.edit().remove("reminder_due_"+id).remove("reminder_fingerprint_"+id).apply();if(!oldDate.isEmpty())cancelNotificationsForCharge(context,id,oldDate);}
                }
                for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){
                    String key=entry.getKey();if(!key.startsWith("reminder_due_"))continue;String id=key.substring("reminder_due_".length());if(activeIds.contains(id))continue;String date=String.valueOf(entry.getValue());cancel(context,id);if(!date.isEmpty())cancelNotificationsForCharge(context,id,date);prefs.edit().remove(key).remove("reminder_fingerprint_"+id).apply();
                }
            }catch(Exception ignored){}
        }
    }

    static void cancel(Context context,String subId){
        try{cancelAlarms(context,subId);SharedPreferences p=prefs(context);String due=p.getString("reminder_due_"+subId,"");if(!due.isEmpty())cancelNotificationsForCharge(context,subId,due);p.edit().remove("reminder_due_"+subId).remove("reminder_fingerprint_"+subId).apply();}catch(Exception ignored){}
    }
    private static void cancelAlarms(Context context,String subId){try{AlarmManager alarms=context.getSystemService(AlarmManager.class);for(int type:new int[]{ADVANCE,ONE_DAY,DUE_TODAY,LEGACY_FIVE_DAYS,TRIAL_END}){PendingIntent pi=pendingAlarm(context,subId,type,PendingIntent.FLAG_NO_CREATE);if(pi!=null){alarms.cancel(pi);pi.cancel();}}cancelLegacyAlarm(context,subId);}catch(Exception ignored){}}

    private static String fingerprint(JSONObject sub,SharedPreferences p){return sub.optString("status")+"|"+sub.optString("date")+"|"+sub.optString("name")+"|"+sub.optDouble("value")+"|"+sub.optString("freq")+"|"+sub.optInt("days",30)+"|"+sub.optInt("cycleDay",0)+"|"+p.getInt("reminder_advance_days",3)+"|"+p.getBoolean("notify_first_reminder",true)+"|"+p.getBoolean("notify_due_today",true)+"|"+p.getInt("reminder_hour",9)+"|"+p.getInt("reminder_minute",0);}
    static String expectedChargeDate(JSONObject sub,long now){Calendar due=parseDate(sub.optString("date"));if(due==null)return "";Calendar base=(Calendar)due.clone();int originalDay=base.get(Calendar.DAY_OF_MONTH),cycleDay=sub.optInt("cycleDay",0),guard=0;Calendar today=Calendar.getInstance();startOfDay(today);while(base.before(today)&&guard++<1200)advance(base,sub,cycleDay,originalDay);return formatDate(base);}

    private static void scheduleOne(Context context,JSONObject sub,int type,SharedPreferences prefs){
        try{
            String id=sub.optString("id"),dueDate=sub.optString("date");Calendar due=parseDate(dueDate);if(due==null)return;String key=PaymentLedger.chargeId(id,dueDate);if(prefs.getBoolean(sentKey(key,type),false))return;
            int advance=prefs.getInt("reminder_advance_days",3);if(advance!=3&&advance!=4)advance=3;Calendar at=(Calendar)due.clone();if(type==ADVANCE)at.add(Calendar.DAY_OF_YEAR,-advance);else if(type==ONE_DAY)at.add(Calendar.DAY_OF_YEAR,-1);
            at.set(Calendar.HOUR_OF_DAY,prefs.getInt("reminder_hour",9));at.set(Calendar.MINUTE,prefs.getInt("reminder_minute",0));at.set(Calendar.SECOND,0);at.set(Calendar.MILLISECOND,0);long when=at.getTimeInMillis();long now=System.currentTimeMillis();
            if(type!=DUE_TODAY&&when<=now)return;if(type==DUE_TODAY&&when<=now&&sameDay(due,now))when=now+1800;if(when<=now)return;
            Intent intent=new Intent(context,ReminderReceiver.class).setAction("br.com.gastoradar.action.REMINDER").setData(Uri.parse("gastoradar://reminder/"+Uri.encode(id)+"/"+type)).putExtra("sub_id",id).putExtra("charge_date",dueDate).putExtra("type",type);
            PendingIntent pi=PendingIntent.getBroadcast(context,alarmRequestCode(id,type),intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);AlarmManager alarms=context.getSystemService(AlarmManager.class);
            if(Build.VERSION.SDK_INT>=23)alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);else alarms.set(AlarmManager.RTC_WAKEUP,when,pi);
        }catch(Exception ignored){}
    }

    private static void scheduleTrialEnd(Context context,JSONObject sub,SharedPreferences prefs){try{String id=sub.optString("id"),date=sub.optString("trialEndDate");Calendar due=parseDate(date);if(id.isEmpty()||due==null||due.getTimeInMillis()<System.currentTimeMillis()-86400000L)return;String key="trial|"+id+"|"+date;if(prefs.getBoolean(sentKey(key,TRIAL_END),false))return;Calendar at=(Calendar)due.clone();at.add(Calendar.DAY_OF_YEAR,-1);at.set(Calendar.HOUR_OF_DAY,prefs.getInt("reminder_hour",9));at.set(Calendar.MINUTE,prefs.getInt("reminder_minute",0));at.set(Calendar.SECOND,0);at.set(Calendar.MILLISECOND,0);long when=at.getTimeInMillis();if(when<=System.currentTimeMillis())when=System.currentTimeMillis()+30000L;Intent intent=new Intent(context,ReminderReceiver.class).setAction("br.com.gastoradar.action.REMINDER").setData(Uri.parse("gastoradar://trial/"+Uri.encode(id)+"/"+date)).putExtra("sub_id",id).putExtra("charge_date",date).putExtra("type",TRIAL_END);PendingIntent pi=PendingIntent.getBroadcast(context,alarmRequestCode(id,TRIAL_END),intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);AlarmManager alarms=context.getSystemService(AlarmManager.class);if(Build.VERSION.SDK_INT>=23)alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);else alarms.set(AlarmManager.RTC_WAKEUP,when,pi);}catch(Exception ignored){}}

    static void receive(Context context,Intent intent){
        String id=intent==null?null:intent.getStringExtra("sub_id"),chargeDate=intent==null?null:intent.getStringExtra("charge_date");int type=intent==null?-1:intent.getIntExtra("type",-1);if(id==null||chargeDate==null)return;
        SharedPreferences p=prefs(context);JSONObject sub=findSub(p,id);if(type==TRIAL_END){if(sub==null||!"Ativa".equals(sub.optString("status"))||!chargeDate.equals(sub.optString("trialEndDate"))||!p.getBoolean("notify_trial_end",true)){scheduleAll(context);return;}String key="trial|"+id+"|"+chargeDate,marker=sentKey(key,TRIAL_END);if(!p.getBoolean(marker,false)&&notificationPermission(context)){long days=daysRemaining(chargeDate,System.currentTimeMillis());String when=days<=0?"hoje":"em "+days+" dia(s)";post(context,"trial","Período grátis terminando",sub.optString("name","Sua assinatura")+" termina "+when+". Confira o plano e a próxima cobrança no serviço oficial.",stableNotificationId(context,"trial|"+id+"|"+chargeDate));p.edit().putBoolean(marker,true).apply();}return;}if(sub==null||!"Ativa".equals(sub.optString("status"))||!chargeDate.equals(expectedChargeDate(sub,System.currentTimeMillis()))){scheduleAll(context);return;}
        boolean first=p.getBoolean("notify_first_reminder",p.getBoolean("notify_five_days",p.getBoolean("reminders",true))),rest=p.getBoolean("notify_due_today",p.getBoolean("reminders",true));if((type==ADVANCE&&!first)||((type==ONE_DAY||type==DUE_TODAY)&&!rest))return;
        int remaining=daysRemaining(chargeDate,System.currentTimeMillis());boolean dueToday=remaining==0;if((type==ADVANCE&&remaining==0)||(type==ONE_DAY&&remaining!=1)||(type==DUE_TODAY&&!dueToday)){scheduleAll(context);return;}
        String occurrence=PaymentLedger.chargeId(id,chargeDate),dedupe=sentKey(occurrence,type);if(!p.getBoolean(dedupe,false)&&notificationPermission(context)){
            String name=sub.optString("name","Assinatura"),value=money(context,sub.optDouble("value"));String title,message,category;
            if(type==ADVANCE){title="Sua assinatura está chegando! 🔔";message="A sua assinatura da "+name+" vence em "+remaining+(remaining==1?" dia":" dias")+". Já se organize para essa cobrança de "+value+"!";category="due_advance";}
            else if(type==ONE_DAY){title="Amanhã tem cobrança! 💳";message="Amanhã é dia de cobrança do "+name+". O valor previsto é "+value+". Não se esqueça!";category="due_one_day";}
            else{title="Hoje é dia de cobrança! 📅";message="Sua assinatura do "+name+" vence hoje. O valor previsto é "+value+". Confira se está tudo certo!";category="due_today";}
            int notificationId=stableNotificationId(context,"charge|"+occurrence+"|"+type);postCharge(context,category,title,message,notificationId,id,chargeDate,type);p.edit().putBoolean(dedupe,true).apply();
        }
        scheduleAll(context);
    }

    static void postCharge(Context context,String category,String title,String body,int notificationId,String subId,String chargeDate,int type){
        if(!notificationPermission(context))return;NotificationManager manager=context.getSystemService(NotificationManager.class);SharedPreferences p=prefs(context);String sound=p.getString("notification_sound",TYPES[0]);boolean soundOn=p.getBoolean("notification_sound_enabled",true),vibration=p.getBoolean("notification_vibration",true);String mode=p.getString("vibration_mode","Padrão"),channel=channelId(category,sound,soundOn,vibration,mode);ensureChannel(context,manager,category,sound,soundOn,vibration,mode);
        Intent open=new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("open_subscription_id",subId).putExtra("open_charge_date",chargeDate);PendingIntent content=PendingIntent.getActivity(context,0,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        String occurrence=PaymentLedger.chargeId(subId,chargeDate);int actionId=stableNotificationId(context,"pay|"+occurrence);Intent action=new Intent(context,PaymentActionReceiver.class).setAction("br.com.gastoradar.action.MARK_PAID").setData(Uri.parse("gastoradar://payment/"+Uri.encode(subId)+"/"+chargeDate)).putExtra("sub_id",subId).putExtra("charge_date",chargeDate).putExtra("notification_id",notificationId).putExtra("reminder_type",type);PendingIntent mark=PendingIntent.getBroadcast(context,actionId,action,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=new Notification.Builder(context,channel).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body)).setAutoCancel(true).setContentIntent(content).setCategory(Notification.CATEGORY_REMINDER).setPriority(Notification.PRIORITY_DEFAULT);b.addAction(new Notification.Action.Builder(0,"Sinalizar como pago",mark).build());manager.notify(notificationId,b.build());
    }

    static void cancelNotificationsForCharge(Context context,String subId,String date){if(date==null||date.isEmpty())return;NotificationManager manager=context.getSystemService(NotificationManager.class);String occurrence=PaymentLedger.chargeId(subId,date);for(int type:new int[]{ADVANCE,ONE_DAY,DUE_TODAY})manager.cancel(stableNotificationId(context,"charge|"+occurrence+"|"+type));}
    static int stableNotificationId(Context context,String key){SharedPreferences p=prefs(context);String pref="notification_id_"+key;int saved=p.getInt(pref,0);if(saved!=0)return saved;synchronized(LocalNotifications.class){saved=p.getInt(pref,0);if(saved!=0)return saved;HashSet<Integer> used=new HashSet<>();for(Map.Entry<String,?> e:p.getAll().entrySet())if(e.getKey().startsWith("notification_id_")&&e.getValue() instanceof Integer)used.add((Integer)e.getValue());int candidate=10000+Math.floorMod(key.hashCode(),2_000_000_000-10000);while(used.contains(candidate)){candidate++;if(candidate>=2_000_000_000)candidate=10000;}p.edit().putInt(pref,candidate).apply();return candidate;}}
    private static String sentKey(String occurrence,int type){return "sent_charge_"+occurrence+"_"+type;}
    private static void clearSentForCharge(SharedPreferences prefs,String subId,String date){String occurrence=PaymentLedger.chargeId(subId,date);prefs.edit().remove(sentKey(occurrence,ADVANCE)).remove(sentKey(occurrence,ONE_DAY)).remove(sentKey(occurrence,DUE_TODAY)).apply();}

    static void restore(Context context){scheduleAll(context);}
    static void showTest(Context context){SharedPreferences p=prefs(context);String sound=p.getString("notification_sound",TYPES[0]);String body="Prévia de notificação. Som: "+soundLabel(sound)+".";post(context,"test","Teste do Gasto Radar",body,TEST);}
    static void showPriceDrop(Context context,String name,double oldValue,double newValue){SharedPreferences p=prefs(context);if(!p.getBoolean("notify_price_drop",true)||!notificationPermission(context))return;String before=money(context,oldValue),after=money(context,newValue),diff=money(context,oldValue-newValue);String body=(Math.abs(oldValue-newValue)>=1?"Boa notícia! O valor da "+name+" diminuiu de "+before+" para "+after+". Você economizou "+diff+".":name+" ficou mais barato: de "+before+" para "+after+". Redução registrada: "+diff+".");post(context,"price","Redução de preço · "+name,body,PRICE_DROP);}

    static void post(Context context,String category,String title,String body,int notificationId){if(!notificationPermission(context))return;NotificationManager manager=context.getSystemService(NotificationManager.class);SharedPreferences p=prefs(context);String sound=p.getString("notification_sound",TYPES[0]);boolean soundOn=p.getBoolean("notification_sound_enabled",true),vibration=p.getBoolean("notification_vibration",true);String mode=p.getString("vibration_mode","Padrão"),channel=channelId(category,sound,soundOn,vibration,mode);ensureChannel(context,manager,category,sound,soundOn,vibration,mode);Intent open=new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP);PendingIntent content=PendingIntent.getActivity(context,0,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);Notification.Builder b=new Notification.Builder(context,channel).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body)).setAutoCancel(true).setContentIntent(content).setCategory(Notification.CATEGORY_REMINDER).setPriority(Notification.PRIORITY_DEFAULT);manager.notify(notificationId,b.build());}
    static void prepareChannels(Context context){if(Build.VERSION.SDK_INT<26)return;SharedPreferences p=prefs(context);String sound=p.getString("notification_sound",TYPES[0]),mode=p.getString("vibration_mode","Padrão");boolean soundOn=p.getBoolean("notification_sound_enabled",true),vibrate=p.getBoolean("notification_vibration",true);NotificationManager manager=context.getSystemService(NotificationManager.class);for(String category:new String[]{"due_advance","due_one_day","due_today","price","test","trial"})ensureChannel(context,manager,category,sound,soundOn,vibrate,mode);}
    static void ensureChannel(Context context,NotificationManager manager,String category,String sound,boolean soundOn,boolean vibration,String intensity){if(Build.VERSION.SDK_INT<26)return;String id=channelId(category,sound,soundOn,vibration,intensity);if(manager.getNotificationChannel(id)!=null)return;NotificationChannel channel=new NotificationChannel(id,channelName(category),NotificationManager.IMPORTANCE_DEFAULT);channel.setDescription("Lembretes locais das cobranças cadastradas no Gasto Radar");if(soundOn){Uri uri=Uri.parse("android.resource://"+context.getPackageName()+"/"+soundResource(sound));channel.setSound(uri,new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());}else channel.setSound(null,null);channel.enableVibration(vibration);if(vibration)channel.setVibrationPattern(vibrationPattern(intensity));manager.createNotificationChannel(channel);}
    static boolean notificationPermission(Context context){if(Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return false;NotificationManager manager=context.getSystemService(NotificationManager.class);return manager!=null&&manager.areNotificationsEnabled();}
    static String channelName(String cat){switch(cat){case "due_advance":return "Cobranças · aviso antecipado";case "due_one_day":return "Cobranças · um dia antes";case "due_today":return "Cobranças · no dia";case "price":return "Alterações de preço";default:return "Teste de notificações";}}
    static String channelId(String cat,String sound,boolean soundOn,boolean vibrate,String mode){return "gr_"+cat+"_"+sound+"_"+(soundOn?"s1":"s0")+"_"+(vibrate?mode.replaceAll("[^A-Za-z0-9]",""):"v0");}
    static int soundResource(String key){switch(key){case "neon_pulse":return R.raw.neon_pulse;case "coin_chime":return R.raw.coin_chime;case "sino_suave":return R.raw.sino_suave;case "digital_ping":return R.raw.digital_ping;default:return R.raw.radar_classico;}}
    static String soundLabel(String key){switch(key){case "neon_pulse":return "Neon Pulse";case "coin_chime":return "Toque de Moeda";case "sino_suave":return "Sino Suave";case "digital_ping":return "Digital Ping";default:return "Radar Clássico";}}
    static String[] soundKeys(){return TYPES.clone();}
    static long[] vibrationPattern(String mode){switch(mode){case "Curta":return new long[]{0,120};case "Mais intensa":return new long[]{0,450,100,450,100,450};default:return new long[]{0,260,120,260};}}
    static boolean sameDay(Calendar date,long now){Calendar today=Calendar.getInstance();startOfDay(today);Calendar copy=(Calendar)date.clone();startOfDay(copy);return today.getTimeInMillis()==copy.getTimeInMillis();}
    static int daysRemaining(String date,long now){try{LocalDate today=java.time.Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate();return (int)ChronoUnit.DAYS.between(today,LocalDate.parse(date));}catch(Exception ignored){return -1;}}
    private static int alarmRequestCode(String id,int type){return 3000+Math.floorMod((id+"|"+type).hashCode(),1_000_000);}
    private static PendingIntent pendingAlarm(Context context,String id,int type,int flags){Intent intent=new Intent(context,ReminderReceiver.class).setAction("br.com.gastoradar.action.REMINDER").setData(Uri.parse("gastoradar://reminder/"+Uri.encode(id)+"/"+type));return PendingIntent.getBroadcast(context,alarmRequestCode(id,type),intent,flags|PendingIntent.FLAG_IMMUTABLE);}
    private static void cancelLegacyAlarm(Context context,String id){try{PendingIntent old=PendingIntent.getBroadcast(context,id.hashCode(),new Intent(context,ReminderReceiver.class),PendingIntent.FLAG_NO_CREATE|PendingIntent.FLAG_IMMUTABLE);if(old!=null){context.getSystemService(AlarmManager.class).cancel(old);old.cancel();}}catch(Exception ignored){}}
    private static JSONObject findSub(SharedPreferences p,String id){try{JSONArray a=new JSONArray(p.getString("subs","[]"));for(int i=0;i<a.length();i++){JSONObject s=a.optJSONObject(i);if(s!=null&&id.equals(s.optString("id")))return s;}}catch(Exception ignored){}return null;}
    private static Calendar parseDate(String date){try{Calendar c=Calendar.getInstance();c.setTime(new SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(PaymentLedger.normalize(date)));startOfDay(c);return c;}catch(Exception ignored){return null;}}
    private static void advance(Calendar date,JSONObject sub,int cycleDay,int originalDay){BillingSchedule.advance(date,sub.optString("freq","Mensal"),sub.optInt("days",30),cycleDay,originalDay);}
    private static void startOfDay(Calendar c){c.set(Calendar.HOUR_OF_DAY,0);c.set(Calendar.MINUTE,0);c.set(Calendar.SECOND,0);c.set(Calendar.MILLISECOND,0);}
    private static String formatDate(Calendar c){return new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(c.getTime());}
    private static String money(Context context,double n){return NumberFormat.getCurrencyInstance(new Locale("pt","BR")).format(n);}
    private static SharedPreferences prefs(Context context){return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE);}
}
