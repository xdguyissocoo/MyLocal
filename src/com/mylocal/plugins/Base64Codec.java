package com.mylocal.plugins;

import android.util.Base64;

public class Base64Codec {
    public static String encode(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    public static byte[] decode(String s) {
        if (s == null) return new byte[0];
        String clean = s.replaceAll("\\s+", "");
        return Base64.decode(clean, Base64.DEFAULT);
    }
}
