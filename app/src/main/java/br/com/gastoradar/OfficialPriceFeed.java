package br.com.gastoradar;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads only the public Brazilian price pages explicitly listed below. No login, API key, or protection bypass. */
final class OfficialPriceFeed {
    static final long SUCCESS_TTL=24L*60*60*1000;
    static final long FAILURE_RETRY=4L*60*60*1000;
    static final long STALE_AFTER=30L*24*60*60*1000;
    static final class Price {
        final String key,service,plan,source;
        final double monthly;
        final long verifiedAt;
        Price(String key,String service,String plan,double monthly,long verifiedAt,String source){this.key=key;this.service=service;this.plan=plan;this.monthly=monthly;this.verifiedAt=verifiedAt;this.source=source;}
    }
    interface Callback { void done(Map<String,Price> prices,String message); }
    private static final class Source {final String key,name,plan,url;Source(String k,String n,String p,String u){key=k;name=n;plan=p;url=u;}}
    private static final Source[] SOURCES={
        new Source("netflix","Netflix","Plano com anúncios","https://www.netflix.com/br/n/3437D478-2"),
        new Source("spotify","Spotify","Premium Individual","https://www.spotify.com/br/premium/"),
        new Source("disney","Disney+","Padrão com anúncios","https://www.disneyplus.com/pt-br"),
        new Source("applemusic","Apple Music","Individual","https://www.apple.com/br/apple-music/")
    };
    private static final Object LOCK=new Object();
    private static boolean running=false;
    private static final ArrayList<Callback> WAITERS=new ArrayList<>();
    private OfficialPriceFeed(){}

    static boolean supports(String key){for(Source s:SOURCES)if(s.key.equals(key))return true;return false;}
    static String source(String key){for(Source s:SOURCES)if(s.key.equals(key))return s.url;return null;}
    static String plan(String key){for(Source s:SOURCES)if(s.key.equals(key))return s.plan;return "Plano inicial";}
    static long lastSuccess(Context context){return prefs(context).getLong("official_price_last_success",0);}
    static long lastAttempt(Context context){return prefs(context).getLong("official_price_last_attempt",0);}

    static Map<String,Price> read(Context context){HashMap<String,Price> out=new HashMap<>();SharedPreferences p=prefs(context);for(Source s:SOURCES){String raw=p.getString("official_price_"+s.key,"");if(raw.isEmpty())continue;try{JSONObject j=new JSONObject(raw);double amount=j.optDouble("monthly",0);long at=j.optLong("verifiedAt",0);if(amount>0&&Double.isFinite(amount))out.put(s.key,new Price(s.key,s.name,j.optString("plan",s.plan),amount,at,j.optString("source",s.url)));}catch(Exception ignored){}}return out;}

    static void refresh(Context context,boolean force,Callback callback){
        Context app=context.getApplicationContext();SharedPreferences p=prefs(app);long now=System.currentTimeMillis();
        if(!force&&now-lastSuccess(app)<SUCCESS_TTL&&!read(app).isEmpty()){if(callback!=null)callback.done(read(app),"");return;}
        if(!force&&lastSuccess(app)==0&&now-lastAttempt(app)<FAILURE_RETRY){if(callback!=null)callback.done(read(app),"A última consulta não encontrou preços confirmáveis. Tente novamente mais tarde.");return;}
        synchronized(LOCK){if(callback!=null)WAITERS.add(callback);if(running)return;running=true;}
        p.edit().putLong("official_price_last_attempt",now).apply();
        ExecutorService pool=Executors.newFixedThreadPool(SOURCES.length);AtomicInteger remaining=new AtomicInteger(SOURCES.length);AtomicInteger succeeded=new AtomicInteger(0);
        for(Source src:SOURCES)pool.execute(()->{try{double price=fetch(src);long at=System.currentTimeMillis();JSONObject j=new JSONObject();j.put("monthly",price);j.put("verifiedAt",at);j.put("plan",src.plan);j.put("source",src.url);prefs(app).edit().putString("official_price_"+src.key,j.toString()).apply();succeeded.incrementAndGet();}catch(Exception ignored){}finally{if(remaining.decrementAndGet()==0){pool.shutdown();long done=System.currentTimeMillis();SharedPreferences.Editor edit=prefs(app).edit();edit.putLong("official_price_last_attempt",done);if(succeeded.get()>0)edit.putLong("official_price_last_success",done);edit.apply();finish(app,succeeded.get());}}});
    }

