package com.corp.lab.app;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Checks for an app update and extracts the downloaded package.
 *
 * This is the vulnerability stages 1-2 target it (CWE-22, "Zip Slip" /
 * path traversal), kept deliberately simple and self-contained rather
 * than reusing a third-party update library, so the bug is easy to
 * point at:
 *
 *  - The ZIP is fetched over plain HTTP, from a URL that does not even
 *    need to resolve from the device itself (stage 1): with the
 *    global HTTP proxy pointed at `attacker`, mitmproxy's
 *    mitm_inject.py intercepts any request whose path contains
 *    "/update/" and answers directly, without ever connecting
 *    upstream (see ../../../ansible/files/attacker/mitm_inject.py).
 *  - Entries are meant to stay inside QUARANTINE_DIR (plain files:
 *    changelog, version string - never executed). The extraction
 *    code below builds the destination path from the entry's raw
 *    name with no containment check, so an entry named e.g.
 *    "../secondary-dexes/plugin.dex" escapes QUARANTINE_DIR and lands
 *    straight inside PLUGIN_DIR instead - the one directory
 *    PluginLoader actually treats as code (stage 2).
 */
final class UpdateChecker {

    private static final String UPDATE_URL = "http://update.corp-app.internal/update/latest.zip";

    private UpdateChecker() {
    }

    static void checkForUpdate(Context context) {
        try {
            byte[] zipBytes = download(UPDATE_URL);
            if (zipBytes == null) {
                Log.i("CorpApp", "update check: no package downloaded");
                return;
            }
            extract(context, zipBytes);
            Log.i("CorpApp", "update check: package extracted, restart the app to apply it");
        } catch (Exception e) {
            Log.e("CorpApp", "update check failed", e);
        }
    }

    private static byte[] download(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            int code = conn.getResponseCode();
            if (code != 200) {
                Log.i("CorpApp", "update check: http " + code);
                return null;
            }
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void extract(Context context, byte[] zipBytes) throws Exception {
        File quarantineDir = new File(context.getCodeCacheDir(), "update_staging");
        quarantineDir.mkdirs();

        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                // VULNERABLE: entry.getName() is attacker-controlled
                // and is used to build the destination path with no
                // sanitization (no check that the resolved path is
                // still inside quarantineDir). A ".." sequence in the
                // entry name walks the destination out of this
                // directory entirely.
                File outFile = new File(quarantineDir, entry.getName());
                if (!entry.isDirectory()) {
                    File parent = outFile.getParentFile();
                    if (parent != null) {
                        parent.mkdirs();
                    }
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            fos.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }
}
