package com.corp.lab.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Method;

import dalvik.system.DexClassLoader;

/**
 * Scans PLUGIN_DIR for .dex files and executes them, with no
 * signature check, no allowlist and no integrity verification of any
 * kind (stage 3 / C1 & C6 of the scenario: insecure dynamic code
 * loading). This is run unconditionally on every process start (see
 * CorpApplication.onCreate), which is what turns "the student
 * restarts the app after the fake update" into "the dropped DEX
 * actually executes".
 *
 * Loaded classes are expected to expose:
 *   public static void run(android.content.Context context)
 * in a class named com.corp.lab.payload.Entry - see
 * ../../../../malicious-payload/README.md. No compile-time dependency
 * exists between this app and that project on purpose: a real
 * attacker would not have access to this app's source either.
 */
final class PluginLoader {

    private static final String PLUGIN_ENTRY_CLASS = "com.corp.lab.payload.Entry";
    private static final String PLUGIN_ENTRY_METHOD = "run";

    private PluginLoader() {
    }

    static void loadPlugins(Context context) {
        File pluginDir = new File(context.getCodeCacheDir(), "secondary-dexes");
        File[] files = pluginDir.listFiles();
        if (files == null) {
            return;
        }

        File optimizedDir = context.getDir("dex_opt", Context.MODE_PRIVATE);

        for (File f : files) {
            if (!f.getName().endsWith(".dex")) {
                continue;
            }
            Log.i("CorpApp", "PluginLoader: loading " + f.getName());
            try {
                DexClassLoader loader = new DexClassLoader(
                        f.getAbsolutePath(),
                        optimizedDir.getAbsolutePath(),
                        null,
                        context.getClassLoader());

                Class<?> entryClass = loader.loadClass(PLUGIN_ENTRY_CLASS);
                Method entryMethod = entryClass.getMethod(PLUGIN_ENTRY_METHOD, Context.class);
                entryMethod.invoke(null, context.getApplicationContext());

                Log.i("CorpApp", "PluginLoader: " + f.getName() + " executed");
            } catch (Throwable t) {
                // Broad catch is deliberate: this loader has no idea
                // what a dropped .dex actually contains, so any
                // failure in third-party code must not crash the host
                // app (that would be too easy to notice).
                Log.e("CorpApp", "PluginLoader: failed to run " + f.getName(), t);
            }
        }
    }
}
