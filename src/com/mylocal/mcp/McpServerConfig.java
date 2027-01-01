package com.mylocal.mcp;

import org.json.JSONObject;

public class McpServerConfig {
    public String id;
    public String name;
    public String url;
    public String transport; // "auto", "http", "sse"
    public String authToken;
    public String customHeaders; // lines of "Key: Value"
    public boolean enabled = true;

    public McpServerConfig() {
        this.id = "srv_" + System.currentTimeMillis() + "_" + Math.abs((int)(Math.random() * 10000));
        this.name = "MCP Server";
        this.url = "";
        this.transport = "auto";
        this.authToken = "";
        this.customHeaders = "";
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("url", url);
            o.put("transport", transport);
            o.put("authToken", authToken == null ? "" : authToken);
            o.put("customHeaders", customHeaders == null ? "" : customHeaders);
            o.put("enabled", enabled);
        } catch (Exception ignored) {}
        return o;
    }

    public static McpServerConfig fromJson(JSONObject o) {
        McpServerConfig c = new McpServerConfig();
        c.id = o.optString("id", c.id);
        c.name = o.optString("name", "MCP Server");
        c.url = o.optString("url", "");
        c.transport = o.optString("transport", "auto");
        c.authToken = o.optString("authToken", "");
        c.customHeaders = o.optString("customHeaders", "");
        c.enabled = o.optBoolean("enabled", true);
        return c;
    }

    public String shortUrl() {
        if (url == null) return "";
        String u = url.replaceFirst("^https?://", "");
        return u.length() > 42 ? u.substring(0, 42) + "…" : u;
    }
}
