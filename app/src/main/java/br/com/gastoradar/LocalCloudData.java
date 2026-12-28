package br.com.gastoradar;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * Snapshot/merge adapter for the existing local JSON model.
 * Local storage remains authoritative on failure.
 *
 * Tombstones: deleted record ids are persisted per collection so that a
 * locally deleted record never reappears after a cloud+local merge.
 * The payload carries a "_deleted" map: { collection: [id1, id2, ...] }.
 */
final class LocalCloudData {
    private static final String[] JSON_KEYS={"subs","radar","opportunities","snapshots","expense_events","calendar_payments","alternatives","assistant_history","dismissed_waste","imported_patterns","manual_expenses","manual_expense_payments","expense_changes","savings_goals"};
    private static final String[] BOOLEAN_KEYS={"reminders","notify_first_reminder","notify_five_days","notify_due_today","notify_price_drop","notify_trial_end","notification_sound_enabled","notification_vibration"};
    private static final String[] INTEGER_KEYS={"reminder_hour","reminder_minute","reminder_advance_days"};
    private static final String[] STRING_KEYS={"monthlyBudget","notification_sound","vibration_mode","accent","profile_name","custom_categories","category_budgets"};
    private static final String TOMBSTONES_KEY="_deleted_tombstones";
    private LocalCloudData(){}

