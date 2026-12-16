package br.com.gastoradar;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Minimal Spotify Authorization Code with PKCE client. No client secret is used on-device. */
final class SpotifyOAuth {
    static final String REDIRECT_URI = "gastoradar://oauth/spotify";
    private static final String KEY_ALIAS = "gasto_radar_spotify_tokens_v1";
    private static final String STORE = "gasto_radar_secure";
    private static final String PENDING = "spotify_pending";
    private static final String VERIFIER = "spotify_verifier_enc";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Result { void success(String displayName, String product); void failure(String message); }

    private SpotifyOAuth() {}

    static void start(Context context, String clientId) throws Exception {
        String verifier = randomString(64);
        String state = randomString(32);
        String challenge = Base64.encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        android.content.SharedPreferences p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        p.edit().putString(PENDING, state).putString(VERIFIER, encrypt(context, verifier)).apply();
        Uri auth = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
                .appendQueryParameter("client_id", clientId.trim())
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("scope", "user-read-private")
                .appendQueryParameter("state", state)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("code_challenge", challenge).build();
        Intent browser = new Intent(Intent.ACTION_VIEW, auth);
        context.startActivity(browser);
    }

    static boolean isCallback(Intent intent) {
        Uri u = intent == null ? null : intent.getData();
        return u != null && "gastoradar".equals(u.getScheme()) && "oauth".equals(u.getHost()) && "/spotify".equals(u.getPath());
    }

    static void handleCallback(Context context, Intent intent, String clientId, Result result) {
        Uri u = intent == null ? null : intent.getData();
        if (u == null) return;
        android.content.SharedPreferences p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        String expected = p.getString(PENDING, "");
        String received = u.getQueryParameter("state");
        if (expected.isEmpty() || received == null || !expected.equals(received)) {
            clearPending(p); result.failure("Não foi possível validar o retorno seguro do Spotify. Tente novamente."); return;
        }
        String providerError = u.getQueryParameter("error");
        if (providerError != null) {
            clearPending(p); result.failure("Autorização cancelada ou recusada no Spotify."); return;
        }
        String code = u.getQueryParameter("code");
        String encryptedVerifier = p.getString(VERIFIER, "");
        clearPending(p);
        if (code == null || encryptedVerifier.isEmpty()) { result.failure("O Spotify não retornou o código de autorização."); return; }
        final String verifier;
        try { verifier = decrypt(context, encryptedVerifier); }
        catch (Exception e) { result.failure("Não foi possível recuperar a validação temporária. Conecte novamente."); return; }
        IO.execute(() -> {
            try {
                JSONObject token = exchange(context, clientId, code, verifier);
                String access = token.getString("access_token");
                JSONObject profile = profile(access);
                token.put("profile_name", profile.optString("display_name", "Conta Spotify"));
                token.put("product", profile.optString("product", ""));
                token.put("profile_id", profile.optString("id", ""));
                context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString("spotify_token_bundle", encrypt(context, token.toString())).apply();
                MAIN.post(() -> result.success(token.optString("profile_name", "Conta Spotify"), token.optString("product", "")));
            } catch (Exception e) {
                MAIN.post(() -> result.failure("O Spotify não confirmou a conexão. Confira o Client ID e o Redirect URI configurados."));
            }
        });
    }

    static JSONObject savedProfile(Context context) {
        try {
            String value = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString("spotify_token_bundle", "");
            if (value.isEmpty()) return null;
            return new JSONObject(decrypt(context, value));
        } catch (Exception e) { return null; }
    }

    static boolean hasPending(Context context) { return !context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(PENDING, "").isEmpty(); }
    static void cancelPending(Context context) { clearPending(context.getSharedPreferences(STORE, Context.MODE_PRIVATE)); }

    static void disconnect(Context context) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().remove("spotify_token_bundle").apply();
    }

    private static JSONObject exchange(Context context, String clientId, String code, String verifier) throws Exception {
        String body = form("client_id", clientId) + "&" + form("grant_type", "authorization_code") + "&" +
                form("code", code) + "&" + form("redirect_uri", REDIRECT_URI) + "&" + form("code_verifier", verifier);
        HttpURLConnection c = (HttpURLConnection) new URL("https://accounts.spotify.com/api/token").openConnection();
        c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
        int status = c.getResponseCode();
        try (InputStream in = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream()) {
            String raw = read(in); if (status < 200 || status >= 300) throw new IllegalStateException(raw);
            return new JSONObject(raw);
        } finally { c.disconnect(); }
    }

    private static JSONObject profile(String accessToken) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.spotify.com/v1/me").openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setRequestProperty("Authorization", "Bearer " + accessToken);
        int status = c.getResponseCode();
        try (InputStream in = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream()) {
            String raw = read(in); if (status < 200 || status >= 300) throw new IllegalStateException(raw);
            return new JSONObject(raw);
        } finally { c.disconnect(); }
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return ""; ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n); return out.toString("UTF-8");
    }
    private static String form(String key, String value) throws Exception { return URLEncoder.encode(key, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8"); }
    private static String randomString(int length) {
        final char[] chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~".toCharArray();
        SecureRandom random = new SecureRandom(); StringBuilder out = new StringBuilder(length);
        for (int i = 0; i < length; i++) out.append(chars[random.nextInt(chars.length)]); return out.toString();
    }
    private static void clearPending(android.content.SharedPreferences p) { p.edit().remove(PENDING).remove(VERIFIER).apply(); }

    private static SecretKey key(Context context) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    private static String encrypt(Context context, String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key(context));
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)); byte[] iv = cipher.getIV();
        byte[] joined = new byte[iv.length + encrypted.length]; System.arraycopy(iv, 0, joined, 0, iv.length); System.arraycopy(encrypted, 0, joined, iv.length, encrypted.length);
        return Base64.encodeToString(joined, Base64.NO_WRAP);
    }
    private static String decrypt(Context context, String encoded) throws Exception {
        byte[] joined = Base64.decode(encoded, Base64.NO_WRAP); byte[] iv = new byte[12]; byte[] encrypted = new byte[joined.length - iv.length];
        System.arraycopy(joined, 0, iv, 0, iv.length); System.arraycopy(joined, iv.length, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key(context), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }
}
