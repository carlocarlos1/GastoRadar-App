package br.com.gastoradar;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Public CupomDescontos reader with a short local cache and small pages. */
final class CouponApi {
    interface Callback { void done(JSONObject result, String error, boolean fromCache); }
    static final String BASE="https://cupomdescontos.com/api/";
    private CouponApi(){}

    static void coupons(Context context,String query,String store,String category,String sort,int offset,Callback callback){
        coupons(context,query,store,category,sort,offset,false,callback);
    }
    static void coupons(Context context,String query,String store,String category,String sort,int offset,boolean force,Callback callback){
        Uri.Builder b=Uri.parse(BASE+"coupons").buildUpon().appendQueryParameter("limit","20").appendQueryParameter("offset",Integer.toString(Math.max(0,Math.min(1000,offset)))).appendQueryParameter("sort",sort);
        if(query!=null&&query.trim().length()>=2)b.appendQueryParameter("q",query.trim().substring(0,Math.min(60,query.trim().length())));
        if(store!=null&&!store.isEmpty())b.appendQueryParameter("store",store);
        if(category!=null&&!category.isEmpty())b.appendQueryParameter("category",category);
        request(context,b.build().toString(),"coupon_cache_",force,callback);
    }
    static void stores(Context context,String query,Callback callback){stores(context,query,0,callback);}
    static void stores(Context context,String query,int offset,Callback callback){
        Uri.Builder b=Uri.parse(BASE+"stores").buildUpon().appendQueryParameter("limit","100").appendQueryParameter("offset",Integer.toString(Math.max(0,offset)));
        if(query!=null&&query.trim().length()>=2)b.appendQueryParameter("q",query.trim().substring(0,Math.min(60,query.trim().length())));
        request(context,b.build().toString(),"store_cache_",false,callback);
    }
    private static void request(Context context,String url,String prefix,boolean force,Callback callback){
        new Thread(()->{
            JSONObject result=null;String error=null;boolean cached=false;
            String key=prefix+Integer.toHexString(url.hashCode());SharedPreferences prefs=context.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE);
            try{
                long fetched=prefs.getLong(key+"_time",0);String old=prefs.getString(key,"");
                if(!force&&!old.isEmpty()&&System.currentTimeMillis()-fetched<5*60*1000L){result=new JSONObject(old);cached=true;}
                else{
                    HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setRequestMethod("GET");c.setConnectTimeout(10000);c.setReadTimeout(15000);c.setRequestProperty("Accept","application/json");c.setRequestProperty("User-Agent","GastoRadar-Android/2.0");
                    int code=c.getResponseCode();InputStream in=code>=200&&code<300?c.getInputStream():c.getErrorStream();ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);in.close();String json=out.toString("UTF-8");c.disconnect();
                    if(code<200||code>=300)throw new Exception(code==429?"A fonte limitou temporariamente as consultas. Tente novamente em um minuto.":"A fonte respondeu com erro HTTP "+code+".");
                    result=new JSONObject(json);prefs.edit().putString(key,json).putLong(key+"_time",System.currentTimeMillis()).apply();
                }
            }catch(Exception e){error=e.getMessage()==null?"Não foi possível carregar a fonte de cupons.":e.getMessage();if(!prefs.getString(key,"").isEmpty())try{result=new JSONObject(prefs.getString(key,""));cached=true;}catch(Exception ignored){}}
            JSONObject finalResult=result;String finalError=error;boolean finalCached=cached;
            android.os.Handler h=new android.os.Handler(context.getMainLooper());h.post(()->callback.done(finalResult,finalError,finalCached));
        }).start();
    }
}
