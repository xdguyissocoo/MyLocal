package com.mylocal.plugins;

import org.json.JSONObject;

public class CustomConnector {
    public String id = "";
    public String name = "";
    public String description = "";
    public String urlTemplate = "";
    public String method = "GET";
    public String headers = "";      // lines of "Key: Value", supports {input}
    public String bodyTemplate = ""; // supports {input} (raw) and {input_json} (JSON-escaped)
    public String triggerWords = ""; // comma-separated keywords for auto matching
    public boolean autoEnabled = false;
    public String builtinKind = "";  // "", "weather", "wikipedia"
    public boolean enabled = true;

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("description", description);
            o.put("urlTemplate", urlTemplate);
            o.put("method", method);
            o.put("headers", headers);
            o.put("bodyTemplate", bodyTemplate);
            o.put("triggerWords", triggerWords);
            o.put("autoEnabled", autoEnabled);
            o.put("builtinKind", builtinKind);
            o.put("enabled", enabled);
        } catch (Exception ignored) {}
        return o;
    }

    public static CustomConnector fromJson(JSONObject o) {
        CustomConnector c = new CustomConnector();
        c.id = o.optString("id", "");
        c.name = o.optString("name", "");
        c.description = o.optString("description", "");
        c.urlTemplate = o.optString("urlTemplate", "");
        c.method = o.optString("method", "GET");
        c.headers = o.optString("headers", "");
        c.bodyTemplate = o.optString("bodyTemplate", "");
        c.triggerWords = o.optString("triggerWords", "");
        c.autoEnabled = o.optBoolean("autoEnabled", false);
        c.builtinKind = o.optString("builtinKind", "");
        c.enabled = o.optBoolean("enabled", true);
        return c;
    }
}
