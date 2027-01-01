package com.mylocal.mcp;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class McpManager {
    private static McpManager instance;

    public static synchronized McpManager get(Context ctx) {
        if (instance == null) instance = new McpManager(ctx.getApplicationContext());
        return instance;
    }

    public static class ServerState {
        public volatile boolean connected = false;
        public volatile boolean connecting = false;
        public volatile String statusMessage = "Not connected";
        public volatile String serverName = "";
        public volatile String serverVersion = "";
        public volatile String transportUsed = "";
        public volatile String protocolVersion = "";
        public volatile long lastAttemptAt = 0;
        public volatile long lastConnectedAt = 0;
        public volatile List<McpModels.ToolInfo> tools = new ArrayList<McpModels.ToolInfo>();
        public volatile List<McpModels.ResourceInfo> resources = new ArrayList<McpModels.ResourceInfo>();
        public volatile List<McpModels.PromptInfo> prompts = new ArrayList<McpModels.PromptInfo>();
    }

    public interface ConnectCb { void onResult(boolean ok, String message, ServerState state); }
    public interface ToolCb { void onResult(McpModels.ToolResult result); }
    public interface TextCb { void onResult(boolean ok, String text); }
    public interface VoidCb { void run(); }

    private final Context appCtx;
    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final List<McpServerConfig> configs = new ArrayList<McpServerConfig>();
    private final Map<String, ServerState> states = new ConcurrentHashMap<String, ServerState>();
    private final Map<String, McpClient> clients = new ConcurrentHashMap<String, McpClient>();
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<String, Object>();

    private static final long PREWARM_FAILURE_COOLDOWN = 90_000L;

    private McpManager(Context ctx) {
        this.appCtx = ctx;
        this.prefs = ctx.getSharedPreferences("mcp_prefs", 0);
        loadConfigs();
    }

    // ================= SETTINGS =================

    public boolean isAutoToolsEnabled() { return prefs.getBoolean("auto_tools", true); }
    public void setAutoToolsEnabled(boolean v) { prefs.edit().putBoolean("auto_tools", v).apply(); }

    public boolean isLearnFromMcpEnabled() { return prefs.getBoolean("learn_from_mcp", true); }
    public void setLearnFromMcpEnabled(boolean v) { prefs.edit().putBoolean("learn_from_mcp", v).apply(); }

    // ================= CONFIG PERSISTENCE =================

    private File configFile() { return new File(appCtx.getFilesDir(), "mcp_servers.json"); }

    private synchronized void loadConfigs() {
        configs.clear();
        try {
            File f = configFile();
            if (f.exists()) {
                byte[] b = new byte[(int) f.length()];
                java.io.FileInputStream fis = new java.io.FileInputStream(f);
                int off = 0, n;
                while (off < b.length && (n = fis.read(b, off, b.length - off)) != -1) off += n;
                fis.close();
                JSONArray arr = new JSONArray(new String(b, "UTF-8"));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        McpServerConfig c = McpServerConfig.fromJson(o);
                        configs.add(c);
                        getState(c.id);
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    public synchronized void saveConfigs() {
        try {
            JSONArray arr = new JSONArray();
            for (McpServerConfig c : configs) arr.put(c.toJson());
            File f = configFile();
            File tmp = new File(appCtx.getFilesDir(), "mcp_servers.tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(arr.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            if (f.exists()) f.delete();
            tmp.renameTo(f);
        } catch (Exception ignored) {}
    }

    public static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.isEmpty()) return u;
        if (u.startsWith("http://") || u.startsWith("https://")) return u;
        String lower = u.toLowerCase(Locale.US);
        boolean local = lower.startsWith("localhost") || lower.startsWith("10.") || lower.startsWith("192.168.") || lower.startsWith("127.");
        return (local ? "http://" : "https://") + u;
    }

    public static boolean isValidHttpUrl(String url) {
        String u = normalizeUrl(url);
        if (u.isEmpty()) return false;
        try {
            java.net.URL parsed = new java.net.URL(u);
            return ("http".equals(parsed.getProtocol()) || "https".equals(parsed.getProtocol())) && parsed.getHost() != null && !parsed.getHost().isEmpty();
        } catch (Exception e) { return false; }
    }

    public synchronized List<McpServerConfig> listServers() {
        List<McpServerConfig> out = new ArrayList<McpServerConfig>();
        for (McpServerConfig c : configs) out.add(McpServerConfig.fromJson(c.toJson()));
        return out;
    }

    public synchronized McpServerConfig getServer(String id) {
        for (McpServerConfig c : configs) if (c.id.equals(id)) return McpServerConfig.fromJson(c.toJson());
        return null;
    }

    public McpServerConfig saveServer(McpServerConfig cfg) {
        cfg.url = normalizeUrl(cfg.url);
        boolean urlChanged = false;
        synchronized (this) {
            McpServerConfig existing = null;
            for (McpServerConfig c : configs) if (c.id.equals(cfg.id)) { existing = c; break; }
            if (existing != null) {
                urlChanged = !existing.url.equals(cfg.url) || !existing.transport.equals(cfg.transport)
                        || !safeEq(existing.authToken, cfg.authToken) || !safeEq(existing.customHeaders, cfg.customHeaders);
                int idx = configs.indexOf(existing);
                configs.set(idx, McpServerConfig.fromJson(cfg.toJson()));
            } else {
                configs.add(McpServerConfig.fromJson(cfg.toJson()));
            }
            getState(cfg.id);
            saveConfigs();
        }
        if (urlChanged) disconnectSync(cfg.id);
        return getServer(cfg.id);
    }

    private static boolean safeEq(String a, String b) { return (a == null ? "" : a).equals(b == null ? "" : b); }

    public void deleteServer(String id) {
        disconnectSync(id);
        synchronized (this) {
            for (int i = configs.size() - 1; i >= 0; i--) if (configs.get(i).id.equals(id)) configs.remove(i);
            saveConfigs();
        }
        states.remove(id);
        locks.remove(id);
    }

    public ServerState getState(String id) {
        ServerState st = states.get(id);
        if (st == null) {
            st = new ServerState();
            McpServerConfig c = getServer(id);
            if (c != null) st.serverName = c.name;
            states.put(id, st);
        }
        return st;
    }

    private Object lockFor(String id) {
        Object l = locks.get(id);
        if (l == null) {
            Object prev = locks.putIfAbsent(id, l = new Object());
            if (prev != null) l = prev;
        }
        return l;
    }

    // ================= CONNECTIONS =================

    private ServerState connectInternal(String serverId, boolean force) {
        Object lock = lockFor(serverId);
        synchronized (lock) {
            McpServerConfig cfg = getServer(serverId);
            ServerState st = getState(serverId);
            if (cfg == null) {
                st.connected = false; st.statusMessage = "Server was deleted";
                return st;
            }
            McpClient existing = clients.get(serverId);
            if (existing != null && existing.isConnected()) {
                st.connected = true;
                st.statusMessage = buildStatusLine(st);
                return st;
            }
            st.lastAttemptAt = System.currentTimeMillis();
            st.connecting = true;
            st.statusMessage = "Connecting to " + cfg.shortUrl() + "…";
            st.connected = false;

            McpClient client = null;
            try {
                client = new McpClient(cfg);
                client.connect();
                clients.put(serverId, client);

                List<McpModels.ToolInfo> tools = new ArrayList<McpModels.ToolInfo>();
                List<McpModels.ResourceInfo> resources = new ArrayList<McpModels.ResourceInfo>();
                List<McpModels.PromptInfo> prompts = new ArrayList<McpModels.PromptInfo>();

                try { tools = client.listTools(serverId, cfg.name); } catch (Exception ignored) {}
                try { resources = client.listResources(serverId, cfg.name); } catch (Exception ignored) {}
                try { prompts = client.listPrompts(serverId, cfg.name); } catch (Exception ignored) {}

                for (McpModels.ToolInfo t : tools) t.serverName = cfg.name;
                for (McpModels.ResourceInfo r : resources) r.serverName = cfg.name;
                for (McpModels.PromptInfo p : prompts) p.serverName = cfg.name;

                st.connected = true;
                st.connecting = false;
                st.serverName = (client.serverName != null && !client.serverName.isEmpty()) ? client.serverName : cfg.name;
                st.serverVersion = client.serverVersion;
                st.transportUsed = client.transportUsed;
                st.protocolVersion = client.protocolVersion;
                st.tools = tools;
                st.resources = resources;
                st.prompts = prompts;
                st.lastConnectedAt = System.currentTimeMillis();
                st.statusMessage = buildStatusLine(st);

                // Auto-improve default name using real serverInfo.name
                if ((cfg.name == null || cfg.name.isEmpty() || cfg.name.equals("MCP Server")) && client.serverName != null && !client.serverName.isEmpty()) {
                    McpServerConfig update = getServer(serverId);
                    update.name = client.serverName;
                    saveServer(update);
                    st.serverName = client.serverName;
                    for (McpModels.ToolInfo t : tools) t.serverName = client.serverName;
                }
                return st;
            } catch (Exception e) {
                if (client != null) { try { client.close(); } catch (Exception ignored) {} }
                clients.remove(serverId, client);
                st.connected = false;
                st.connecting = false;
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                if (msg.contains("Permission denied")) msg += " (INTERNET permission missing)";
                st.statusMessage = "Error: " + msg;
                return st;
            }
        }
    }

    private String buildStatusLine(ServerState st) {
        return "Connected · " + st.tools.size() + " tools, " + st.resources.size() + " resources, " + st.prompts.size() + " prompts"
                + (st.transportUsed != null && !st.transportUsed.isEmpty() ? " · " + st.transportUsed : "");
    }

    public void connectAsync(final String serverId, final ConnectCb cb) {
        pool.execute(new Runnable() { public void run() {
            ServerState st = connectInternal(serverId, true);
            final boolean ok = st.connected;
            final String msg = ok ? buildStatusLine(st) : st.statusMessage;
            mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(ok, msg, st); } });
        }});
    }

    public void connectAllEnabledAsync(final ConnectCb cb) {
        pool.execute(new Runnable() { public void run() {
            List<McpServerConfig> all = listServers();
            int okCount = 0, failCount = 0;
            for (McpServerConfig c : all) {
                if (!c.enabled) continue;
                ServerState st = connectInternal(c.id, false);
                if (st.connected) okCount++; else failCount++;
            }
            final boolean allOk = (failCount == 0);
            final String msg = "Connected to " + okCount + " MCP server(s)" + (failCount > 0 ? ", " + failCount + " failed" : "") + ". " + getAllConnectedTools().size() + " tools available.";
            mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(allOk, msg, null); } });
        }});
    }

    public void prewarmAsync() {
        pool.execute(new Runnable() { public void run() {
            connectAllEnabledSync(false, true);
        }});
    }

    public int connectAllEnabledSync(boolean force) {
        return connectAllEnabledSync(force, false);
    }

    public int connectAllEnabledSync(boolean force, boolean respectCooldown) {
        List<McpServerConfig> all = listServers();
        int ok = 0;
        long now = System.currentTimeMillis();
        for (McpServerConfig c : all) {
            if (!c.enabled) continue;
            ServerState cur = getState(c.id);
            if (!force && cur.connected) { ok++; continue; }
            if (respectCooldown && !force && cur.statusMessage.startsWith("Error:") && (now - cur.lastAttemptAt) < PREWARM_FAILURE_COOLDOWN) continue;
            ServerState st = connectInternal(c.id, force);
            if (st.connected) ok++;
        }
        return ok;
    }

    public void disconnectSync(String serverId) {
        synchronized (lockFor(serverId)) {
            McpClient c = clients.remove(serverId);
            if (c != null) { try { c.close(); } catch (Exception ignored) {} }
            ServerState st = getState(serverId);
            st.connected = false;
            st.connecting = false;
            st.statusMessage = "Disconnected";
            st.tools = new ArrayList<McpModels.ToolInfo>();
            st.resources = new ArrayList<McpModels.ResourceInfo>();
            st.prompts = new ArrayList<McpModels.PromptInfo>();
        }
    }

    public void disconnectAsync(final String serverId, final VoidCb cb) {
        pool.execute(new Runnable() { public void run() {
            disconnectSync(serverId);
            if (cb != null) mainHandler.post(new Runnable() { public void run() { cb.run(); } });
        }});
    }

    public void testConfigAsync(final McpServerConfig testCfg, final ConnectCb cb) {
        pool.execute(new Runnable() { public void run() {
            McpClient client = new McpClient(testCfg);
            try {
                client.connect();
                ServerState st = new ServerState();
                st.connected = true;
                st.serverName = (client.serverName != null && !client.serverName.isEmpty()) ? client.serverName : (testCfg.name == null || testCfg.name.isEmpty() ? "MCP Server" : testCfg.name);
                st.serverVersion = client.serverVersion;
                st.transportUsed = client.transportUsed;
                st.protocolVersion = client.protocolVersion;
                st.tools = client.listTools("test", st.serverName);
                try { st.resources = client.listResources("test", st.serverName); } catch (Exception ignored) {}
                try { st.prompts = client.listPrompts("test", st.serverName); } catch (Exception ignored) {}
                for (McpModels.ToolInfo t : st.tools) t.serverName = st.serverName;
                final String msg = "Success! Server: " + st.serverName + (st.serverVersion.isEmpty() ? "" : " v" + st.serverVersion)
                        + "\nTransport: " + st.transportUsed + "\nProtocol: " + st.protocolVersion
                        + "\nTools: " + st.tools.size() + ", Resources: " + st.resources.size() + ", Prompts: " + st.prompts.size();
                st.statusMessage = msg;
                mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(true, msg, st); } });
            } catch (final Exception e) {
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(false, msg, null); } });
            } finally {
                try { client.close(); } catch (Exception ignored) {}
            }
        }});
    }

    // ================= TOOL / RESOURCE LOOKUP & CALLING =================

    public List<McpModels.ToolInfo> getAllConnectedTools() {
        List<McpModels.ToolInfo> out = new ArrayList<McpModels.ToolInfo>();
        for (McpServerConfig c : listServers()) {
            ServerState st = states.get(c.id);
            if (st != null && st.connected) out.addAll(st.tools);
        }
        return out;
    }

    public List<McpModels.ResourceInfo> getAllConnectedResources() {
        List<McpModels.ResourceInfo> out = new ArrayList<McpModels.ResourceInfo>();
        for (McpServerConfig c : listServers()) {
            ServerState st = states.get(c.id);
            if (st != null && st.connected) out.addAll(st.resources);
        }
        return out;
    }

    public List<McpModels.PromptInfo> getAllConnectedPrompts() {
        List<McpModels.PromptInfo> out = new ArrayList<McpModels.PromptInfo>();
        for (McpServerConfig c : listServers()) {
            ServerState st = states.get(c.id);
            if (st != null && st.connected) out.addAll(st.prompts);
        }
        return out;
    }

    /** Find a tool by name or "server/tool" ref. */
    public McpModels.ToolInfo findTool(String toolRef, boolean allowConnect) {
        String ref = toolRef == null ? "" : toolRef.trim();
        if (ref.startsWith("@")) ref = ref.substring(1).trim();
        if (ref.isEmpty()) return null;

        String serverHint = null;
        String toolName = ref;
        if (ref.contains("/") && !ref.startsWith("http")) {
            int slash = ref.indexOf('/');
            serverHint = ref.substring(0, slash).trim();
            toolName = ref.substring(slash + 1).trim();
        }

        McpModels.ToolInfo found = matchInToolList(getAllConnectedTools(), serverHint, toolName);
        if (found != null) return found;

        if (allowConnect) {
            connectAllEnabledSync(false, true);
            found = matchInToolList(getAllConnectedTools(), serverHint, toolName);
        }
        return found;
    }

    private McpModels.ToolInfo matchInToolList(List<McpModels.ToolInfo> list, String serverHint, String toolName) {
        String tn = toolName.toLowerCase(Locale.US);
        String sh = serverHint == null ? null : serverHint.toLowerCase(Locale.US);
        for (McpModels.ToolInfo t : list) {
            if (!t.name.equalsIgnoreCase(toolName) && !t.name.equalsIgnoreCase(tn)) continue;
            if (sh == null) return t;
            if (matchesServer(t.serverId, t.serverName, sh)) return t;
        }
        if (serverHint != null) {
            // fallback: tool exists, server hint didn't match
            for (McpModels.ToolInfo t : list) if (t.name.equalsIgnoreCase(toolName)) return t;
        }
        return null;
    }

    private boolean matchesServer(String id, String name, String hintLower) {
        if (id != null && id.toLowerCase(Locale.US).contains(hintLower)) return true;
        if (name != null && name.toLowerCase(Locale.US).contains(hintLower)) return true;
        McpServerConfig cfg = getServer(id);
        if (cfg != null && cfg.url != null && cfg.url.toLowerCase(Locale.US).contains(hintLower)) return true;
        return false;
    }

    /** Synchronous tool call from a background thread. Returns ToolResult (never null; errors have isError=true). */
    public McpModels.ToolResult callToolSync(String toolRef, String argsText, String naturalText, boolean allowConnect) {
        McpModels.ToolResult err = new McpModels.ToolResult();
        err.isError = true;
        McpModels.ToolInfo tool = findTool(toolRef, allowConnect);
        if (tool == null) {
            err.text = "Tool \"" + toolRef + "\" was not found on connected MCP servers. Use /mcp tools to see available tools, or /mcp add <url> to add a server.";
            return err;
        }
        err.toolName = tool.name;
        err.serverName = tool.serverName;

        JSONObject args;
        if (argsText != null && !argsText.trim().isEmpty()) {
            args = McpArgBuilder.buildArgs(tool.inputSchema, argsText);
            // Fill any missing required fields using natural text or full raw text
            JSONObject nat = McpArgBuilder.buildFromNatural(tool, naturalText != null ? naturalText : argsText, true);
            for (String req : tool.requiredParams()) {
                if (args.isNull(req) && nat.has(req)) {
                    try { args.put(req, nat.opt(req)); } catch (Exception ignored) {}
                }
            }
        } else if (naturalText != null) {
            args = McpArgBuilder.buildFromNatural(tool, naturalText, true);
        } else {
            args = McpArgBuilder.buildArgs(tool.inputSchema, "");
        }

        try {
            ServerState st = connectInternal(tool.serverId, false);
            if (!st.connected) {
                err.text = "MCP server \"" + tool.serverName + "\" is not connected: " + st.statusMessage;
                return err;
            }
            McpClient client = clients.get(tool.serverId);
            if (client == null) { err.text = "MCP client unavailable for " + tool.serverName; return err; }
            McpModels.ToolResult res = client.callTool(tool.name, args);
            res.serverName = tool.serverName;
            res.toolName = tool.name;
            return res;
        } catch (Exception e) {
            err.text = "MCP tool call failed (" + tool.name + "): " + (e.getMessage() == null ? e.toString() : e.getMessage());
            return err;
        }
    }

    public McpModels.ToolResult callToolArgsSync(String serverId, String toolName, JSONObject args) {
        McpModels.ToolResult err = new McpModels.ToolResult();
        err.isError = true;
        err.toolName = toolName;
        try {
            ServerState st = connectInternal(serverId, false);
            if (!st.connected) { err.text = "Server not connected: " + st.statusMessage; return err; }
            McpClient client = clients.get(serverId);
            McpModels.ToolResult res = client.callTool(toolName, args == null ? new JSONObject() : args);
            res.serverName = st.serverName;
            res.toolName = toolName;
            return res;
        } catch (Exception e) {
            err.text = "Tool call failed: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            return err;
        }
    }

    public void callToolAsync(final String serverId, final String toolName, final JSONObject args, final ToolCb cb) {
        pool.execute(new Runnable() { public void run() {
            final McpModels.ToolResult r = callToolArgsSync(serverId, toolName, args);
            mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(r); } });
        }});
    }

    public void readResourceAsync(final String serverId, final String uri, final TextCb cb) {
        pool.execute(new Runnable() { public void run() {
            boolean ok = true;
            String text;
            try {
                ServerState st = connectInternal(serverId, false);
                if (!st.connected) throw new Exception(st.statusMessage);
                text = clients.get(serverId).readResource(uri);
            } catch (Exception e) {
                ok = false;
                text = "Failed to read resource: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            final boolean fok = ok;
            final String ftext = text;
            mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(fok, ftext); } });
        }});
    }

    public void getPromptAsync(final String serverId, final String promptName, final JSONObject args, final TextCb cb) {
        pool.execute(new Runnable() { public void run() {
            boolean ok = true;
            String text;
            try {
                ServerState st = connectInternal(serverId, false);
                if (!st.connected) throw new Exception(st.statusMessage);
                text = clients.get(serverId).getPrompt(promptName, args);
            } catch (Exception e) {
                ok = false;
                text = "Failed to get prompt: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            final boolean fok = ok;
            final String ftext = text;
            mainHandler.post(new Runnable() { public void run() { if (cb != null) cb.onResult(fok, ftext); } });
        }});
    }

    // ================= MEDIA & CHAT HELPERS =================

    public String saveImageBlock(McpModels.ImageBlock img) {
        try {
            byte[] bytes = Base64.decode(img.base64, Base64.DEFAULT);
            File dir = new File(appCtx.getFilesDir(), "mcp_images");
            if (!dir.exists()) dir.mkdirs();
            String ext = ".png";
            if (img.mimeType != null) {
                if (img.mimeType.contains("jpeg") || img.mimeType.contains("jpg")) ext = ".jpg";
                else if (img.mimeType.contains("webp")) ext = ".webp";
                else if (img.mimeType.contains("gif")) ext = ".gif";
            }
            File out = new File(dir, "mcp_img_" + System.currentTimeMillis() + "_" + Math.abs(new Random().nextInt(1000)) + ext);
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(bytes);
            fos.flush();
            fos.close();
            return out.getAbsolutePath();
        } catch (Exception e) { return null; }
    }

    public String toolsListText() {
        List<McpModels.ToolInfo> tools = getAllConnectedTools();
        if (tools.isEmpty()) {
            return "No tools from connected MCP servers right now. Use /mcp add <url> or open MCP settings to connect a server.";
        }
        StringBuilder sb = new StringBuilder("MCP Tools (" + tools.size() + " available):\n");
        int shown = 0;
        for (McpModels.ToolInfo t : tools) {
            shown++;
            if (shown > 60) { sb.append("\n… and ").append(tools.size() - 60).append(" more (open MCP screen to browse all)."); break; }
            sb.append("\n• @").append(t.name).append("  (").append(t.serverName).append(")");
            sb.append("\n  Params: ").append(t.paramSummary());
            if (t.description != null && !t.description.trim().isEmpty()) {
                String d = t.description.trim().replaceAll("\\s+", " ");
                sb.append("\n  ").append(d.length() > 140 ? d.substring(0, 140) + "…" : d);
            }
            sb.append("\n");
        }
        sb.append("\nRun one: @toolname args (or JSON {\"key\":\"val\"}) or /mcp call <tool> <args>");
        return sb.toString();
    }

    public String statusSummaryText() {
        List<McpServerConfig> list = listServers();
        if (list.isEmpty()) {
            return "MCP is not connected to any server yet.\n\n" +
                "Connect using a URL:\n" +
                "• In chat: /mcp add https://your-server/mcp\n" +
                "• Or tap MCP → paste URL → Save & Connect\n\n" +
                "Supports Streamable HTTP (…/mcp) and SSE (…/sse) URLs, local network servers (http://192.168.x.x:port/mcp), and Bearer tokens.\n\n" +
                "Once connected:\n" +
                "• @toolname args — run any tool\n" +
                "• /mcp tools — list tools\n" +
                "• Natural questions automatically use matching tools.";
        }
        StringBuilder sb = new StringBuilder("MCP Servers (" + list.size() + "):\n");
        for (McpServerConfig c : list) {
            ServerState st = getState(c.id);
            String status = st.connected ? "Connected (" + st.tools.size() + " tools, " + st.transportUsed + ")" : st.statusMessage;
            sb.append("\n• ").append(c.name).append(c.enabled ? "" : " [disabled]").append("\n  ").append(c.url).append("\n  ").append(status).append("\n");
        }
        sb.append("\nCommands:\n/mcp add <url> · /mcp tools · /mcp call <tool> <args> · @tool args\n/mcp connect · /mcp disconnect · /mcp open (settings)");
        return sb.toString();
    }

    public String formatToolResultForChat(McpModels.ToolResult r, String sourceLine) {
        StringBuilder sb = new StringBuilder();
        if (sourceLine != null && !sourceLine.isEmpty()) sb.append(sourceLine).append("\n\n");
        if (r.isError) sb.append("⚠ Tool reported an error:\n");
        sb.append(r.displayText());
        if (!r.images.isEmpty()) {
            sb.append("\n\n(").append(r.images.size()).append(" image(s) attached — long-press or tap to open.)");
        }
        return sb.toString();
    }


    public String filteredToolsText(String filterLower) {
        List<McpModels.ToolInfo> tools = getAllConnectedTools();
        if (tools.isEmpty()) return toolsListText();
        StringBuilder sb = new StringBuilder("MCP Tools" + (filterLower == null || filterLower.isEmpty() ? "" : " matching \"" + filterLower + "\"") + ":\n");
        int count = 0;
        for (McpModels.ToolInfo t : tools) {
            if (filterLower != null && !filterLower.isEmpty()) {
                String hay = (t.name + " " + t.serverName + " " + (t.description == null ? "" : t.description)).toLowerCase(Locale.US);
                if (!hay.contains(filterLower)) continue;
            }
            count++;
            if (count > 60) { sb.append("\n…and more (open MCP screen to see all).\n"); break; }
            sb.append("• @").append(t.name).append(" (").append(t.serverName).append(")\n  ").append(t.paramSummary()).append("\n");
        }
        if (count == 0) return "No connected MCP tools match \"" + filterLower + "\". Use /mcp tools to see all.";
        sb.append("\nRun with: @toolname args   (or @toolname {\"key\":\"value\"})");
        return sb.toString();
    }

    public String resourcesListText() {
        List<McpModels.ResourceInfo> res = getAllConnectedResources();
        if (res.isEmpty()) return "No resources on connected MCP servers right now. Connect a server with /mcp connect.";
        StringBuilder sb = new StringBuilder("MCP Resources (" + res.size() + "):\n");
        int n = 0;
        for (McpModels.ResourceInfo r : res) {
            n++;
            if (n > 40) { sb.append("\n… and ").append(res.size() - 40).append(" more (see MCP screen).\n"); break; }
            sb.append("• ").append(r.name).append("\n  uri: ").append(r.uri).append("\n  from: ").append(r.serverName).append("\n");
        }
        sb.append("\nRead one with: /mcp read <uri>");
        return sb.toString();
    }

    public String promptsListText() {
        List<McpModels.PromptInfo> ps = getAllConnectedPrompts();
        if (ps.isEmpty()) return "No prompts on connected MCP servers right now. Connect a server with /mcp connect.";
        StringBuilder sb = new StringBuilder("MCP Prompts (" + ps.size() + "):\n");
        int n = 0;
        for (McpModels.PromptInfo p : ps) {
            n++;
            if (n > 40) { sb.append("\n… and more (see MCP screen).\n"); break; }
            sb.append("• ").append(p.name).append(" (").append(p.serverName).append(") — args: ").append(p.argumentsSummary()).append("\n");
        }
        sb.append("\nOpen MCP settings to run a prompt with arguments.");
        return sb.toString();
    }

    public ServerState connectNamedStateForId(String serverId) {
        return connectInternal(serverId, true);
    }

    public String connectNamedSync(String target) {
        String t = target == null ? "" : target.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        int ok = 0, fail = 0;
        for (McpServerConfig c : listServers()) {
            if (!c.enabled && !t.isEmpty()) continue;
            if (!t.isEmpty()) {
                String hay = (c.name + " " + c.id + " " + c.url).toLowerCase(Locale.US);
                if (!hay.contains(t)) continue;
            } else if (!c.enabled) {
                continue;
            }
            ServerState st = connectInternal(c.id, true);
            if (st.connected) ok++; else fail++;
            sb.append(st.connected ? "✓ " : "✕ ").append(c.name).append(": ").append(st.connected ? buildStatusLine(st) : st.statusMessage).append("\n");
        }
        if (ok == 0 && fail == 0) return t.isEmpty() ? "No enabled MCP servers saved. Add one with /mcp add <url> or open MCP settings." : "No saved MCP server matches \"" + target + "\".";
        return sb.toString().trim();
    }

    public String disconnectNamed(String target) {
        String t = target == null ? "" : target.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (McpServerConfig c : listServers()) {
            if (!t.isEmpty()) {
                String hay = (c.name + " " + c.id + " " + c.url).toLowerCase(Locale.US);
                if (!hay.contains(t)) continue;
            }
            ServerState st = getState(c.id);
            if (st.connected || t.isEmpty()) {
                disconnectSync(c.id);
                n++;
                sb.append("Disconnected ").append(c.name).append("\n");
            }
        }
        if (n == 0) return t.isEmpty() ? "No MCP servers are connected." : "No connected server matches \"" + target + "\".";
        return sb.toString().trim();
    }

    public String readResourceByUriSync(String uri) {
        String u = uri == null ? "" : uri.trim();
        if (u.isEmpty()) return "Usage: /mcp read <uri>";
        connectAllEnabledSync(false, true);
        String serverId = null;
        for (McpModels.ResourceInfo r : getAllConnectedResources()) {
            if (r.uri.equals(u)) { serverId = r.serverId; break; }
        }
        if (serverId != null) {
            try {
                connectInternal(serverId, false);
                McpClient c = clients.get(serverId);
                if (c != null) return c.readResource(u);
            } catch (Exception e) { return "Failed to read resource " + u + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()); }
        }
        // Try each connected server until one accepts the URI
        for (McpServerConfig cfg : listServers()) {
            ServerState st = getState(cfg.id);
            if (!st.connected) continue;
            McpClient c = clients.get(cfg.id);
            if (c == null) continue;
            try { return c.readResource(u); } catch (Exception ignored) {}
        }
        return "Could not read resource URI \"" + u + "\" from connected MCP servers. Use /mcp resources to list available URIs.";
    }

    /** Train a LocalModelEngine on an MCP result. */
    public static void trainModelOnResult(com.mylocal.ai.LocalModelEngine engine, String contextLabel, String resultText) {
        if (engine == null || resultText == null || resultText.trim().isEmpty()) return;
        String clean = resultText.trim();
        if (clean.length() > 12000) clean = clean.substring(0, 12000);
        if (contextLabel != null && !contextLabel.trim().isEmpty() && clean.length() < 1800) {
            engine.trainExample(contextLabel.trim(), clean);
        }
        engine.trainText(clean);
    }
}
