package co.tinode.tindroid.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import co.tinode.tindroid.TindroidApp;
import co.tinode.tindroid.account.Utils;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * HTTP client for the private auth-gate service (session & LiveKit group call token issuing).
 */
public final class GateApiClient {
    private static final String TAG = "GateApiClient";
    private static final String PREF_FILE = "private_im_gate";
    private static final String KEY_GATE_TOKEN = "gate_token";
    private static final String KEY_USERNAME = "gate_username";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build();

    private GateApiClient() {}

    public static class LiveKitSession {
        public final String token;
        public final String wsUrl;
        public final String room;
        public final String identity;

        LiveKitSession(String token, String wsUrl, String room, String identity) {
            this.token = token;
            this.wsUrl = wsUrl;
            this.room = room;
            this.identity = identity;
        }
    }

    public static String getGateBaseUrl(@NonNull Context context) {
        SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(context);
        String hostName = pref.getString(Utils.PREFS_HOST_NAME, TindroidApp.getDefaultHostName());
        boolean tls = pref.getBoolean(Utils.PREFS_USE_TLS, TindroidApp.getDefaultTLS());
        String scheme = tls ? "https" : "http";
        return scheme + "://" + hostName + "/api/gate";
    }

    public static void fetchAndStoreSessionAsync(@NonNull Context context,
                                                 @NonNull String username,
                                                 @NonNull String password) {
        final Context appCtx = context.getApplicationContext();
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                JSONObject payload = new JSONObject();
                payload.put("username", username);
                payload.put("password", password);

                Request req = new Request.Builder()
                        .url(getGateBaseUrl(appCtx) + "/session")
                        .post(RequestBody.create(payload.toString(), JSON))
                        .build();

                try (Response res = HTTP.newCall(req).execute()) {
                    if (!res.isSuccessful() || res.body() == null) {
                        Log.w(TAG, "Gate session request failed: HTTP " + res.code());
                        return;
                    }
                    JSONObject json = new JSONObject(res.body().string());
                    String token = json.optString("gateToken", "");
                    if (!TextUtils.isEmpty(token)) {
                        appCtx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                                .edit()
                                .putString(KEY_GATE_TOKEN, token)
                                .putString(KEY_USERNAME, username)
                                .apply();
                    }
                }
            } catch (Exception ex) {
                Log.w(TAG, "Unable to fetch gate session", ex);
            }
        });
    }

    @Nullable
    public static LiveKitSession fetchLiveKitToken(@NonNull Context context,
                                                     @NonNull String roomId,
                                                     @Nullable String displayName) throws IOException {
        SharedPreferences sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        String gateToken = sp.getString(KEY_GATE_TOKEN, null);
        if (TextUtils.isEmpty(gateToken)) {
            throw new IOException("Missing auth-gate session; please log out and sign in again.");
        }

        try {
            JSONObject payload = new JSONObject();
            payload.put("room", roomId);
            if (!TextUtils.isEmpty(displayName)) {
                payload.put("displayName", displayName);
            }

            Request req = new Request.Builder()
                    .url(getGateBaseUrl(context) + "/rtc-token")
                    .addHeader("Authorization", "Bearer " + gateToken)
                    .post(RequestBody.create(payload.toString(), JSON))
                    .build();

            try (Response res = HTTP.newCall(req).execute()) {
                if (!res.isSuccessful() || res.body() == null) {
                    throw new IOException("Failed to get room token: HTTP " + res.code());
                }
                JSONObject json = new JSONObject(res.body().string());
                String token = json.getString("token");
                String wsUrl = json.getString("wsUrl");
                String room = json.getString("room");
                String identity = json.optString("identity", "");
                return new LiveKitSession(token, wsUrl, room, identity);
            }
        } catch (IOException io) {
            throw io;
        } catch (Exception ex) {
            throw new IOException("Invalid auth-gate response", ex);
        }
    }

    public static void clearSession(@Nullable Context context) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply();
    }
}
