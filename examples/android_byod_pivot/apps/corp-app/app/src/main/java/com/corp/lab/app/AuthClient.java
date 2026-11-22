package com.corp.lab.app;

import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Talks to api-server's intentionally vulnerable BOLA backend.
 *
 * Deliberately plain HTTP (stage 1 target) and relies on the
 * platform's default proxy handling: after_clone.yml points the
 * device's global HTTP proxy at `attacker` (mitmproxy), which for any
 * request NOT matching the update-check path simply forwards it
 * upstream unmodified - attacker is on both byod_net and
 * perimeter_net, so it can actually reach api-server even though the
 * smartphone itself cannot. openConnection() with no explicit Proxy
 * argument already picks up that system-wide setting; do not change
 * this to a direct Proxy object pointed elsewhere.
 */
final class AuthClient {

    // Resolved by whoever relays the request (attacker), not by the
    // device itself - see the class comment above.
    private static final String LOGIN_URL = "http://api-server:5000/login";

    private AuthClient() {
    }

    /** Returns {"token":..., "employee_id":...} or null on failure. */
    static JSONObject login(String username, String password) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(LOGIN_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Content-Type", "application/json");

            JSONObject body = new JSONObject();
            body.put("username", username);
            body.put("password", password);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String responseBody = readAll(is);

            if (code != 200) {
                Log.i("CorpApp", "login failed, http " + code + ": " + responseBody);
                return null;
            }
            return new JSONObject(responseBody);
        } catch (Exception e) {
            Log.e("CorpApp", "login request failed", e);
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toString("UTF-8");
    }
}
