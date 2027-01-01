package com.mylocal.plugins;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small GitHub REST + raw content client shared by Claude package installer and GitHub connector.
 */
public class GitHubClient {
    public static volatile String authToken = "";

    public static class ApiResult {
        public int code;
        public String body = "";
        public String errorMessage = "";
        public String scopes = "";

        public boolean ok() { return code >= 200 && code < 300; }

        public JSONObject json() {
            try { return new JSONObject(body); } catch (Exception e) { return null; }
        }

        public JSONArray array() {
            try { return new JSONArray(body); } catch (Exception e) { return null; }
        }

        public String summaryError() {
            if (code == 401) return "401 Bad credentials — check your GitHub Personal Access Token in Plugins → Connectors.";
            if (code == 403) return "403 Forbidden — " + (errorMessage.isEmpty() ? "rate limit or insufficient token permissions (repo scope needed for private repos)" : errorMessage);
            if (code == 404) return "404 Not found — repository/file may not exist, be private (token needs access), or path is wrong." + (errorMessage.isEmpty() || "Not Found".equals(errorMessage) ? "" : " (" + errorMessage + ")");
            if (code == 422) return "422 Validation failed — " + (errorMessage.isEmpty() ? "check fields/branch names" : errorMessage);
            return "HTTP " + code + (errorMessage.isEmpty() ? "" : ": " + errorMessage);
        }
    }

    public static class TreeInfo {
        public String commitSha = "";
        public List<String> blobs = new ArrayList<String>();
        public Set<String> dirs = new HashSet<String>();
        public boolean truncated = false;
    }

    private static class CacheEntry {
        TreeInfo tree;
        long at;
        CacheEntry(TreeInfo t) { tree = t; at = System.currentTimeMillis(); }
    }

    private static final Map<String, CacheEntry> TREE_CACHE = new ConcurrentHashMap<String, CacheEntry>();
    private static final long TREE_TTL_MS = 15 * 60 * 1000L;

