package com.zyz4.gkme.input.usb;

import com.zyz4.gkme.log.GkLog;

/** Minimal logging shim so the ported driver code keeps its original call sites. */
public final class LimeLog {
    private static final String TAG = "GkmeUsb";

    private LimeLog() {
    }

    public static void info(String message) {
        GkLog.i(TAG, message);
    }

    public static void warning(String message) {
        GkLog.w(TAG, message);
    }

    public static void severe(String message) {
        GkLog.e(TAG, message);
    }
}
