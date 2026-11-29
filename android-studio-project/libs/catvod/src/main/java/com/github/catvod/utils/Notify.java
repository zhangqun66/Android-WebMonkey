package com.github.catvod.utils;

import android.text.TextUtils;
import android.widget.Toast;

import com.github.catvod.Runtime;

public class Notify {

    private Toast mToast;

    private static class Loader {
        static volatile Notify INSTANCE = new Notify();
    }

    private static Notify get() {
        return Loader.INSTANCE;
    }

    public static void show(String text) {
        Runtime.run(() -> get().makeText(text));
    }

    private void makeText(String message) {
        if (TextUtils.isEmpty(message)) return;
        if (mToast != null) mToast.cancel();
        mToast = Toast.makeText(Runtime.context(), message, Toast.LENGTH_LONG);
        mToast.show();
    }
}

