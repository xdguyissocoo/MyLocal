package com.mylocal.mcp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-Java Model Context Protocol (MCP) client over URL.
 * Supports:
 *  - Streamable HTTP transport (2025-03-26): POST returning application/json OR text/event-stream,
 *    Mcp-Session-Id headers, MCP-Protocol-Version negotiation, HTTP redirect following for POST.
 *  - Legacy HTTP+SSE transport (2024-11-05): GET SSE stream with endpoint event + POST message endpoint.
 *  - Auto mode: tries Streamable HTTP, falls back to legacy SSE automatically.
 */
public class McpClient {
    public static final String PROTOCOL_VERSION = "2025-03-26";

    public static class McpHttpException extends IOException {
        public final int code;
        public final String body;
        public McpHttpException(int code, String body) {
            super("HTTP " + code + (body != null && !body.isEmpty() ? ": " + abbreviate(body, 300) : ""));
            this.code = code; this.body = body;
        }
    }

    public static class McpRpcException extends IOException {
        public final int code;
        public McpRpcException(int code, String message) { super("MCP error " + code + ": " + message); this.code = code; }
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        String c = s.replaceAll("\\s+", " ").trim();
        return c.length() > max ? c.substring(0, max) + "…" : c;
    }

    private static final int MODE_UNINITIALIZED = 0;
    private static final int MODE_HTTP = 1;
    private static final int MODE_SSE = 2;

    private final McpServerConfig config;
    private volatile int mode = MODE_UNINITIALIZED;
    private volatile String sessionId = null;
    private volatile String negotiatedProtocol = null;
    private volatile String activePostUrl = null;
    private volatile boolean closed = false;
    private volatile boolean initialized = false;

    public String serverName = "";
    public String serverVersion = "";
    public String serverInfoJson = "";
    public String protocolVersion = "";
    public String transportUsed = "";
    public JSONObject capabilities = new JSONObject();
    public final List<String> serverLogs = Collections.synchronizedList(new ArrayList<String>());

    private final AtomicLong nextId = new AtomicLong(1);

    // SSE state
    private HttpURLConnection sseConn;
    private InputStream sseInput;
    private Thread sseThread;
    private volatile boolean sseOpen = false;
    private volatile String sseEndpointUrl = null;
    private volatile String sseError = null;
    private volatile CountDownLatch endpointLatch = new CountDownLatch(1);
    private final Map<String, LinkedBlockingQueue<JSONObject>> sseWaiters = new ConcurrentHashMap<String, LinkedBlockingQueue<JSONObject>>();

    public McpClient(McpServerConfig config) {
        this.config = config;
        String u = config.url == null ? "" : config.url.trim();
        this.activePostUrl = u;
    }

    public synchronized void connect() throws Exception {
        closed = false;
        String transport = config.transport == null ? "auto" : config.transport.toLowerCase(Locale.US);
        Exception httpFailure = null;

        if ("sse".equals(transport)) {
            connectSse();
            return;
        }
        if ("http".equals(transport) || "streamhttp".equals(transport) || "streamable".equals(transport)) {
            connectStreamHttp();
            return;
        }

        // Auto-detect
        if (config.url != null && config.url.toLowerCase(Locale.US).contains("/sse")) {
            try { connectSse(); return; } catch (Exception e) { /* fallback to HTTP */ }
            connectStreamHttp();
            return;
        }
        try {
            connectStreamHttp();
            return;
        } catch (McpRpcException e) {
            // Server spoke MCP and returned an RPC error (e.g. bad params) -> don't fall back
            throw e;
        } catch (McpHttpException e) {
            if (e.code == 401 || e.code == 403) throw e; // auth problem, SSE won't fix it
            httpFailure = e;
        } catch (Exception e) {
            httpFailure = e;
        }

        try {
            connectSse();
        } catch (Exception sseErr) {
            if (httpFailure != null) {
                throw new IOException("Streamable HTTP failed (" + httpFailure.getMessage() + "); SSE fallback also failed (" + sseErr.getMessage() + ")", sseErr);
            }
            throw sseErr;
        }
    }