    public static boolean isGitHubHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.US);
        return h.equals("github.com") || h.endsWith(".github.com") || h.equals("githubusercontent.com") || h.endsWith(".githubusercontent.com");
    }

    public static String encSeg(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%7E", "~");
        } catch (Exception e) {
            return s;
        }
    }

    public static String encPath(String path) {
        if (path == null || path.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String[] parts = path.split("/");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(encSeg(parts[i]));
        }
        return sb.toString();
    }

    public ApiResult api(String method, String pathOrUrl, String jsonBody) {
        String url = pathOrUrl.startsWith("http") ? pathOrUrl : ("https://api.github.com" + (pathOrUrl.startsWith("/") ? pathOrUrl : "/" + pathOrUrl));
        return request(method, url, jsonBody, 20 * 1024 * 1024);
    }

    public String rawText(String owner, String repo, String ref, String path, int maxBytes) {
        String url = "https://raw.githubusercontent.com/" + encSeg(owner) + "/" + encSeg(repo) + "/" + ref + "/" + encPath(path);
        ApiResult r = request("GET", url, null, maxBytes + 64 * 1024);
        if (!r.ok()) return null;
        if (r.body.getBytes().length > maxBytes) return r.body.substring(0, Math.min(r.body.length(), maxBytes));
        return r.body;
    }

    public ApiResult request(String method, String url, String jsonBody, int maxBytes) {
        ApiResult res = new ApiResult();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod(method);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "MyLocal-Android/1.4.0");
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/json;q=0.9, text/plain;q=0.8, */*;q=0.5");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            if (authToken != null && !authToken.trim().isEmpty() && isGitHubHost(conn.getURL().getHost())) {
                conn.setRequestProperty("Authorization", "Bearer " + authToken.trim());
            }
            if (jsonBody != null && ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method))) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] data = jsonBody.getBytes("UTF-8");
                OutputStream os = conn.getOutputStream();
                os.write(data);
                os.close();
            }
            res.code = conn.getResponseCode();
            String sc = conn.getHeaderField("X-OAuth-Scopes");
            res.scopes = sc == null ? "" : sc;
            InputStream is = res.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            res.body = readText(is, maxBytes);
            if (res.code >= 400) {
                JSONObject err = null;
                try { err = new JSONObject(res.body); } catch (Exception ignored) {}
                if (err != null) {
                    res.errorMessage = err.optString("message", "");
                    JSONArray errs = err.optJSONArray("errors");
                    if (errs != null && errs.length() > 0) {
                        String extra = errs.optJSONObject(0) != null ? errs.optJSONObject(0).optString("message", "") : "";
                        if (!extra.isEmpty() && !res.errorMessage.contains(extra)) res.errorMessage += " (" + extra + ")";
                    }
                } else {
                    res.errorMessage = res.body.length() > 200 ? res.body.substring(0, 200) : res.body;
                }
            }
            return res;
        } catch (Exception e) {
            res.code = -1;
            res.errorMessage = e.getMessage() == null ? e.toString() : e.getMessage();
            res.body = res.errorMessage;
            return res;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public byte[] downloadBytes(String url, int maxBytes) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "MyLocal-Android/1.4.0");
            if (authToken != null && !authToken.trim().isEmpty() && isGitHubHost(new URL(url).getHost())) {
                conn.setRequestProperty("Authorization", "Bearer " + authToken.trim());
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new RuntimeException("Download failed (HTTP " + code + ")");
            InputStream is = conn.getInputStream();
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[32768];
                int n, total = 0;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    total += n;
                    if (total > maxBytes) throw new RuntimeException("Archive is too large (limit " + (maxBytes / (1024 * 1024)) + " MB)");
                }
                return bos.toByteArray();
            } finally {
                try { is.close(); } catch (Exception ignored) {}
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String readText(InputStream is, int maxBytes) throws IOException {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
                total += n;
                if (total > maxBytes) break;
            }
            byte[] bytes = bos.toByteArray();
            return new String(bytes, "UTF-8");
        } finally {
            try { is.close(); } catch (Exception ignored) {}
        }
    }

    public TreeInfo getTree(String owner, String repo, String ref, boolean forceRefresh) {
        String key = owner + "/" + repo + "@" + (ref == null ? "HEAD" : ref);
        if (!forceRefresh) {
            CacheEntry ce = TREE_CACHE.get(key);
            if (ce != null && System.currentTimeMillis() - ce.at < TREE_TTL_MS) return ce.tree;
        }
        String branch = (ref == null || ref.trim().isEmpty()) ? "HEAD" : ref.trim();
        ApiResult r = api("GET", "/repos/" + encSeg(owner) + "/" + encSeg(repo) + "/git/trees/" + encPath(branch) + "?recursive=1", null);
        if (!r.ok() && branch.equals("HEAD")) {
            JSONObject repoInfo = api("GET", "/repos/" + encSeg(owner) + "/" + encSeg(repo), null).json();
            if (repoInfo != null) {
                String def = repoInfo.optString("default_branch", "main");
                branch = def;
                r = api("GET", "/repos/" + encSeg(owner) + "/" + encSeg(repo) + "/git/trees/" + encPath(branch) + "?recursive=1", null);
            }
        }
        if (!r.ok()) throw new RuntimeException("GitHub tree error: " + r.summaryError());
        JSONObject root = r.json();
        TreeInfo ti = new TreeInfo();
        ti.commitSha = root != null ? root.optString("sha", branch) : branch;
        if (ti.commitSha.isEmpty()) ti.commitSha = branch;
        ti.truncated = root != null && root.optBoolean("truncated", false);
        JSONArray tree = root != null ? root.optJSONArray("tree") : null;
        if (tree != null) {
            for (int i = 0; i < tree.length(); i++) {
                JSONObject t = tree.optJSONObject(i);
                if (t == null) continue;
                String p = t.optString("path", "");
                String type = t.optString("type", "");
                if ("blob".equals(type)) {
                    ti.blobs.add(p);
                    int sl = p.lastIndexOf('/');
                    while (sl > 0) {
                        ti.dirs.add(p.substring(0, sl));
                        sl = p.lastIndexOf('/', sl - 1);
                    }
                } else if ("tree".equals(type)) {
                    ti.dirs.add(p);
                }
            }
        }
        TREE_CACHE.put(key, new CacheEntry(ti));
        return ti;
    }
}
