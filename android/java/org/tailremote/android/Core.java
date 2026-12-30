package org.tailremote.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Core {
    static { System.loadLibrary("tailremote_android"); }

    private static native String command(String input);
    static native boolean allows(String origin, String target, String mode);
    static native byte[] fasterTouchScroll(byte[] script);
    private static native String decodeQr(byte[] pixels, int width, int height);

    static JSONObject object(Object... fields) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) result.put((String) fields[i], fields[i + 1]);
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
        return result;
    }

    private static JSONObject parse(String result) {
        try { return new JSONObject(result); }
        catch (JSONException | NullPointerException e) { return object("error", "command"); }
    }

    static JSONObject endpoint(String text) {
        return parse(command(object("op", "endpoint", "input", text).toString()));
    }

    static JSONObject scan(byte[] pixels, int width, int height) {
        return parse(decodeQr(pixels, width, height)).optJSONObject("value");
    }

    static JSONObject devices(JSONArray list, String action, String origin, String name) {
        return parse(command(object("op", "devices", "devices", list, "action", action,
                "origin", origin, "name", name, "now", System.currentTimeMillis()).toString()));
    }

    static String downloadName(String disposition, String fallback) {
        return parse(command(object("op", "download_name", "disposition", disposition,
                "fallback", fallback).toString())).optString("value", "download.bin");
    }
}
