package br.com.gastoradar;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.UUID;

/** Local-first ledger for household expenses; it contains no account or income fields. */
final class FinanceLedger {
    static final class Entry {
        String id=UUID.randomUUID().toString(),name="",kind="Variável",category="Outros",date="",frequency="Mensal";
        double amount;
        int installmentNumber=1,installmentCount=1;
        boolean active=true;
    }
    static final class Payment {
        String id="",entryId="",date="";
        double amount;
        long completedAt;
    }
    static final class Change {
        String id=UUID.randomUUID().toString(),entryId="",name="";
        double oldAmount,newAmount;
        long date;
    }

    private FinanceLedger() {}

    static JSONArray entriesToJson(ArrayList<Entry> entries) {
        JSONArray out=new JSONArray();
        for(Entry e:entries)try{JSONObject o=new JSONObject();o.put("id",e.id);o.put("name",e.name);o.put("kind",e.kind);o.put("category",e.category);o.put("date",e.date);o.put("frequency",e.frequency);o.put("amount",e.amount);o.put("installmentNumber",e.installmentNumber);o.put("installmentCount",e.installmentCount);o.put("active",e.active);out.put(o);}catch(Exception ignored){}
        return out;
    }
    static ArrayList<Entry> entriesFromJson(String raw) {
        ArrayList<Entry> out=new ArrayList<>();
        try{JSONArray data=new JSONArray(raw);for(int i=0;i<data.length();i++){JSONObject o=data.optJSONObject(i);if(o==null)continue;Entry e=new Entry();e.id=o.optString("id",e.id);e.name=o.optString("name");e.kind=o.optString("kind","Variável");e.category=o.optString("category","Outros");e.date=o.optString("date");e.frequency=o.optString("frequency","Mensal");e.amount=o.optDouble("amount");e.installmentNumber=Math.max(1,o.optInt("installmentNumber",1));e.installmentCount=Math.max(1,o.optInt("installmentCount",1));e.active=o.optBoolean("active",true);if(!e.name.isEmpty()&&e.amount>0)out.add(e);}}catch(Exception ignored){}
        return out;
    }
    static JSONArray paymentsToJson(ArrayList<Payment> payments) {
        JSONArray out=new JSONArray();
        for(Payment p:payments)try{JSONObject o=new JSONObject();o.put("id",p.id);o.put("entryId",p.entryId);o.put("date",p.date);o.put("amount",p.amount);o.put("completedAt",p.completedAt);out.put(o);}catch(Exception ignored){}
        return out;
    }
    static ArrayList<Payment> paymentsFromJson(String raw) {
        ArrayList<Payment> out=new ArrayList<>();
        try{JSONArray data=new JSONArray(raw);for(int i=0;i<data.length();i++){JSONObject o=data.optJSONObject(i);if(o==null)continue;Payment p=new Payment();p.id=o.optString("id");p.entryId=o.optString("entryId");p.date=o.optString("date");p.amount=o.optDouble("amount");p.completedAt=o.optLong("completedAt");if(!p.id.isEmpty()&&!p.entryId.isEmpty())out.add(p);}}catch(Exception ignored){}
        return out;
    }
    static JSONArray changesToJson(ArrayList<Change> changes) {
        JSONArray out=new JSONArray();
        for(Change c:changes)try{JSONObject o=new JSONObject();o.put("id",c.id);o.put("entryId",c.entryId);o.put("name",c.name);o.put("oldAmount",c.oldAmount);o.put("newAmount",c.newAmount);o.put("date",c.date);out.put(o);}catch(Exception ignored){}
        return out;
    }
    static ArrayList<Change> changesFromJson(String raw) {
        ArrayList<Change> out=new ArrayList<>();
        try{JSONArray data=new JSONArray(raw);for(int i=0;i<data.length();i++){JSONObject o=data.optJSONObject(i);if(o==null)continue;Change c=new Change();c.id=o.optString("id",c.id);c.entryId=o.optString("entryId");c.name=o.optString("name");c.oldAmount=o.optDouble("oldAmount");c.newAmount=o.optDouble("newAmount");c.date=o.optLong("date");if(!c.entryId.isEmpty()&&c.newAmount>c.oldAmount)out.add(c);}}catch(Exception ignored){}
        return out;
    }
}
