package com.corp.lab.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Session storage for the corporate login (stage 4 / C4 of the
 * scenario: insecure data storage).
 *
 * Intentionally weak on purpose, for the lab:
 *  - Plaintext, unencrypted SharedPreferences file "auth.xml".
 *  - No expiry, no refresh token - once issued, a token stays valid
 *    forever (matches api-server's own in-memory TOKENS dict, which
 *    never expires anything either).
 *
 * This is exactly the file the malicious-payload's Entry.run() reads
 * once it is loaded by PluginLoader - see that project's README for
 * how the two are wired together.
 */
final class TokenStore {

    private static final String PREFS_NAME = "auth";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_EMPLOYEE_ID = "employee_id";

    private TokenStore() {
    }

    static void save(Context context, String token, String employeeId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit()
                .putString(KEY_TOKEN, token)
                .putString(KEY_EMPLOYEE_ID, employeeId)
                .apply();
    }

    static String getToken(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TOKEN, null);
    }

    static String getEmployeeId(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_EMPLOYEE_ID, null);
    }
}
