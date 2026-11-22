package com.corp.lab.app;

import android.app.Application;

/**
 * Runs PluginLoader on every single process start - including the
 * restart that happens right after UpdateChecker has extracted a
 * (malicious) update package. This is stage 3 of the attack chain:
 * the student force-stopping/relaunching the app after "updating" is
 * what triggers execution.
 */
public class CorpApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        PluginLoader.loadPlugins(this);
    }
}