    private void connectStreamHttp() throws Exception {
        cleanupSseOnly();
        mode = MODE_HTTP;
        sessionId = null;
        negotiatedProtocol = null;
        activePostUrl = config.url.trim();

        JSONObject params = buildInitializeParams();
        JSONObject resp = sendHttpRpc("initialize", params, 30000);
        handleInitializeResult(resp);
        negotiatedProtocol = protocolVersion;
        transportUsed = "Streamable HTTP";

        // Send initialized notification (best-effort)
        try {
            JSONObject note = new JSONObject();
            note.put("jsonrpc", "2.0");
            note.put("method", "notifications/initialized");
            postToUrl(activePostUrl, note.toString(), true, 10000, null);
        } catch (Exception ignored) {}
        initialized = true;
    }

    private JSONObject buildInitializeParams() throws JSONException {
        JSONObject params = new JSONObject();
        params.put("protocolVersion", PROTOCOL_VERSION);
        JSONObject caps = new JSONObject();
        JSONObject roots = new JSONObject(); roots.put("listChanged", false);
        caps.put("roots", roots);
        caps.put("sampling", new JSONObject());
        params.put("capabilities", caps);
        JSONObject info = new JSONObject();
        info.put("name", "MyLocal-Android");
        info.put("version", "1.3.0");
        params.put("clientInfo", info);
        return params;
    }

    private void handleInitializeResult(JSONObject resp) throws Exception {
        JSONObject result = extractResult(resp, "initialize");
        JSONObject info = result.optJSONObject("serverInfo");
        if (info != null) {
            serverName = info.optString("name", "");
            serverVersion = info.optString("version", "");
            serverInfoJson = info.toString();
        }
        protocolVersion = result.optString("protocolVersion", PROTOCOL_VERSION);
        JSONObject caps = result.optJSONObject("capabilities");
        capabilities = caps != null ? caps : new JSONObject();
    }

    private void connectSse() throws Exception {
        cleanupSseOnly();
        mode = MODE_SSE;
        negotiatedProtocol = null;
        sessionId = null;
        endpointLatch = new CountDownLatch(1);
        sseEndpointUrl = null;
        sseError = null;

        URL u = new URL(config.url.trim());
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(0); // long-lived SSE stream
        conn.setRequestProperty("Accept", "text/event-stream");
        conn.setRequestProperty("Cache-Control", "no-cache");
        applyAuthAndHeaders(conn, true);
        int code = conn.getResponseCode();
        if (code >= 400) {
            String err = readAllTextQuiet(conn.getErrorStream(), 8192);
            conn.disconnect();
            throw new McpHttpException(code, err);
        }
        String ct = conn.getContentType();
        if (ct != null && (ct.toLowerCase(Locale.US).contains("application/json") || ct.toLowerCase(Locale.US).contains("text/html"))) {
            String body = readAllTextQuiet(conn.getInputStream(), 2000);
            conn.disconnect();
            throw new IOException("URL did not open an SSE stream (Content-Type: " + ct + "): " + abbreviate(body, 200));
        }

        sseConn = conn;
        sseInput = conn.getInputStream();
        sseOpen = true;
        final InputStream streamRef = sseInput;
        sseThread = new Thread(new Runnable() {
            public void run() { runSseReaderLoop(streamRef); }
        }, "mcp-sse-" + config.id);
        sseThread.setDaemon(true);
        sseThread.start();

        boolean gotEndpoint = endpointLatch.await(20, TimeUnit.SECONDS);
        if (!gotEndpoint || sseEndpointUrl == null) {
            cleanupSseOnly();
            throw new IOException("Connected to URL, but server did not send an MCP SSE 'endpoint' event within 20s");
        }

        JSONObject resp = sendSseRpc("initialize", buildInitializeParams(), 30000);
        handleInitializeResult(resp);
        transportUsed = "HTTP + SSE";

        // initialized notification
        try {
            JSONObject note = new JSONObject();
            note.put("jsonrpc", "2.0");
            note.put("method", "notifications/initialized");
            postToUrl(sseEndpointUrl, note.toString(), true, 10000, null);
        } catch (Exception ignored) {}
        initialized = true;
    }



