package com.xjw.bilifix.in.core;

import android.content.Context;

/** The host's Application, for code that is handed no Context. */
public final class HostApplication {
    private static volatile Context application;

    private HostApplication() {
    }

    /** Returns null until the host has created it. */
    public static Context get() {
        Context current = application;
        if (current == null) {
            try {
                current = (Context) Class.forName("android.app.ActivityThread")
                        .getMethod("currentApplication").invoke(null);
                application = current;
            } catch (ReflectiveOperationException ignored) {
                // Callers treat null as "not ready yet".
            }
        }
        return current;
    }
}