    /** Persisted tombstones per collection: { collection: [id, ...] }. */
    static JSONObject tombstones(Context context){
        SharedPreferences p=context.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE);
        try{return new JSONObject(p.getString(TOMBSTONES_KEY,"{}"));}catch(Exception ignored){return new JSONObject();}
    }

    static void recordDeletion(Context context,String collection,String id){
        if(collection==null||id==null||id.isEmpty())return;
        SharedPreferences p=context.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE);
        try{
            JSONObject t=new JSONObject(p.getString(TOMBSTONES_KEY,"{}"));
            JSONArray ids=t.optJSONArray(collection);
            if(ids==null)ids=new JSONArray();
            boolean already=false;for(int i=0;i<ids.length();i++)if(id.equals(ids.optString(i))){already=true;break;}
            if(!already){ids.put(id);t.put(collection,ids);p.edit().putString(TOMBSTONES_KEY,t.toString()).apply();}
        }catch(Exception ignored){}
    }

    static JSONObject capture(Context context){
        JSONObject out=new JSONObject(),data=new JSONObject(),settings=new JSONObject();SharedPreferences p=context.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE),activity=activityPrefs(context);
        try{
            for(String key:JSON_KEYS){String raw=p.getString(key,key.equals("snapshots")?"{}":"[]");Object value=key.equals("snapshots")?new JSONObject(raw):new JSONArray(raw);if(key.equals("subs"))stripDeviceImagePaths((JSONArray)value);data.put(key,value);}
            data.put("monthlyBudget",p.getString("monthlyBudget","0"));
            for(String key:BOOLEAN_KEYS)if(p.contains(key))settings.put(key,p.getBoolean(key,false));
            for(String key:INTEGER_KEYS)if(p.contains(key))settings.put(key,p.getInt(key,0));
            for(String key:STRING_KEYS)if(p.contains(key))settings.put(key,p.getString(key,""));
            settings.put("theme",activity.getString("theme","Sistema"));
            out.put("schema_version",1);out.put("data",data);out.put("settings",settings);out.put("updated_at",System.currentTimeMillis());
            out.put("_deleted",tombstones(context));
        }catch(Exception ignored){}
        return out;
    }

    static JSONObject merge(JSONObject cloud,JSONObject local){
        JSONObject result=copy(cloud);if(local!=null){Iterator<String> keys=local.keys();while(keys.hasNext()){String key=keys.next();try{if(!key.equals("data")&&!key.equals("settings"))result.put(key,local.get(key));}catch(Exception ignored){}}}
        try{
            JSONObject oldData=cloud==null?new JSONObject():cloud.optJSONObject("data");if(oldData==null)oldData=new JSONObject();JSONObject newData=local==null?new JSONObject():local.optJSONObject("data");if(newData==null)newData=new JSONObject();JSONObject mergedData=mergeObject(oldData,newData);
            JSONObject cloudDeleted=cloud==null?new JSONObject():cloud.optJSONObject("_deleted");if(cloudDeleted==null)cloudDeleted=new JSONObject();JSONObject localDeleted=local==null?new JSONObject():local.optJSONObject("_deleted");if(localDeleted==null)localDeleted=new JSONObject();
            for(String key:JSON_KEYS){
                JSONArray tombCloud=deletedIds(cloudDeleted,key);JSONArray tombLocal=deletedIds(localDeleted,key);
                if("snapshots".equals(key)){mergedData.put(key,mergeObject(oldData.optJSONObject(key),newData.optJSONObject(key)));}
                else mergedData.put(key,mergeArray(oldData.optJSONArray(key),newData.optJSONArray(key),key,tombCloud,tombLocal));
            }
            result.put("data",mergedData);
            JSONObject oldSettings=cloud==null?new JSONObject():cloud.optJSONObject("settings");JSONObject newSettings=local==null?new JSONObject():local.optJSONObject("settings");result.put("settings",mergeObject(oldSettings,newSettings));
            result.put("_deleted",mergeDeleted(cloudDeleted,localDeleted));
            result.put("schema_version",1);result.put("updated_at",System.currentTimeMillis());
        }catch(Exception ignored){}
        return result;
    }

    static void apply(Context context,JSONObject payload){
        if(payload==null)return;SharedPreferences local=context.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE);JSONObject data=payload.optJSONObject("data"),settings=payload.optJSONObject("settings");if(data==null)data=new JSONObject();if(settings==null)settings=new JSONObject();
        // Persist tombstones received from the cloud so deleted records stay deleted locally.
        try{JSONObject deleted=payload.optJSONObject("_deleted");if(deleted!=null){SharedPreferences.Editor e=local.edit();e.putString(TOMBSTONES_KEY,deleted.toString());e.apply();}}catch(Exception ignored){}
        // Restore image paths that are intentionally device-local and are never uploaded.
        try{JSONArray mergedSubs=data.optJSONArray("subs"),oldSubs=new JSONArray(local.getString("subs","[]"));if(mergedSubs!=null){java.util.HashMap<String,String> paths=new java.util.HashMap<>();for(int i=0;i<oldSubs.length();i++){JSONObject s=oldSubs.optJSONObject(i);if(s!=null&&!s.optString("iconPath").isEmpty())paths.put(s.optString("id"),s.optString("iconPath"));}for(int i=0;i<mergedSubs.length();i++){JSONObject s=mergedSubs.optJSONObject(i);if(s!=null&&paths.containsKey(s.optString("id")))s.put("iconPath",paths.get(s.optString("id")));}}}catch(Exception ignored){}
        SharedPreferences.Editor edit=local.edit();
        try{for(String key:JSON_KEYS){Object value=data.opt(key);if(value instanceof JSONObject||value instanceof JSONArray)edit.putString(key,value.toString());}if(data.has("monthlyBudget"))edit.putString("monthlyBudget",data.optString("monthlyBudget","0"));
            for(String key:BOOLEAN_KEYS)if(settings.has(key))edit.putBoolean(key,settings.optBoolean(key));
            for(String key:INTEGER_KEYS)if(settings.has(key))edit.putInt(key,settings.optInt(key));
            for(String key:STRING_KEYS)if(settings.has(key))edit.putString(key,settings.optString(key));
            edit.apply();if(settings.has("theme"))activityPrefs(context).edit().putString("theme",settings.optString("theme","Sistema")).apply();
        }catch(Exception ignored){}
    }

    static int recordCount(JSONObject payload){if(payload==null)return 0;JSONObject data=payload.optJSONObject("data");return data==null?0:count(data,"subs")+count(data,"calendar_payments")+count(data,"expense_events")+count(data,"opportunities")+count(data,"alternatives")+count(data,"manual_expenses")+count(data,"manual_expense_payments")+count(data,"savings_goals");}
    private static int count(JSONObject data,String key){JSONArray a=data.optJSONArray(key);return a==null?0:a.length();}
    private static SharedPreferences activityPrefs(Context context){return context instanceof android.app.Activity?((android.app.Activity)context).getPreferences(Context.MODE_PRIVATE):context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE);}
    private static void stripDeviceImagePaths(JSONArray subs){for(int i=0;i<subs.length();i++){JSONObject s=subs.optJSONObject(i);if(s!=null)s.remove("iconPath");}}
    private static JSONObject copy(JSONObject source){if(source==null)return new JSONObject();try{return new JSONObject(source.toString());}catch(Exception e){return new JSONObject();}}
    private static JSONObject mergeObject(JSONObject base,JSONObject incoming){JSONObject merged=copy(base);if(incoming!=null){Iterator<String> keys=incoming.keys();while(keys.hasNext()){String key=keys.next();try{Object current=merged.opt(key),next=incoming.get(key);if(current instanceof JSONObject&&next instanceof JSONObject)merged.put(key,mergeObject((JSONObject)current,(JSONObject)next));else merged.put(key,next);}catch(Exception ignored){}}}return merged;}
    private static JSONArray mergeArray(JSONArray cloud,JSONArray local,String key,JSONArray tombCloud,JSONArray tombLocal){LinkedHashMap<String,Object> records=new LinkedHashMap<>();addRecords(records,cloud,key,tombCloud);addRecords(records,local,key,tombLocal);JSONArray result=new JSONArray();for(Object value:records.values())result.put(value);return result;}
    private static void addRecords(LinkedHashMap<String,Object> out,JSONArray array,String collection,JSONArray tombstones){if(array==null)return;for(int i=0;i<array.length();i++){Object value=array.opt(i);String id=stableId(value,collection);if(id==null)continue;if(isTombstoned(tombstones,id))continue;out.put(id,value);}}
    private static boolean isTombstoned(JSONArray tombstones,String id){if(tombstones==null)return false;for(int i=0;i<tombstones.length();i++){try{if(id.equals(tombstones.optString(i)))return true;}catch(Exception ignored){}}return false;}
    private static JSONArray deletedIds(JSONObject deleted,String collection){if(deleted==null)return new JSONArray();return deleted.optJSONArray(collection)==null?new JSONArray():deleted.optJSONArray(collection);}
    private static JSONObject mergeDeleted(JSONObject cloudDeleted,JSONObject localDeleted){JSONObject merged=copy(cloudDeleted);if(localDeleted!=null){Iterator<String> keys=localDeleted.keys();while(keys.hasNext()){String key=keys.next();try{JSONArray cur=merged.optJSONArray(key);if(cur==null)cur=new JSONArray();JSONArray inc=localDeleted.optJSONArray(key);if(inc!=null)for(int i=0;i<inc.length();i++){String id=inc.optString(i);boolean already=false;for(int j=0;j<cur.length();j++)if(id.equals(cur.optString(j))){already=true;break;}if(!already)cur.put(id);}merged.put(key,cur);}catch(Exception ignored){}}}return merged;}
    private static String stableId(Object value,String collection){if(value instanceof JSONObject){JSONObject o=(JSONObject)value;String id=o.optString("id","");if(!id.isEmpty())return id;String charge=o.optString("chargeId","");if(!charge.isEmpty())return charge;String sub=o.optString("subId","");String date=o.optString("date","");if(collection.equals("calendar_payments")&&!sub.isEmpty()&&!date.isEmpty())return sub+"@"+date;if(collection.equals("expense_events"))return o.optString("type","")+"|"+o.optString("name","")+"|"+o.optString("date","");if(collection.equals("opportunities"))return sub+"|"+o.optString("name","")+"|"+o.optString("date","");if(collection.equals("assistant_history"))return o.optString("role","")+"|"+o.optString("text","")+"|"+o.optString("date","");return o.toString();}return String.valueOf(value);}
}