    private static void finish(Context context,int successes){ArrayList<Callback> callbacks;synchronized(LOCK){running=false;callbacks=new ArrayList<>(WAITERS);WAITERS.clear();}Map<String,Price> values=read(context);String message=successes>0?"":"Não foi possível confirmar preços nas páginas oficiais agora. O último preço salvo foi mantido.";Handler h=new Handler(Looper.getMainLooper());for(Callback cb:callbacks)h.post(()->cb.done(values,message));}

    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("gasto_radar",Context.MODE_PRIVATE);}
    private static double fetch(Source source)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(source.url).openConnection();c.setRequestMethod("GET");c.setConnectTimeout(10000);c.setReadTimeout(15000);c.setInstanceFollowRedirects(true);c.setRequestProperty("Accept","text/html,application/xhtml+xml");c.setRequestProperty("Accept-Language","pt-BR,pt;q=0.9");c.setRequestProperty("User-Agent","GastoRadar Android/2.1 (public official pricing page reader)");
        int status=c.getResponseCode();if(status<200||status>=300){c.disconnect();throw new Exception("HTTP "+status);}InputStream in=c.getInputStream();ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n,total=0;while((n=in.read(buffer))!=-1){total+=n;if(total>3*1024*1024)throw new Exception("Página maior que o limite de leitura");bytes.write(buffer,0,n);}in.close();c.disconnect();String raw=bytes.toString("UTF-8");String text=Html.fromHtml(raw,Html.FROM_HTML_MODE_LEGACY).toString().replace('\u00a0',' ').replaceAll("\\s+"," ");double value=parsePrice(source.key,text);if(value<=0||!Double.isFinite(value))throw new Exception("Preço inicial não encontrado no conteúdo oficial");return value;
    }

    static double parsePrice(String key,String text){
        if(key.equals("netflix")){Matcher m=Pattern.compile("(?i)a partir de R\\$\\s*([0-9.]+,[0-9]{2})").matcher(text);if(m.find())return money(m.group(1));return 0;}
        if(key.equals("spotify")){int start=indexIgnoreCase(text,"Individual");if(start<0)return 0;int end=indexIgnoreCase(text.substring(start),"Universitário");String segment=end<0?text.substring(start):text.substring(start,start+end);Matcher m=Pattern.compile("(?i)(?:depois(?: é só|,? apenas)?\\s*)R\\$\\s*([0-9.]+,[0-9]{2})\\s*/\\s*m[eê]s").matcher(segment);if(m.find())return money(m.group(1));Matcher direct=Pattern.compile("(?i)R\\$\\s*([0-9.]+,[0-9]{2})\\s*/\\s*m[eê]s").matcher(segment);return direct.find()?money(direct.group(1)):0;}
        if(key.equals("disney")){int end=indexIgnoreCase(text,"Plano anual");String monthly=end<0?text:text.substring(0,end);Matcher m=Pattern.compile("(?i)R\\$\\s*([0-9.]+,[0-9]{2})\\s*/\\s*m[eê]s").matcher(monthly);double min=Double.MAX_VALUE;while(m.find())min=Math.min(min,money(m.group(1)));return min==Double.MAX_VALUE?0:min;}
        if(key.equals("applemusic")){int start=indexIgnoreCase(text,"Individual");if(start<0)return 0;int end=indexIgnoreCase(text.substring(start+"Individual".length()),"Família");int absoluteEnd=end<0?Math.min(text.length(),start+1200):Math.min(text.length(),start+"Individual".length()+end);String segment=text.substring(start,Math.max(start+1,absoluteEnd));Matcher m=Pattern.compile("(?i)R\\$\\s*([0-9.]+,[0-9]{2})\\s*(?:por\\s*)?m[eê]s").matcher(segment);return m.find()?money(m.group(1)):0;}
        return 0;
    }
    private static int indexIgnoreCase(String s,String needle){return s.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));}
    private static double money(String raw){try{return Double.parseDouble(raw.replace(".","").replace(',','.'));}catch(Exception e){return 0;}}
}
