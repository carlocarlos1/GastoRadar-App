package br.com.gastoradar;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native Google ID-token login exchanged for a Supabase Auth session. */
final class GoogleAuth {
    private static final String WEB_CLIENT_ID = "687620660822-cqi861vd8fp6j5snip83lppfg4h9kj4n.apps.googleusercontent.com";
    private static final Executor MAIN = command -> new Handler(Looper.getMainLooper()).post(command);
    private static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();

    interface Callback { void complete(Exception error); }
    private GoogleAuth() {}

    static void start(Activity activity, Callback callback) {
        try {
            String nonce = UUID.randomUUID().toString();
            String hashedNonce = sha256(nonce);
            GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(WEB_CLIENT_ID)
                    .setNonce(hashedNonce)
                    .build();
            GetCredentialRequest request = new GetCredentialRequest.Builder()
                    .addCredentialOption(option)
                    .build();
            CredentialManager manager = CredentialManager.create(activity);
            manager.getCredentialAsync(activity, request, null, MAIN,
                    new CredentialManagerCallback<GetCredentialResponse, androidx.credentials.exceptions.GetCredentialException>() {
                        @Override public void onResult(GetCredentialResponse result) {
                            try {
                                Credential credential = result.getCredential();
                                if (!(credential instanceof CustomCredential)
                                        || !GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
                                    callback.complete(new Exception("O Google não retornou uma credencial de login compatível."));
                                    return;
                                }
                                GoogleIdTokenCredential google = GoogleIdTokenCredential.createFrom(((CustomCredential) credential).getData());
                                NETWORK.execute(() -> {
                                    try {
                                        SupabaseClient.signInWithGoogle(activity, google.getIdToken(), nonce);
                                        MAIN.execute(() -> callback.complete(null));
                                    } catch (Exception e) {
                                        MAIN.execute(() -> callback.complete(e));
                                    }
                                });
                            } catch (Exception e) {
                                callback.complete(e);
                            }
                        }

                        @Override public void onError(androidx.credentials.exceptions.GetCredentialException e) {
                            callback.complete(new Exception(e.getMessage() == null ? "Login com Google cancelado ou indisponível." : e.getMessage(), e));
                        }
                    });
        } catch (Exception e) {
            callback.complete(e);
        }
    }

    static void clearCredentialState(Activity activity) {
        try {
            CredentialManager.create(activity).clearCredentialStateAsync(
                    new ClearCredentialStateRequest(), null, MAIN,
                    new CredentialManagerCallback<Void, ClearCredentialException>() {
                        @Override public void onResult(Void result) {}
                        @Override public void onError(ClearCredentialException error) {}
                    });
        } catch (Exception ignored) {}
    }

    private static String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        return hex.toString();
    }
}
