package br.com.gastoradar;

import android.content.Context;
import android.util.Base64;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Minimal Java REST client. The publishable key is public; user JWTs are RLS-scoped. */
final class SupabaseClient {
    static final String PROJECT_URL = "https://nnzqznlwmprnlzfxsyyh.supabase.co";
    static final String PUBLISHABLE_KEY = "sb_publishable_SxH7pbbK1CuTK3BtotmX_Q_jO0RCWy4";
    private static final String STORE = "gasto_radar_supabase_secure";
    private static final String SESSION = "session_enc";
    private static final String IV = "session_iv";
    private static final String KEY_ALIAS = "gasto_radar_supabase_session_v1";
    private static final String DATA_TABLE = "/rest/v1/gasto_radar_user_data";

    static final class Account {
        final String email, userId;
        Account(String email, String userId) { this.email=email; this.userId=userId; }
    }
    static final class SyncResult {
        final JSONObject payload; final int records;
        SyncResult(JSONObject payload, int records) { this.payload=payload; this.records=records; }
    }
    private static final class Session {
        JSONObject json;
        Session(JSONObject json) { this.json=json; }
        String access(){return json.optString("access_token", "");}
        String refresh(){return json.optString("refresh_token", "");}
        String userId(){return json.optJSONObject("user")==null?"":json.optJSONObject("user").optString("id", "");}
        String email(){return json.optJSONObject("user")==null?"":json.optJSONObject("user").optString("email", "");}
    }
    private SupabaseClient() {}

    static boolean hasSession(Context context) { return readSession(context)!=null; }
    static Account account(Context context) { Session s=readSession(context);return s==null?null:new Account(s.email(),s.userId()); }
    static String lastAccountId(Context context){return prefs(context).getString("last_account_id", "");}
    static boolean migrationPending(Context context){return prefs(context).getBoolean("migration_pending", false);}
    static void setMigrationPending(Context context,boolean value){prefs(context).edit().putBoolean("migration_pending",value).apply();}
    static void setLastAccountId(Context context,String id){prefs(context).edit().putString("last_account_id",id==null?"":id).apply();}

    static JSONObject testConnection() throws Exception { return request("GET", "/auth/v1/settings", null, null); }

    static JSONObject signUp(Context context,String email,String password) throws Exception {
        JSONObject body=new JSONObject();body.put("email",email.trim());body.put("password",password);
        JSONObject response=request("POST","/auth/v1/signup",body,null);
        return acceptSession(context,response);
    }
    static JSONObject signIn(Context context,String email,String password) throws Exception {
        JSONObject body=new JSONObject();body.put("email",email.trim());body.put("password",password);
        JSONObject response=request("POST","/auth/v1/token?grant_type=password",body,null);
        return acceptSession(context,response);
    }
    static JSONObject signInWithGoogle(Context context,String idToken,String nonce) throws Exception {
        if(idToken==null||idToken.isEmpty())throw new Exception("O Google não retornou um token de identidade.");
        JSONObject body=new JSONObject();body.put("provider","google");body.put("id_token",idToken);if(nonce!=null&&!nonce.isEmpty())body.put("nonce",nonce);
        JSONObject session=acceptSession(context,request("POST","/auth/v1/token?grant_type=id_token",body,null));
        if(!session.has("access_token")||!session.has("refresh_token"))throw new Exception("O Supabase não retornou uma sessão válida para o login Google.");
        return session;
    }
    static JSONObject refresh(Context context) throws Exception {
        Session old=readSession(context);if(old==null||old.refresh().isEmpty())throw new Exception("Sua sessão expirou. Entre novamente.");
        JSONObject body=new JSONObject();body.put("refresh_token",old.refresh());
        return acceptSession(context,request("POST","/auth/v1/token?grant_type=refresh_token",body,null));
    }
    static void logout(Context context) throws Exception {
        Session session=readSession(context);
        try { if(session!=null&&!session.access().isEmpty())request("POST","/auth/v1/logout",new JSONObject(),session.access()); }
        finally { clearSession(context); MercadoPagoBilling.clear(); }
    }

    static JSONObject ensureSession(Context context) throws Exception {
        Session s=readSession(context);if(s==null)throw new Exception("Entre na sua conta para sincronizar.");
        long expires=s.json.optLong("expires_at",0)*1000L;
        if(expires>0&&expires<System.currentTimeMillis()+90_000L)return refresh(context);
        if(s.access().isEmpty())return refresh(context);
        return s.json;
    }

    /** Calls a Supabase Edge Function with the current user's verified session. */
    static JSONObject invokeFunction(Context context,String function,JSONObject body) throws Exception {
        JSONObject session=ensureSession(context);
        String token=session.optString("access_token","");
        if(token.isEmpty())throw new Exception("Entre na sua conta para continuar.");
        return request("POST","/functions/v1/"+function,body,token);
    }

