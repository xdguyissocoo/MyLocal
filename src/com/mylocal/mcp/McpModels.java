package com.mylocal.mcp;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class McpModels {
    public static class ToolInfo {
        public String serverId;
        public String serverName;
        public String name;
        public String description;
        public JSONObject inputSchema;
        public JSONObject annotations;

        public JSONObject properties() {
            return inputSchema == null ? null : inputSchema.optJSONObject("properties");
        }

        public List<String> requiredParams() {
            List<String> out = new ArrayList<String>();
            if (inputSchema != null) {
                JSONArray r = inputSchema.optJSONArray("required");
                if (r != null) for (int i = 0; i < r.length(); i++) {
                    String s = r.optString(i);
                    if (s != null && !s.isEmpty()) out.add(s);
                }
            }
            return out;
        }

        public String paramSummary() {
            JSONObject props = properties();
            if (props == null || props.length() == 0) return "no parameters";
            List<String> req = requiredParams();
            StringBuilder sb = new StringBuilder();
            Iterator<String> it = props.keys();
            int count = 0;
            while (it.hasNext()) {
                String k = it.next();
                JSONObject p = props.optJSONObject(k);
                String type = p != null ? p.optString("type", "any") : "any";
                boolean isReq = req.contains(k);
                if (sb.length() > 0) sb.append(", ");
                sb.append(k).append(isReq ? "*" : "").append(": ").append(type);
                count++;
                if (count >= 8) { sb.append(", …"); break; }
            }
            return sb.toString();
        }

        public boolean isReadOnlyOrSafe() {
            if (annotations != null) {
                if (annotations.optBoolean("destructiveHint", false)) return false;
                if (annotations.optBoolean("readOnlyHint", false)) return true;
            }
            String n = name == null ? "" : name.toLowerCase();
            String[] mutating = {"delete", "remove", "create", "write", "update", "send", "post", "upload", "execute", "exec", "run_command", "shell", "move", "set_", "drop_", "kill"};
            for (String m : mutating) {
                if (n.startsWith(m + "_") || n.equals(m)) return false;
            }
            if (annotations != null && annotations.optBoolean("readOnlyHint", false)) return true;
            String[] safeHints = {"get", "search", "find", "read", "list", "query", "fetch", "weather", "calc", "convert", "translate", "time", "lookup", "random", "hash", "encode", "decode", "check", "info", "status", "sum", "add_numbers", "multiply", "divide", "math", "calculate", "hello", "echo", "ping"};
            for (String s : safeHints) {
                if (n.contains(s)) return true;
            }
            return false;
        }
    }

    public static class ResourceInfo {
        public String serverId;
        public String serverName;
        public String uri;
        public String name;
        public String description;
        public String mimeType;
    }

    public static class PromptInfo {
        public String serverId;
        public String serverName;
        public String name;
        public String description;
        public JSONArray arguments;

        public String argumentsSummary() {
            if (arguments == null || arguments.length() == 0) return "no arguments";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arguments.length(); i++) {
                JSONObject a = arguments.optJSONObject(i);
                if (a == null) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(a.optString("name")).append(a.optBoolean("required", false) ? "*" : "");
            }
            return sb.toString();
        }
    }

    public static class ImageBlock {
        public String mimeType;
        public String base64;
        public ImageBlock(String mimeType, String base64) { this.mimeType = mimeType; this.base64 = base64; }
    }

    private static String safePretty(JSONObject o) {
        try { return o.toString(2); } catch (Exception e) { return o.toString(); }
    }

    public static class ToolResult {
        public String text = "";
        public boolean isError = false;
        public List<ImageBlock> images = new ArrayList<ImageBlock>();
        public JSONObject structuredContent;
        public JSONObject raw;
        public String serverName = "";
        public String toolName = "";

        public String displayText() {
            StringBuilder sb = new StringBuilder();
            if (text != null && !text.trim().isEmpty()) sb.append(text.trim());
            if (structuredContent != null) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("structuredContent: ").append(safePretty(structuredContent));
            }
            if (sb.length() == 0 && images.size() > 0) {
                sb.append("Received ").append(images.size()).append(" image(s) from the tool.");
            }
            if (sb.length() == 0 && raw != null) {
                sb.append(safePretty(raw));
            }
            return sb.length() == 0 ? "(Tool returned an empty result)" : sb.toString();
        }
    }
}