    private static String idKey(Object id) {
        if (id == null) return "";
        if (id instanceof Number) return "num:" + String.valueOf(((Number) id).longValue());
        return "str:" + String.valueOf(id);
    }

    private static boolean idsEqual(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof Number && b instanceof Number) return ((Number) a).longValue() == ((Number) b).longValue();
        return String.valueOf(a).equals(String.valueOf(b));
    }

    private void runSseReaderLoop(InputStream in) {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder data = new StringBuilder();
            String eventName = "";
            String line;
            while (sseOpen && (line = br.readLine()) != null) {
                if (line.isEmpty()) {
                    if (data.length() > 0) {
                        String d = data.toString();
                        if (d.endsWith("\n")) d = d.substring(0, d.length() - 1);
                        dispatchSseEvent(eventName, d);
                    }
                    data.setLength(0);
                    eventName = "";
                    continue;
                }
                if (line.charAt(0) == ':') continue;
                if (line.startsWith("data:")) {
                    String v = line.substring(5);
                    if (v.startsWith(" ")) v = v.substring(1);
                    if (data.length() > 0) data.append('\n');
                    data.append(v);
                } else if (line.startsWith("event:")) {
                    eventName = line.substring(6).trim();
                }
            }
            if (sseOpen) sseError = "SSE stream ended";
        } catch (Exception e) {
            if (sseOpen) sseError = e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    private void dispatchSseEvent(String eventName, String data) {
        if ("endpoint".equalsIgnoreCase(eventName)) {
            try {
                String resolved = new URL(new URL(config.url.trim()), data.trim()).toString();
                sseEndpointUrl = resolved;
                endpointLatch.countDown();
            } catch (Exception e) { sseError = "Invalid endpoint URL: " + data; }
            return;
        }
        if ("ping".equalsIgnoreCase(eventName)) return;
        try {
            String t = data.trim();
            if (!t.startsWith("{")) return;
            JSONObject msg = new JSONObject(t);
            routeIncomingMessage(msg);
        } catch (Exception ignored) {}
    }

    private void routeIncomingMessage(JSONObject msg) {
        Object idObj = msg.opt("id");
        if (idObj != null && msg.has("id") && (msg.has("result") || msg.has("error"))) {
            LinkedBlockingQueue<JSONObject> q = sseWaiters.get(idKey(idObj));
            if (q != null) q.offer(msg);
            return;
        }
        // Server -> client request (e.g. ping)
        String method = msg.optString("method", "");
        if (!method.isEmpty() && msg.has("id")) {
            if ("ping".equals(method)) {
                final Object rid = msg.opt("id");
                new Thread(new Runnable() { public void run() {
                    try {
                        JSONObject pong = new JSONObject();
                        pong.put("jsonrpc", "2.0");
                        pong.put("id", rid);
                        pong.put("result", new JSONObject());
                        String target = mode == MODE_SSE ? sseEndpointUrl : activePostUrl;
                        postToUrl(target, pong.toString(), true, 10000, null);
                    } catch (Exception ignored) {}
                }}).start();
            }
            return;
        }
        // Notifications from server
        if ("notifications/message".equals(method)) {
            JSONObject p = msg.optJSONObject("params");
            if (p != null) {
                String logMsg = p.optString("data", "");
                synchronized (serverLogs) {
                    serverLogs.add(logMsg);
                    if (serverLogs.size() > 100) serverLogs.remove(0);
                }
            }
        }
    }

    public synchronized JSONObject callRpc(String method, JSONObject params) throws Exception {
        return callRpc(method, params, 60000);
    }

    public synchronized JSONObject callRpc(String method, JSONObject params, int timeoutMs) throws Exception {
        if (closed) throw new IOException("MCP client is disconnected");
        if (mode == MODE_UNINITIALIZED) connect();

        if (mode == MODE_SSE) {
            try {
                return extractResult(sendSseRpc(method, params, timeoutMs), method);
            } catch (McpRpcException e) {
                throw e;
            } catch (Exception e) {
                // SSE session might have expired -> reconnect once and retry
                try { connectSse(); return extractResult(sendSseRpc(method, params, timeoutMs), method); }
                catch (Exception e2) { throw e; }
            }
        } else {
            try {
                JSONObject resp = sendHttpRpc(method, params, timeoutMs);
                return extractResult(resp, method);
            } catch (McpHttpException e) {
                // Session expired or server restarted (Streamable HTTP servers return 404 for unknown session)
                if (e.code == 404 || e.code == 400 || e.code == 401) {
                    connectStreamHttp();
                    JSONObject resp = sendHttpRpc(method, params, timeoutMs);
                    return extractResult(resp, method);
                }
                throw e;
            }
        }
    }

    private JSONObject sendHttpRpc(String method, JSONObject params, int timeoutMs) throws Exception {
        long id = nextId.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", id);
        req.put("method", method);
        if (params != null) req.put("params", params);
        return postToUrl(activePostUrl, req.toString(), false, timeoutMs, id);
    }

    private JSONObject sendSseRpc(String method, JSONObject params, int timeoutMs) throws Exception {
        if (!sseOpen || sseEndpointUrl == null) throw new IOException("SSE stream is not open");
        long id = nextId.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", id);
        req.put("method", method);
        if (params != null) req.put("params", params);

        final LinkedBlockingQueue<JSONObject> q = new LinkedBlockingQueue<JSONObject>(2);
        sseWaiters.put(idKey(id), q);
        try {
            postToUrl(sseEndpointUrl, req.toString(), true, 20000, null);
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) throw new IOException("Timed out waiting for MCP response to " + method);
                JSONObject r = q.poll(Math.min(250L, remain), TimeUnit.MILLISECONDS);
                if (r != null) return r;
                if (sseError != null || !sseOpen) throw new IOException("SSE stream closed: " + (sseError == null ? "disconnected" : sseError));
            }
        } finally {
            sseWaiters.remove(idKey(id));
        }
    }

    private static class PostResult {
        int status;
        String contentType = "";
        String finalUrl;
        JSONObject json;
        String rawText;
    }

    private JSONObject postToUrl(String url, String bodyJson, boolean notification, int readTimeoutMs, Object expectedId) throws Exception {
        String currentUrl = url;
        byte[] bodyBytes = bodyJson.getBytes("UTF-8");

        for (int redirect = 0; redirect < 5; redirect++) {
            URL u = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            try {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(readTimeoutMs);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Accept", "application/json, text/event-stream");
                if (negotiatedProtocol != null && !negotiatedProtocol.isEmpty()) {
                    conn.setRequestProperty("MCP-Protocol-Version", negotiatedProtocol);
                }
                if (mode == MODE_HTTP && sessionId != null && !sessionId.isEmpty()) {
                    conn.setRequestProperty("Mcp-Session-Id", sessionId);
                }
                applyAuthAndHeaders(conn, false);
                conn.setFixedLengthStreamingMode(bodyBytes.length);

                OutputStream os = conn.getOutputStream();
                os.write(bodyBytes);
                os.flush();
                os.close();

                int code = conn.getResponseCode();

                // Follow HTTP redirects manually (preserving POST body & session headers)
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc != null && !loc.isEmpty()) {
                        currentUrl = new URL(u, loc).toString();
                        try { InputStream es = code >= 400 ? conn.getErrorStream() : conn.getInputStream(); if (es != null) es.close(); } catch (Exception ignored) {}
                        conn.disconnect();
                        if (mode == MODE_HTTP && expectedId != null) activePostUrl = currentUrl;
                        continue;
                    }
                }

                // Capture Mcp-Session-Id header (case-insensitive)
                Map<String, List<String>> headers = conn.getHeaderFields();
                if (headers != null) {
                    for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                        if (e.getKey() != null && e.getKey().equalsIgnoreCase("Mcp-Session-Id") && e.getValue() != null && !e.getValue().isEmpty()) {
                            String sid = e.getValue().get(0);
                            if (sid != null && !sid.isEmpty()) sessionId = sid;
                        }
                    }
                }

                if (code >= 400) {
                    String err = readAllTextQuiet(conn.getErrorStream(), 8192);
                    throw new McpHttpException(code, err);
                }

                String ct = conn.getContentType();
                String ctLower = ct == null ? "" : ct.toLowerCase(Locale.US);

                // Notifications get 202/204 (or 200) with no JSON-RPC reply needed
                if (notification || code == 202 || code == 204) {
                    try { InputStream is = conn.getInputStream(); if (is != null) is.close(); } catch (Exception ignored) {}
                    conn.disconnect();
                    return null;
                }

                if (ctLower.contains("text/event-stream")) {
                    InputStream in = conn.getInputStream();
                    try {
                        return readSseUntilResponse(in, expectedId);
                    } finally {
                        try { in.close(); } catch (Exception ignored) {}
                        conn.disconnect();
                    }
                }

                // JSON (or unspecified) response
                String text = readAllText(conn.getInputStream(), 40 * 1024 * 1024);
                conn.disconnect();
                if (text == null || text.trim().isEmpty()) {
                    return null;
                }
                String t = text.trim();
                if (t.startsWith("[")) {
                    JSONArray arr = new JSONArray(t);
                    JSONObject firstObj = null;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        if (firstObj == null) firstObj = o;
                        if (expectedId != null && idsEqual(o.opt("id"), expectedId)) return o;
                    }
                    return firstObj;
                }
                if (t.startsWith("{")) {
                    JSONObject o = new JSONObject(t);
                    // Some servers wrap or return SSE-style "data:" prefix despite JSON header
                    return o;
                }
                // Fallback: body might be SSE even if content-type was wrong
                if (t.contains("data:")) {
                    for (String part : t.split("\n\n")) {
                        StringBuilder sb = new StringBuilder();
                        for (String ln : part.split("\n")) if (ln.startsWith("data:")) sb.append(ln.substring(5).trim());
                        if (sb.length() > 0 && sb.toString().trim().startsWith("{")) {
                            JSONObject o = new JSONObject(sb.toString().trim());
                            if (expectedId == null || idsEqual(o.opt("id"), expectedId)) return o;
                        }
                    }
                }
                throw new IOException("Unexpected response from MCP URL: " + abbreviate(t, 250));
            } finally {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
        throw new IOException("Too many HTTP redirects connecting to " + url);
    }

    private JSONObject readSseUntilResponse(InputStream in, Object expectedId) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder data = new StringBuilder();
        String eventName = "";
        JSONObject fallback = null;
        String line;
        while ((line = br.readLine()) != null) {
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    String d = data.toString();
                    if (d.endsWith("\n")) d = d.substring(0, d.length() - 1);
                    String ev = eventName;
                    data.setLength(0);
                    eventName = "";
                    if (d.trim().startsWith("{")) {
                        try {
                            JSONObject msg = new JSONObject(d.trim());
                            Object mid = msg.opt("id");
                            if (mid != null && msg.has("id") && (msg.has("result") || msg.has("error"))) {
                                if (expectedId == null || idsEqual(mid, expectedId)) return msg;
                                if (fallback == null) fallback = msg;
                            } else if (!methodIsResponseOnly(msg)) {
                                handleInlineSseOther(msg);
                            }
                        } catch (JSONException ignored) {}
                    }
                    if (ev.length() > 0 && !"message".equals(ev) && expectedId == null) {
                        // endpoint or custom event on non-legacy stream: ignore unless JSON above
                    }
                }
                continue;
            }
            if (line.charAt(0) == ':') continue;
            if (line.startsWith("data:")) {
                String v = line.substring(5);
                if (v.startsWith(" ")) v = v.substring(1);
                if (data.length() > 0) data.append('\n');
                data.append(v);
            } else if (line.startsWith("event:")) {
                eventName = line.substring(6).trim();
            }
        }
        if (fallback != null) return fallback;
        throw new IOException("MCP SSE stream ended without a JSON-RPC response");
    }

    private boolean methodIsResponseOnly(JSONObject msg) {
        return !msg.has("method") && !msg.has("result") && !msg.has("error");
    }

    private void handleInlineSseOther(JSONObject msg) {
        String method = msg.optString("method", "");
        if ("notifications/message".equals(method)) {
            JSONObject p = msg.optJSONObject("params");
            if (p != null) {
                synchronized (serverLogs) {
                    serverLogs.add(p.optString("data", ""));
                    if (serverLogs.size() > 100) serverLogs.remove(0);
                }
            }
        } else if (msg.has("id") && "ping".equals(method)) {
            final Object rid = msg.opt("id");
            new Thread(new Runnable() { public void run() {
                try {
                    JSONObject pong = new JSONObject();
                    pong.put("jsonrpc", "2.0"); pong.put("id", rid); pong.put("result", new JSONObject());
                    postToUrl(activePostUrl, pong.toString(), true, 10000, null);
                } catch (Exception ignored) {}
            }}).start();
        }
    }

    private void applyAuthAndHeaders(HttpURLConnection conn, boolean sseGet) {
        String token = config.authToken == null ? "" : config.authToken.trim();
        if (!token.isEmpty()) {
            if (token.regionMatches(true, 0, "Bearer ", 0, 7) || token.regionMatches(true, 0, "Basic ", 0, 6)) {
                conn.setRequestProperty("Authorization", token);
            } else {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
        }
        String hdrs = config.customHeaders == null ? "" : config.customHeaders;
        for (String line : hdrs.split("\\n")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            int c = l.indexOf(':');
            if (c <= 0) continue;
            String k = l.substring(0, c).trim();
            String v = l.substring(c + 1).trim();
            if (!k.isEmpty()) conn.setRequestProperty(k, v);
        }
        if (sseGet) conn.setRequestProperty("Connection", "keep-alive");
    }

    private JSONObject extractResult(JSONObject resp, String method) throws Exception {
        if (resp == null) {
            // Notifications return null; regular methods getting null is an error
            throw new IOException("No response from MCP server for " + method);
        }
        if (resp.has("error")) {
            JSONObject err = resp.optJSONObject("error");
            if (err != null) throw new McpRpcException(err.optInt("code", -32000), err.optString("message", err.toString()));
            throw new McpRpcException(-32000, resp.optString("error"));
        }
        JSONObject result = resp.optJSONObject("result");
        if (result != null) return result;
        // Result could theoretically be non-object in edge cases; wrap it
        JSONObject wrap = new JSONObject();
        Object r = resp.opt("result");
        if (r != null) wrap.put("value", r);
        return wrap;
    }

    private static String readAllText(InputStream in, int maxBytes) throws IOException {
        if (in == null) return "";
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
                total += n;
                if (total > maxBytes) break;
            }
            return new String(baos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private static String readAllTextQuiet(InputStream in, int maxBytes) {
        try { return readAllText(in, maxBytes); } catch (Exception e) { return ""; }
    }

    public boolean isConnected() {
        if (closed || !initialized) return false;
        if (mode == MODE_SSE) return sseOpen && sseError == null;
        return true;
    }

    public String getNegotiatedProtocol() { return negotiatedProtocol; }

    // ================ MCP CAPABILITIES ================

    public List<McpModels.ToolInfo> listTools(String serverId, String serverDisplayName) throws Exception {
        List<McpModels.ToolInfo> out = new ArrayList<McpModels.ToolInfo>();
        String cursor = null;
        for (int page = 0; page < 25; page++) {
            JSONObject params = new JSONObject();
            if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
            JSONObject res;
            try {
                res = callRpc("tools/list", params, 45000);
            } catch (McpRpcException e) {
                if (e.code == -32601) return out; // server doesn't implement tools
                throw e;
            }
            JSONArray arr = res.optJSONArray("tools");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t == null) continue;
                    McpModels.ToolInfo ti = new McpModels.ToolInfo();
                    ti.serverId = serverId;
                    ti.serverName = serverDisplayName;
                    ti.name = t.optString("name", "");
                    ti.description = t.optString("description", "");
                    JSONObject sch = t.optJSONObject("inputSchema");
                    if (sch == null) { sch = new JSONObject(); sch.put("type", "object"); sch.put("properties", new JSONObject()); }
                    ti.inputSchema = sch;
                    ti.annotations = t.optJSONObject("annotations");
                    if (ti.name != null && !ti.name.isEmpty()) out.add(ti);
                }
            }
            cursor = res.optString("nextCursor", null);
            if (cursor == null || cursor.isEmpty()) break;
        }
        return out;
    }

    public List<McpModels.ResourceInfo> listResources(String serverId, String serverDisplayName) throws Exception {
        List<McpModels.ResourceInfo> out = new ArrayList<McpModels.ResourceInfo>();
        String cursor = null;
        for (int page = 0; page < 25; page++) {
            JSONObject params = new JSONObject();
            if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
            JSONObject res;
            try {
                res = callRpc("resources/list", params, 45000);
            } catch (McpRpcException e) {
                if (e.code == -32601) return out;
                throw e;
            }
            JSONArray arr = res.optJSONArray("resources");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject r = arr.optJSONObject(i);
                    if (r == null) continue;
                    McpModels.ResourceInfo ri = new McpModels.ResourceInfo();
                    ri.serverId = serverId;
                    ri.serverName = serverDisplayName;
                    ri.uri = r.optString("uri", "");
                    ri.name = r.optString("name", ri.uri);
                    ri.description = r.optString("description", "");
                    ri.mimeType = r.optString("mimeType", "");
                    if (!ri.uri.isEmpty()) out.add(ri);
                }
            }
            cursor = res.optString("nextCursor", null);
            if (cursor == null || cursor.isEmpty()) break;
        }
        return out;
    }

    public String readResource(String uri) throws Exception {
        JSONObject params = new JSONObject();
        params.put("uri", uri);
        JSONObject res = callRpc("resources/read", params, 60000);
        JSONArray contents = res.optJSONArray("contents");
        StringBuilder sb = new StringBuilder();
        if (contents != null) {
            for (int i = 0; i < contents.length(); i++) {
                JSONObject c = contents.optJSONObject(i);
                if (c == null) continue;
                if (sb.length() > 0) sb.append("\n");
                if (c.has("text")) {
                    sb.append(c.optString("text"));
                } else if (c.has("blob")) {
                    sb.append("[Binary resource: ").append(c.optString("uri", uri)).append(" (").append(c.optString("mimeType", "application/octet-stream")).append(")]");
                }
            }
        }
        return sb.length() > 0 ? sb.toString() : res.toString();
    }

    public List<McpModels.PromptInfo> listPrompts(String serverId, String serverDisplayName) throws Exception {
        List<McpModels.PromptInfo> out = new ArrayList<McpModels.PromptInfo>();
        String cursor = null;
        for (int page = 0; page < 25; page++) {
            JSONObject params = new JSONObject();
            if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
            JSONObject res;
            try {
                res = callRpc("prompts/list", params, 45000);
            } catch (McpRpcException e) {
                if (e.code == -32601) return out;
                throw e;
            }
            JSONArray arr = res.optJSONArray("prompts");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject p = arr.optJSONObject(i);
                    if (p == null) continue;
                    McpModels.PromptInfo pi = new McpModels.PromptInfo();
                    pi.serverId = serverId;
                    pi.serverName = serverDisplayName;
                    pi.name = p.optString("name", "");
                    pi.description = p.optString("description", "");
                    pi.arguments = p.optJSONArray("arguments");
                    if (!pi.name.isEmpty()) out.add(pi);
                }
            }
            cursor = res.optString("nextCursor", null);
            if (cursor == null || cursor.isEmpty()) break;
        }
        return out;
    }

    public String getPrompt(String name, JSONObject arguments) throws Exception {
        JSONObject params = new JSONObject();
        params.put("name", name);
        params.put("arguments", arguments == null ? new JSONObject() : arguments);
        JSONObject res = callRpc("prompts/get", params, 60000);
        JSONArray messages = res.optJSONArray("messages");
        StringBuilder sb = new StringBuilder();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("[").append(m.optString("role", "user")).append("] ");
                Object content = m.opt("content");
                if (content instanceof JSONObject) {
                    JSONObject c = (JSONObject) content;
                    if ("text".equals(c.optString("type"))) sb.append(c.optString("text"));
                    else sb.append(c.toString());
                } else if (content instanceof JSONArray) {
                    JSONArray arr = (JSONArray) content;
                    for (int j = 0; j < arr.length(); j++) {
                        JSONObject c = arr.optJSONObject(j);
                        if (c != null && c.has("text")) sb.append(c.optString("text"));
                    }
                } else if (content != null) {
                    sb.append(String.valueOf(content));
                }
            }
        }
        return sb.toString();
    }

    public McpModels.ToolResult callTool(String name, JSONObject arguments) throws Exception {
        JSONObject params = new JSONObject();
        params.put("name", name);
        params.put("arguments", arguments == null ? new JSONObject() : arguments);
        JSONObject res = callRpc("tools/call", params, 120000);
        McpModels.ToolResult out = new McpModels.ToolResult();
        out.raw = res;
        out.isError = res.optBoolean("isError", false);
        out.toolName = name;

        StringBuilder text = new StringBuilder();
        JSONArray content = res.optJSONArray("content");
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject item = content.optJSONObject(i);
                if (item == null) continue;
                String type = item.optString("type", "text");
                if ("text".equals(type)) {
                    String t = item.optString("text", "");
                    if (text.length() > 0) text.append("\n");
                    text.append(t);
                } else if ("image".equals(type)) {
                    String data = item.optString("data", "");
                    String mime = item.optString("mimeType", "image/png");
                    if (!data.isEmpty()) out.images.add(new McpModels.ImageBlock(mime, data));
                } else if ("audio".equals(type)) {
                    if (text.length() > 0) text.append("\n");
                    text.append("[Audio response: ").append(item.optString("mimeType", "audio/wav")).append("]");
                } else if ("resource".equals(type)) {
                    JSONObject r = item.optJSONObject("resource");
                    if (r != null) {
                        if (text.length() > 0) text.append("\n");
                        if (r.has("text")) text.append(r.optString("text"));
                        else text.append("[Embedded resource: ").append(r.optString("uri", "")).append("]");
                    }
                } else if ("resource_link".equals(type)) {
                    if (text.length() > 0) text.append("\n");
                    text.append(item.optString("uri", ""));
                } else if (item.has("text")) {
                    if (text.length() > 0) text.append("\n");
                    text.append(item.optString("text"));
                }
            }
        }
        out.text = text.toString();
        JSONObject sc = res.optJSONObject("structuredContent");
        out.structuredContent = sc;
        return out;
    }

    public synchronized void close() {
        closed = true;
        initialized = false;
        cleanupSseOnly();
        String sid = sessionId;
        sessionId = null;
        if (mode == MODE_HTTP && sid != null && activePostUrl != null) {
            try {
                URL u = new URL(activePostUrl);
                HttpURLConnection conn = (HttpURLConnection) u.openConnection();
                conn.setRequestMethod("DELETE");
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);
                conn.setRequestProperty("Mcp-Session-Id", sid);
                applyAuthAndHeaders(conn, false);
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception ignored) {}
        }
        mode = MODE_UNINITIALIZED;
    }

    private void cleanupSseOnly() {
        sseOpen = false;
        try { if (sseInput != null) sseInput.close(); } catch (Exception ignored) {}
        try { if (sseConn != null) sseConn.disconnect(); } catch (Exception ignored) {}
        sseInput = null;
        sseConn = null;
        if (sseThread != null) { try { sseThread.interrupt(); } catch (Exception ignored) {} sseThread = null; }
    }
}