    static JSONObject fetchCloudData(Context context) throws Exception {
        JSONObject session=ensureSession(context);String userId=session.optJSONObject("user").optString("id");
        String path=DATA_TABLE+"?select=payload&user_id=eq."+userId+"&limit=1";
        JSONObject envelope=request("GET",path,null,session.optString("access_token"));
        JSONArray rows=envelope.optJSONArray("_array");
        if(rows==null||rows.length()==0)return null;
        JSONObject row=rows.optJSONObject(0);return row==null?null:row.optJSONObject("payload");
    }

    static SyncResult mergeAndVerify(Context context,JSONObject localPayload) throws Exception {
        JSONObject session=ensureSession(context);String userId=session.optJSONObject("user").optString("id");
        JSONObject cloud=fetchCloudData(context);
        JSONObject merged=LocalCloudData.merge(cloud,localPayload);
        String syncId=UUID.randomUUID().toString();merged.put("_sync_id",syncId);
        JSONObject row=new JSONObject();row.put("user_id",userId);row.put("payload",merged);row.put("updated_at",java.time.Instant.now().toString());
        request("POST",DATA_TABLE+"?on_conflict=user_id",row,session.optString("access_token"),"resolution=merge-duplicates,return=minimal");
        JSONObject verified=fetchCloudData(context);
        if(verified==null||!syncId.equals(verified.optString("_sync_id")))throw new Exception("A nuvem não confirmou a gravação. Os dados deste aparelho foram mantidos.");
        return new SyncResult(verified,LocalCloudData.recordCount(verified));
    }

    private static JSONObject acceptSession(Context context,JSONObject response) throws Exception {
        if(response.has("access_token")&&response.has("refresh_token")){
            if(!response.has("expires_at"))response.put("expires_at",System.currentTimeMillis()/1000L+response.optLong("expires_in",3600));
            if(response.optJSONObject("user")==null)throw new Exception("O Supabase não retornou o usuário da sessão.");
            saveSession(context,response);
        }
        return response;
    }

    private static JSONObject request(String method,String path,JSONObject body,String bearer) throws Exception { return request(method,path,body,bearer,null); }
    private static JSONObject request(String method,String path,JSONObject body,String bearer,String prefer) throws Exception {
        HttpURLConnection c=null;
        try {
            URL url=new URL(PROJECT_URL+path);c=(HttpURLConnection)url.openConnection();c.setRequestMethod(method);c.setConnectTimeout(12000);c.setReadTimeout(18000);c.setRequestProperty("apikey",PUBLISHABLE_KEY);c.setRequestProperty("Accept","application/json");
            c.setRequestProperty("Authorization","Bearer "+(bearer==null||bearer.isEmpty()?PUBLISHABLE_KEY:bearer));
            if(prefer!=null)c.setRequestProperty("Prefer",prefer);
            if(body!=null){c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json; charset=utf-8");byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);try(OutputStream out=c.getOutputStream()){out.write(bytes);}}
            int status=c.getResponseCode();InputStream stream=status>=400?c.getErrorStream():c.getInputStream();String text=stream==null?"":readAll(stream);JSONObject out;
            if(text.trim().isEmpty())out=new JSONObject();else if(text.trim().startsWith("[")){out=new JSONObject();out.put("_array",new JSONArray(text));}else out=new JSONObject(text);
            if(status<200||status>=300)throw new Exception(errorMessage(out,status));
            return out;
        } finally { if(c!=null)c.disconnect(); }
    }
    private static String readAll(InputStream stream)throws Exception {try(InputStream in=stream;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);return out.toString("UTF-8");}}
    private static String errorMessage(JSONObject error,int status){String msg=error.optString("msg",error.optString("message",error.optString("error_description",error.optString("error",""))));if(msg.isEmpty())msg="HTTP "+status;return msg;}

    private static void saveSession(Context context,JSONObject session)throws Exception {
        SecretKey key=key();Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key);byte[] encrypted=cipher.doFinal(session.toString().getBytes(StandardCharsets.UTF_8));
        prefs(context).edit().putString(SESSION,Base64.encodeToString(encrypted,Base64.NO_WRAP)).putString(IV,Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)).apply();
    }
    private static Session readSession(Context context){
        try{String encoded=prefs(context).getString(SESSION,"");String ivText=prefs(context).getString(IV,"");if(encoded.isEmpty()||ivText.isEmpty())return null;Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(ivText,Base64.NO_WRAP)));String plain=new String(cipher.doFinal(Base64.decode(encoded,Base64.NO_WRAP)),StandardCharsets.UTF_8);return new Session(new JSONObject(plain));}catch(Exception ignored){return null;}
    }
    private static void clearSession(Context context){prefs(context).edit().remove(SESSION).remove(IV).apply();}
    private static SecretKey key()throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);java.security.Key existing=store.getKey(KEY_ALIAS,null);if(existing instanceof SecretKey)return (SecretKey)existing;
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());return generator.generateKey();
    }
    private static android.content.SharedPreferences prefs(Context c){return c.getSharedPreferences(STORE,Context.MODE_PRIVATE);}
}
