package com.mylocal.plugins;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.*;

public class ConnectorRunner {
    private final GitHubClient gh;
    private final ConnectorStore store;

    public ConnectorRunner(ConnectorStore store) {
        this.store = store;
        this.gh = new GitHubClient();
        store.applyTokenToClient();
        GitHubClient.authToken = store.getGitHubToken();
    }

    public static String urlEnc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20"); }
        catch (Exception e) { return s == null ? "" : s; }
    }

    private String ghToken() { return store.getGitHubToken(); }

    public String githubHelp() {
        return "🐙 GitHub Connector — commands (use /github <cmd> or in Terminal: github <cmd>):\n"
                + "• whoami — show GitHub account for saved token\n"
                + "• repos [owner] — list your (or someone's) repositories\n"
                + "• repo owner/repo — repository details\n"
                + "• issues owner/repo [open|closed|all] — list issues\n"
                + "• issue owner/repo <number> — view issue + comments\n"
                + "• create_issue owner/repo <title> | <body> — open an issue\n"
                + "• comment owner/repo <number> <body> — comment on issue/PR\n"
                + "• close_issue owner/repo <number> — close an issue\n"
                + "• prs owner/repo — list pull requests\n"
                + "• create_pr owner/repo <headBranch> <baseBranch> <title> | <body>\n"
                + "• read owner/repo <path> [branch] — read a file (e.g. README.md)\n"
                + "• ls owner/repo [folder] — list directory contents\n"
                + "• write owner/repo <path> <commit message> | <file content> — create/update file\n"
                + "• commits owner/repo [count] — recent commits\n"
                + "• search_repos <query> / search_code <query>\n"
                + "• create_repo <name> [private] [description]\n\n"
                + "Tip: Public read commands work without a token. Add a free token in Plugins → Connectors for private repos and writing files/issues.";
    }

    public String githubErrorTokenHint() {
        return "A GitHub Personal Access Token is needed for this action.\n"
                + "1. Create one at https://github.com/settings/tokens/new?scopes=repo&description=MyLocal (check 'repo' for private repos & write access).\n"
                + "2. Open Plugins → Connectors → GitHub, paste your token, and tap Save & Test.\n"
                + "Tip: Public repos can still be read right now without a token (try /github repo owner/repo).";
    }

    private static String[] splitOwnerRepo(String token) {
        if (token == null) return null;
        String t = token.trim();
        if (t.startsWith("https://github.com/")) t = t.substring("https://github.com/".length());
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        String[] parts = t.split("/");
        if (parts.length == 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
            String repo = parts[1].endsWith(".git") ? parts[1].substring(0, parts[1].length() - 4) : parts[1];
            return new String[]{parts[0], repo};
        }
        return null;
    }

    private static boolean looksLikeOwnerRepo(String s) {
        return s != null && s.matches("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$") && !s.contains("://");
    }

    private static Map<String, String> extractKeyValues(String text) {
        Map<String, String> kv = new HashMap<String, String>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([A-Za-z_]+)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s]+))").matcher(text);
        while (m.find()) {
            String v = m.group(3) != null ? m.group(3) : (m.group(4) != null ? m.group(4) : m.group(5));
            kv.put(m.group(1).toLowerCase(Locale.US), v);
        }
        return kv;
    }

    private static String stripKvPairs(String text) {
        return text.replaceAll("([A-Za-z_]+)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s]+)", " ").replaceAll("\\s+", " ").trim();
    }

    public String runGitHub(String rawArgs) {
        store.applyTokenToClient();
        String s = rawArgs == null ? "" : rawArgs.trim();
        if (s.startsWith("/")) s = s.substring(1);
        if (s.toLowerCase(Locale.US).startsWith("github ")) s = s.substring(7).trim();
        if (s.toLowerCase(Locale.US).startsWith("gh ")) s = s.substring(3).trim();

        if (s.isEmpty() || s.equalsIgnoreCase("help") || s.equals("--help")) return githubHelp();

        List<String> toks = SkillItem.tokenizeArgs(s);
        String cmd = toks.get(0).toLowerCase(Locale.US);
        int sp = s.indexOf(' ');
        String rest = sp > 0 ? s.substring(sp + 1).trim() : "";
        Map<String, String> kv = extractKeyValues(rest);

        try {
            if (cmd.equals("whoami") || cmd.equals("me")) {
                if (ghToken().isEmpty()) return githubErrorTokenHint();
                GitHubClient.ApiResult r = gh.api("GET", "/user", null);
                if (!r.ok()) return "GitHub connection failed: " + r.summaryError();
                JSONObject o = r.json();
                store.setGitHubLogin(o.optString("login", ""));
                return "🐙 GitHub connected as @" + o.optString("login") + "\n"
                        + (o.optString("name").isEmpty() ? "" : "Name: " + o.optString("name") + "\n")
                        + "Public repos: " + o.optInt("public_repos") + " · Followers: " + o.optInt("followers") + "\n"
                        + "Token scopes: " + (r.scopes.isEmpty() ? "(fine-grained token)" : r.scopes);
            }

            if (cmd.equals("repos") || cmd.equals("my_repos") || cmd.equals("myrepos")) {
                String owner = kv.containsKey("owner") ? kv.get("owner") : (toks.size() > 1 ? toks.get(1) : "");
                String path;
                if (owner.isEmpty()) {
                    if (ghToken().isEmpty()) return githubErrorTokenHint() + "\nOr view public repos without a token: /github repos octocat";
                    path = "/user/repos?per_page=25&sort=updated";
                } else {
                    if (owner.equalsIgnoreCase(store.getGitHubLogin()) && !ghToken().isEmpty()) path = "/user/repos?per_page=25&sort=updated";
                    else path = "/users/" + GitHubClient.encSeg(owner) + "/repos?per_page=25&sort=updated";
                }
                GitHubClient.ApiResult r = gh.api("GET", path, null);
                if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                JSONArray arr = r.array();
                if (arr == null || arr.length() == 0) return "No repositories found.";
                StringBuilder sb = new StringBuilder("🐙 Repositories" + (owner.isEmpty() ? " (yours)" : " for " + owner) + " (" + arr.length() + "):\n");
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    sb.append(i + 1).append(". ").append(o.optString("full_name")).append(o.optBoolean("private") ? " 🔒" : "").append("\n   ★ ")
                            .append(o.optInt("stargazers_count"));
                    String lang = o.optString("language");
                    if (lang != null && !lang.isEmpty() && !"null".equals(lang)) sb.append(" · ").append(lang);
                    String desc = o.optString("description");
                    if (desc != null && !desc.isEmpty() && !"null".equals(desc)) {
                        sb.append(" — ").append(desc.length() > 90 ? desc.substring(0, 90) + "…" : desc);
                    }
                    sb.append("\n");
                }
                return sb.toString().trim();
            }

            // Commands requiring owner/repo
            String ownerRepoToken = null;
            for (int i = 1; i < toks.size(); i++) {
                if (looksLikeOwnerRepo(toks.get(i))) { ownerRepoToken = toks.get(i); break; }
            }
            if (ownerRepoToken != null) {
                String[] or = splitOwnerRepo(ownerRepoToken);
                if (or != null) {
                    String base = "/repos/" + GitHubClient.encSeg(or[0]) + "/" + GitHubClient.encSeg(or[1]);
                    int idxAfterRepo = -1;
                    for (int i = 1; i < toks.size(); i++) {
                        if (toks.get(i).equals(ownerRepoToken)) { idxAfterRepo = i; break; }
                    }
                    // Positional arguments after owner/repo (excluding key=value tokens)
                    List<String> pos = new ArrayList<String>();
                    for (int i = idxAfterRepo + 1; i < toks.size(); i++) {
                        if (!toks.get(i).contains("=")) pos.add(toks.get(i));
                    }

                    if (cmd.equals("repo") || cmd.equals("info")) {
                        GitHubClient.ApiResult r = gh.api("GET", base, null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONObject o = r.json();
                        return "🐙 " + o.optString("full_name") + (o.optBoolean("private") ? " (private 🔒)" : " (public)") + "\n"
                                + (o.optString("description").isEmpty() || "null".equals(o.optString("description")) ? "" : o.optString("description") + "\n")
                                + "★ " + o.optInt("stargazers_count") + " stars · 🍴 " + o.optInt("forks_count") + " forks · Issues: " + o.optInt("open_issues_count") + "\n"
                                + "Language: " + safeStr(o.optString("language"), "?") + " · Default branch: " + o.optString("default_branch", "main") + "\n"
                                + o.optString("html_url");
                    }

                    if (cmd.equals("issues")) {
                        String state = kv.containsKey("state") ? kv.get("state") : (!pos.isEmpty() ? pos.get(0) : "open");
                        if (!state.equals("open") && !state.equals("closed") && !state.equals("all")) state = "open";
                        GitHubClient.ApiResult r = gh.api("GET", base + "/issues?state=" + state + "&per_page=30&sort=updated", null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONArray arr = r.array();
                        StringBuilder sb = new StringBuilder();
                        int n = 0;
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o == null || o.has("pull_request")) continue; // filter PRs out of issue list
                                n++;
                                sb.append("#").append(o.optInt("number")).append(" [").append(o.optString("state")).append("] ")
                                        .append(o.optString("title")).append("\n   by @").append(o.optJSONObject("user") != null ? o.optJSONObject("user").optString("login") : "?")
                                        .append(" · 💬 ").append(o.optInt("comments")).append("\n");
                            }
                        }
                        if (n == 0) return "No " + state + " issues in " + or[0] + "/" + or[1] + ".";
                        return "🐙 Issues in " + or[0] + "/" + or[1] + " (" + state + "):\n" + sb.toString().trim();
                    }

                    if (cmd.equals("issue") || cmd.equals("get_issue")) {
                        String numStr = kv.containsKey("number") ? kv.get("number") : (!pos.isEmpty() ? pos.get(0) : "");
                        if (numStr.isEmpty() || !numStr.matches("\\d+")) return "Usage: /github issue " + or[0] + "/" + or[1] + " <number>";
                        GitHubClient.ApiResult r = gh.api("GET", base + "/issues/" + numStr, null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONObject o = r.json();
                        StringBuilder sb = new StringBuilder();
                        sb.append("🐙 Issue #").append(o.optInt("number")).append(" [").append(o.optString("state")).append("] ").append(o.optString("title")).append("\n");
                        sb.append(o.optString("html_url")).append("\n\n");
                        String body = o.optString("body", "");
                        if (!body.isEmpty() && !"null".equals(body)) sb.append(firstChars(body, 4000)).append("\n");
                        GitHubClient.ApiResult cr = gh.api("GET", base + "/issues/" + numStr + "/comments?per_page=10", null);
                        JSONArray comments = cr.ok() ? cr.array() : null;
                        if (comments != null && comments.length() > 0) {
                            sb.append("\n💬 Comments (").append(comments.length()).append(" shown):\n");
                            for (int i = 0; i < comments.length(); i++) {
                                JSONObject c = comments.optJSONObject(i);
                                if (c == null) continue;
                                String cb = safeStr(c.optString("body"), "");
                                sb.append("• @").append(c.optJSONObject("user") != null ? c.optJSONObject("user").optString("login") : "?")
                                        .append(": ").append(firstChars(cb, 600)).append("\n");
                            }
                        }
                        return sb.toString().trim();
                    }

                    if (cmd.equals("create_issue") || cmd.equals("new_issue")) {
                        if (ghToken().isEmpty()) return githubErrorTokenHint();
                        String title = kv.get("title");
                        String body = kv.get("body");
                        String strippedRest = stripKvPairs(rest); int ri = strippedRest.indexOf(ownerRepoToken); String restClean = (ri >= 0 ? strippedRest.substring(ri + ownerRepoToken.length()) : strippedRest).trim();
                        if (title == null || title.isEmpty()) {
                            int pipe = restClean.indexOf('|');
                            if (pipe >= 0) {
                                if (body == null) body = restClean.substring(pipe + 1).trim();
                                title = restClean.substring(0, pipe).trim();
                            } else {
                                title = restClean;
                            }
                        }
                        title = title == null ? "" : title.trim();
                        if (title.length() >= 2 && title.startsWith("\"") && title.endsWith("\"")) title = title.substring(1, title.length() - 1).trim();
                        if (title.isEmpty()) return "Usage: /github create_issue " + or[0] + "/" + or[1] + " Issue title | optional body";
                        JSONObject payload = new JSONObject();
                        payload.put("title", title);
                        if (body != null && !body.trim().isEmpty()) payload.put("body", body.trim());
                        GitHubClient.ApiResult r = gh.api("POST", base + "/issues", payload.toString());
                        if (!r.ok()) return "Failed to create issue: " + r.summaryError();
                        JSONObject o = r.json();
                        return "✅ Created issue #" + o.optInt("number") + ": " + o.optString("title") + "\n" + o.optString("html_url");
                    }

                    if (cmd.equals("comment")) {
                        if (ghToken().isEmpty()) return githubErrorTokenHint();
                        String num = !pos.isEmpty() ? pos.get(0) : kv.get("number");
                        if (num == null || !num.matches("\\d+")) return "Usage: /github comment " + or[0] + "/" + or[1] + " <number> <comment text>";
                        String body = pos.size() > 1 ? joinTokens(pos, 1) : kv.get("body");
                        if (body == null || body.trim().isEmpty()) return "Please provide the comment text.";
                        JSONObject payload = new JSONObject();
                        payload.put("body", body.trim());
                        GitHubClient.ApiResult r = gh.api("POST", base + "/issues/" + num + "/comments", payload.toString());
                        if (!r.ok()) return "Failed to add comment: " + r.summaryError();
                        return "✅ Comment posted on #" + num + "\n" + r.json().optString("html_url", "");
                    }

                    if (cmd.equals("close_issue") || cmd.equals("reopen_issue")) {
                        if (ghToken().isEmpty()) return githubErrorTokenHint();
                        String num = !pos.isEmpty() ? pos.get(0) : kv.get("number");
                        if (num == null || !num.matches("\\d+")) return "Usage: /github " + cmd + " " + or[0] + "/" + or[1] + " <number>";
                        JSONObject payload = new JSONObject();
                        payload.put("state", cmd.equals("close_issue") ? "closed" : "open");
                        GitHubClient.ApiResult r = gh.api("PATCH", base + "/issues/" + num, payload.toString());
                        if (!r.ok()) return "Failed to update issue: " + r.summaryError();
                        return "✅ Issue #" + num + " is now " + r.json().optString("state");
                    }

                    if (cmd.equals("prs") || cmd.equals("pulls")) {
                        String state = !pos.isEmpty() ? pos.get(0) : "open";
                        GitHubClient.ApiResult r = gh.api("GET", base + "/pulls?state=" + state + "&per_page=25", null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONArray arr = r.array();
                        if (arr == null || arr.length() == 0) return "No " + state + " pull requests in " + or[0] + "/" + or[1] + ".";
                        StringBuilder sb = new StringBuilder("🔀 Pull requests in " + or[0] + "/" + or[1] + " (" + state + "):\n");
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            JSONObject head = o.optJSONObject("head"), baseObj = o.optJSONObject("base");
                            sb.append("#").append(o.optInt("number")).append(" ").append(o.optString("title")).append("\n   ")
                                    .append(head != null ? head.optString("ref") : "?").append(" → ").append(baseObj != null ? baseObj.optString("ref") : "?")
                                    .append(" · ").append(o.optString("html_url")).append("\n");
                        }
                        return sb.toString().trim();
                    }

                    if (cmd.equals("pr")) {
                        String num = !pos.isEmpty() ? pos.get(0) : "";
                        if (num.isEmpty()) return "Usage: /github pr " + or[0] + "/" + or[1] + " <number>";
                        GitHubClient.ApiResult r = gh.api("GET", base + "/pulls/" + num, null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONObject o = r.json();
                        JSONObject head = o.optJSONObject("head"), bObj = o.optJSONObject("base");
                        return "🔀 PR #" + o.optInt("number") + " [" + o.optString("state") + (o.optBoolean("merged") ? ", merged" : "") + "] " + o.optString("title") + "\n"
                                + (head != null ? head.optString("ref") : "?") + " → " + (bObj != null ? bObj.optString("ref") : "?") + "\n"
                                + "+" + o.optInt("additions") + " / -" + o.optInt("deletions") + " across " + o.optInt("changed_files") + " files\n"
                                + o.optString("html_url") + "\n\n" + firstChars(safeStr(o.optString("body"), ""), 2000);
                    }

                    if (cmd.equals("create_pr")) {
                        if (ghToken().isEmpty()) return githubErrorTokenHint();
                        String head = kv.get("head"), b = kv.get("base");
                        int pipe = rest.indexOf('|');
                        String beforePipe = pipe >= 0 ? rest.substring(0, pipe) : rest;
                        String bodyText = pipe >= 0 ? rest.substring(pipe + 1).trim() : kv.get("body");
                        List<String> bpToks = new ArrayList<String>();
                        for (String t : SkillItem.tokenizeArgs(stripKvPairs(beforePipe))) {
                            if (!t.equals(ownerRepoToken)) bpToks.add(t);
                        }
                        if (head == null && bpToks.size() >= 1) head = bpToks.get(0);
                        if (b == null && bpToks.size() >= 2) b = bpToks.get(1);
                        String title = kv.get("title");
                        if ((title == null || title.isEmpty()) && bpToks.size() >= 3) title = joinTokens(bpToks, 2);
                        if (head == null || b == null || title == null || title.isEmpty()) {
                            return "Usage: /github create_pr " + or[0] + "/" + or[1] + " <headBranch> <baseBranch> <title> | <body>";
                        }
                        JSONObject payload = new JSONObject();
                        payload.put("title", title);
                        payload.put("head", head);
                        payload.put("base", b);
                        if (bodyText != null && !bodyText.isEmpty()) payload.put("body", bodyText);
                        GitHubClient.ApiResult r = gh.api("POST", base + "/pulls", payload.toString());
                        if (!r.ok()) return "Failed to create PR: " + r.summaryError();
                        return "✅ Created pull request #" + r.json().optInt("number") + "\n" + r.json().optString("html_url");
                    }

                    if (cmd.equals("read") || cmd.equals("cat") || cmd.equals("read_file")) {
                        String path = kv.containsKey("path") ? kv.get("path") : (!pos.isEmpty() ? pos.get(0) : "");
                        if (path.isEmpty()) return "Usage: /github read " + or[0] + "/" + or[1] + " <path> [branch]";
                        String ref = kv.containsKey("ref") ? kv.get("ref") : (pos.size() > 1 ? pos.get(1) : "");
                        String urlPath = base + "/contents/" + GitHubClient.encPath(path) + (ref.isEmpty() ? "" : "?ref=" + urlEnc(ref));
                        GitHubClient.ApiResult r = gh.api("GET", urlPath, null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        if (r.array() != null) return formatDirListing(r.array(), or[0] + "/" + or[1], path);
                        JSONObject o = r.json();
                        if ("dir".equals(o.optString("type"))) {
                            GitHubClient.ApiResult dr = gh.api("GET", base + "/contents/" + GitHubClient.encPath(path) + (ref.isEmpty() ? "" : "?ref=" + urlEnc(ref)), null);
                            return formatDirListing(dr.array(), or[0] + "/" + or[1], path);
                        }
                        String content = null;
                        String enc = o.optString("encoding", "");
                        if ("base64".equals(enc) && !o.optString("content").isEmpty()) {
                            try { content = new String(Base64Codec.decode(o.optString("content")), "UTF-8"); } catch (Exception e) { content = "(decode error)"; }
                        } else {
                            String dl = o.optString("download_url", "");
                            if (dl != null && dl.startsWith("http")) {
                                GitHubClient.ApiResult rawR = gh.request("GET", dl, null, 2 * 1024 * 1024);
                                if (rawR.ok()) content = rawR.body;
                            }
                        }
                        if (content == null) content = "(No inline content returned — file may be too large or empty)";
                        String out = "📄 " + or[0] + "/" + or[1] + ":" + path + " (" + o.optInt("size") + " bytes)\n\n" + content;
                        if (out.length() > 14000) out = out.substring(0, 14000) + "\n\n… (truncated at 14,000 chars — file has " + content.length() + " chars)";
                        return out;
                    }

                    if (cmd.equals("ls") || cmd.equals("dir") || cmd.equals("list")) {
                        String path = kv.containsKey("path") ? kv.get("path") : (!pos.isEmpty() ? pos.get(0) : "");
                        String ref = kv.containsKey("ref") ? kv.get("ref") : (pos.size() > 1 ? pos.get(1) : "");
                        GitHubClient.ApiResult r = gh.api("GET", base + "/contents/" + GitHubClient.encPath(path) + (ref.isEmpty() ? "" : "?ref=" + urlEnc(ref)), null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        if (r.array() != null) return formatDirListing(r.array(), or[0] + "/" + or[1], path);
                        return r.json().optString("path", path) + " (file)";
                    }

                    if (cmd.equals("write") || cmd.equals("write_file")) {
                        if (ghToken().isEmpty()) return githubErrorTokenHint();
                        String path = kv.containsKey("path") ? kv.get("path") : (!pos.isEmpty() ? pos.get(0) : "");
                        String restAfterRepo = stripKvPairs(rest);
                        int afterRepoIdx = restAfterRepo.indexOf(ownerRepoToken);
                        String tail = afterRepoIdx >= 0 ? restAfterRepo.substring(afterRepoIdx + ownerRepoToken.length()).trim() : "";
                        int pipe = tail.indexOf('|');
                        String message = kv.get("message");
                        String content = kv.get("content");
                        if (pipe >= 0) {
                            String left = tail.substring(0, pipe).trim();
                            // left = path + commit message
                            String leftRest = path.isEmpty() ? left : (left.startsWith(path) ? left.substring(path.length()).trim() : left);
                            if (content == null) content = tail.substring(pipe + 1).trim();
                            if (message == null) message = leftRest;
                        } else {
                            if (content == null && pos.size() > 1) content = joinTokens(pos, 1);
                            if (message == null) message = "Update " + path + " via MyLocal";
                        }
                        if (path.isEmpty() || content == null) {
                            return "Usage: /github write " + or[0] + "/" + or[1] + " path/to/file.txt Commit message | file content here";
                        }
                        String branch = kv.get("branch");
                        String refQ = (branch != null && !branch.isEmpty()) ? "?ref=" + urlEnc(branch) : "";
                        GitHubClient.ApiResult existing = gh.api("GET", base + "/contents/" + GitHubClient.encPath(path) + refQ, null);
                        JSONObject payload = new JSONObject();
                        payload.put("message", (message == null || message.isEmpty()) ? ("Update " + path) : message);
                        payload.put("content", Base64Codec.encode(content.getBytes("UTF-8")));
                        if (branch != null && !branch.isEmpty()) payload.put("branch", branch);
                        if (existing.ok() && existing.json() != null && existing.json().optString("sha") != null) {
                            payload.put("sha", existing.json().optString("sha"));
                        }
                        GitHubClient.ApiResult r = gh.api("PUT", base + "/contents/" + GitHubClient.encPath(path), payload.toString());
                        if (!r.ok()) return "Failed to write file: " + r.summaryError();
                        JSONObject cj = r.json().optJSONObject("commit");
                        return "✅ Committed " + path + " to " + or[0] + "/" + or[1] + "\n"
                                + (cj != null ? "Commit: " + cj.optString("html_url") : r.json().toString());
                    }

                    if (cmd.equals("commits")) {
                        int count = 15;
                        if (!pos.isEmpty()) { try { count = Math.max(1, Math.min(50, Integer.parseInt(pos.get(0)))); } catch (Exception ignored) {} }
                        GitHubClient.ApiResult r = gh.api("GET", base + "/commits?per_page=" + count, null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONArray arr = r.array();
                        StringBuilder sb = new StringBuilder("📝 Recent commits in " + or[0] + "/" + or[1] + ":\n");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o == null) continue;
                                JSONObject cm = o.optJSONObject("commit");
                                String msg = cm != null ? cm.optString("message", "").split("\n")[0] : "";
                                sb.append("• ").append(o.optString("sha").substring(0, 7)).append(" ").append(firstChars(msg, 90)).append("\n");
                            }
                        }
                        return sb.toString().trim();
                    }

                    if (cmd.equals("branches")) {
                        GitHubClient.ApiResult r = gh.api("GET", base + "/branches?per_page=40", null);
                        if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                        JSONArray arr = r.array();
                        StringBuilder sb = new StringBuilder("🌿 Branches in " + or[0] + "/" + or[1] + ":\n");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o != null) sb.append("• ").append(o.optString("name")).append(o.optBoolean("protected") ? " (protected)" : "").append("\n");
                            }
                        }
                        return sb.toString().trim();
                    }

                    return "Unknown GitHub command \"" + cmd + "\" for " + ownerRepoToken + ".\n\n" + githubHelp();
                }
            }

            // Search & create repo (no owner/repo positional needed)
            if (cmd.equals("search_repos") || cmd.equals("search")) {
                String q = kv.get("q") != null ? kv.get("q") : stripKvPairs(rest);
                if (q.isEmpty()) return "Usage: /github search_repos <query>";
                GitHubClient.ApiResult r = gh.api("GET", "/search/repositories?q=" + urlEnc(q) + "&per_page=10&sort=stars", null);
                if (!r.ok()) return "GitHub error: " + r.summaryError() + " (unauthenticated calls hit the 60/hr limit; save a token in Plugins → Connectors to get 5000/hr)";
                JSONArray items = r.json().optJSONArray("items");
                StringBuilder sb = new StringBuilder("🔍 Repositories matching \"" + q + "\":\n");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject o = items.optJSONObject(i);
                        if (o == null) continue;
                        sb.append("• ").append(o.optString("full_name")).append(" (★ ").append(o.optInt("stargazers_count")).append(")\n  ")
                                .append(firstChars(safeStr(o.optString("description"), ""), 110)).append("\n");
                    }
                }
                return sb.toString().trim();
            }

            if (cmd.equals("search_code")) {
                if (ghToken().isEmpty()) return githubErrorTokenHint() + "\n(GitHub's code search API requires authentication.)";
                String q = kv.get("q") != null ? kv.get("q") : stripKvPairs(rest);
                if (q.isEmpty()) return "Usage: /github search_code <query>  (e.g. repo:owner/repo className)";
                GitHubClient.ApiResult r = gh.api("GET", "/search/code?q=" + urlEnc(q) + "&per_page=10", null);
                if (!r.ok()) return "GitHub code search error: " + r.summaryError();
                JSONArray items = r.json().optJSONArray("items");
                StringBuilder sb = new StringBuilder("🔍 Code matches for \"" + q + "\":\n");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject o = items.optJSONObject(i);
                        if (o == null) continue;
                        sb.append("• ").append(o.optJSONObject("repository") != null ? o.optJSONObject("repository").optString("full_name") : "")
                                .append(":").append(o.optString("path")).append("\n  ").append(o.optString("html_url")).append("\n");
                    }
                }
                if (items == null || items.length() == 0) sb.append("No code matches found.");
                return sb.toString().trim();
            }

            if (cmd.equals("create_repo")) {
                if (ghToken().isEmpty()) return githubErrorTokenHint();
                String name = kv.get("name");
                if (name == null) name = toks.size() > 1 ? toks.get(1) : "";
                if (name.isEmpty()) return "Usage: /github create_repo <name> [private] [description]";
                boolean isPrivate = s.toLowerCase(Locale.US).contains(" private") || "true".equals(kv.get("private"));
                String desc = kv.get("description");
                if (desc == null && toks.size() > 2) {
                    StringBuilder db = new StringBuilder();
                    for (int i = 2; i < toks.size(); i++) {
                        String t = toks.get(i);
                        if (t.equalsIgnoreCase("private") || t.equalsIgnoreCase("public")) continue;
                        if (db.length() > 0) db.append(' ');
                        db.append(t);
                    }
                    desc = db.toString();
                }
                JSONObject payload = new JSONObject();
                payload.put("name", name);
                payload.put("private", isPrivate);
                payload.put("description", desc == null ? "Created with MyLocal" : desc);
                payload.put("auto_init", true);
                GitHubClient.ApiResult r = gh.api("POST", "/user/repos", payload.toString());
                if (!r.ok()) return "Failed to create repository: " + r.summaryError();
                return "✅ Created repository " + r.json().optString("full_name") + (isPrivate ? " (private)" : " (public)") + "\n" + r.json().optString("html_url");
            }

            String natural = tryNaturalGitHub(s);
            if (natural != null) return natural;
            return "Unrecognized GitHub command \"" + cmd + "\".\n\n" + githubHelp();
        } catch (Exception e) {
            return "GitHub connector error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static String joinTokens(List<String> toks, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < toks.size(); i++) { if (sb.length() > 0) sb.append(' '); sb.append(toks.get(i)); }
        return sb.toString();
    }

    private static String formatDirListing(JSONArray arr, String repoFull, String path) {
        StringBuilder sb = new StringBuilder("📁 " + repoFull + ":" + (path.isEmpty() ? "/" : path) + "\n");
        List<String> dirs = new ArrayList<String>(), files = new ArrayList<String>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String line = ("dir".equals(o.optString("type")) ? "📂 " : "📄 ") + o.optString("name")
                    + ("dir".equals(o.optString("type")) ? "/" : " (" + (o.optInt("size") / 1024) + " KB)");
            if ("dir".equals(o.optString("type"))) dirs.add(line); else files.add(line);
        }
        for (String d : dirs) sb.append(d).append("\n");
        for (String f : files) sb.append(f).append("\n");
        return sb.toString().trim();
    }

    /**
     * Natural language GitHub routing for @github <request> or auto-matched messages.
     * Returns null when the text isn't clearly a GitHub task.
     */
    public String tryNaturalGitHub(String text) {
        if (text == null) return null;
        String t = text.trim();
        String tl = t.toLowerCase(Locale.US);
        if (tl.startsWith("@github ")) return runGitHub(t.substring(8).trim());
        if (tl.startsWith("@github")) return githubHelp();

        // Must mention github or a clear owner/repo + github-ish intent
        boolean mentionsGh = tl.contains("github") || tl.contains("repo ") || tl.contains("repository") || tl.contains("pull request");
        String foundRepo = null;
        java.util.regex.Matcher um = java.util.regex.Pattern.compile("github\\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)").matcher(t);
        if (um.find()) foundRepo = um.group(1).replaceAll("\\.git$", "");
        if (foundRepo == null) {
            java.util.regex.Matcher rm = java.util.regex.Pattern.compile("(?<![\\w/.])([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)(?![\\w/])").matcher(t);
            while (rm.find()) {
                String cand = rm.group(1);
                String first = cand.split("/")[0];
                if (!first.equalsIgnoreCase("http") && !first.equalsIgnoreCase("https") && !cand.endsWith(".com") && cand.indexOf('.') < cand.indexOf('/')) {
                    // Avoid matching "src/Main.java" style code paths unless github mentioned
                    String ext = cand.substring(cand.lastIndexOf('.'));
                    if (ext.matches("\\.(java|py|js|ts|txt|md|json|xml|sh|png|jpg|pdf|kt|c|cpp)$")) continue;
                    foundRepo = cand;
                    break;
                }
            }
        }
        if (foundRepo == null) return null;
        if (!mentionsGh && !tl.matches(".*\\b(issues?|pull requests?|prs|readme|commits)\\b.*")) return null;

        if ((tl.contains("create") || tl.contains("open") || tl.contains("new") || tl.contains("make")) && tl.contains("issue")) {
            String afterColon = t.contains(":") ? t.substring(t.lastIndexOf(':') + 1).trim() : "";
            String title = afterColon;
            if (title.isEmpty()) {
                java.util.regex.Matcher qm = java.util.regex.Pattern.compile("\"([^\"]+)\"").matcher(t);
                if (qm.find()) title = qm.group(1);
            }
            if (title.isEmpty()) return "What should the issue title be? Example: /github create_issue " + foundRepo + " Fix login crash | Steps to reproduce…";
            return runGitHub("create_issue " + foundRepo + " " + title);
        }
        if (tl.contains("issue") && !tl.contains("create")) {
            java.util.regex.Matcher nm = java.util.regex.Pattern.compile("#?(\\d{1,6})\\b").matcher(t.substring(t.indexOf(foundRepo) + foundRepo.length()));
            if (nm.find()) return runGitHub("issue " + foundRepo + " " + nm.group(1));
            return runGitHub("issues " + foundRepo);
        }
        if (tl.contains("pull request") || tl.matches(".*\\bprs?\\b.*")) {
            return runGitHub("prs " + foundRepo);
        }
        if (tl.contains("readme")) return runGitHub("read " + foundRepo + " README.md");
        if (tl.contains("commit")) return runGitHub("commits " + foundRepo);
        if (tl.contains("file") || tl.contains("read ") || tl.contains("show ") || tl.contains("cat ")) {
            java.util.regex.Matcher fm = java.util.regex.Pattern.compile("([\\w.-]+\\.[a-zA-Z]{1,6})").matcher(t);
            while (fm.find()) {
                String f = fm.group(1);
                if (f.equalsIgnoreCase(foundRepo.split("/")[1])) continue;
                return runGitHub("read " + foundRepo + " " + f);
            }
        }
        if (tl.contains("repo")) return runGitHub("repo " + foundRepo);
        return runGitHub("repo " + foundRepo);
    }

    // ==================== Custom / REST Connectors ====================

    public String runCustom(CustomConnector c, String input) {
        String q = input == null ? "" : input.trim();
        if ("weather".equals(c.builtinKind)) return runWeather(q);
        if ("wikipedia".equals(c.builtinKind)) return runWikipedia(q);
        return runGenericHttp(c, q);
    }

    private String runWeather(String input) {
        String city = input == null ? "" : input.trim();
        String cl = city.toLowerCase(Locale.US);
        for (String prefix : new String[]{"weather in ", "weather at ", "weather for ", "temperature in ", "forecast for ", "forecast in ", "weather ", "temperature ", "forecast "}) {
            if (cl.startsWith(prefix)) { city = city.substring(prefix.length()).trim(); break; }
        }
        if (city.matches("(?i)^(what|what's|whats|how|is it|tell me|show me|get|check).*")) {
            int inIdx = cl.lastIndexOf(" in ");
            if (inIdx >= 0) city = city.substring(inIdx + 4).trim();
            else if (cl.startsWith("temperature ")) city = city.substring(12).trim();
        }
        city = city.replaceAll("(?i)\\s+(today|right now|now|currently)$", "").trim();
        city = city.replaceAll("[?.!,]+$", "").trim();
        if (city.isEmpty()) return "Which city? Example: weather in Tokyo";

        try {
            GitHubClient.ApiResult geo = gh.request("GET", "https://geocoding-api.open-meteo.com/v1/search?name=" + urlEnc(city) + "&count=1&language=en&format=json", null, 1024 * 1024);
            if (!geo.ok() || geo.json() == null) return "Weather geocoding failed: HTTP " + geo.code + " " + geo.errorMessage;
            JSONArray results = geo.json().optJSONArray("results");
            if (results == null || results.length() == 0) return "Couldn't find a city named \"" + city + "\". Try a larger nearby city or add country (e.g. Paris, France).";
            JSONObject loc = results.optJSONObject(0);
            double lat = loc.optDouble("latitude");
            double lon = loc.optDouble("longitude");
            String place = loc.optString("name", city) + (loc.optString("admin1").isEmpty() || "null".equals(loc.optString("admin1")) ? "" : ", " + loc.optString("admin1")) + ", " + loc.optString("country", "");

            String fUrl = "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                    + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m,precipitation"
                    + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=3";
            GitHubClient.ApiResult wr = gh.request("GET", fUrl, null, 2 * 1024 * 1024);
            if (!wr.ok() || wr.json() == null) return "Weather forecast request failed: HTTP " + wr.code;
            JSONObject wj = wr.json();
            JSONObject cur = wj.optJSONObject("current");
            JSONObject daily = wj.optJSONObject("daily");

            StringBuilder sb = new StringBuilder("🌤 Weather — " + place + "\n");
            if (cur != null) {
                int code = cur.optInt("weather_code", 0);
                sb.append(wmoEmoji(code) + " " + wmoText(code)).append("\n");
                sb.append("Temperature: ").append(cur.optDouble("temperature_2m")).append("°C");
                sb.append(" (feels like ").append(cur.optDouble("apparent_temperature")).append("°C)\n");
                sb.append("Humidity: ").append(cur.optInt("relative_humidity_2m")).append("% · Wind: ").append(cur.optDouble("wind_speed_10m")).append(" km/h");
                double prec = cur.optDouble("precipitation", 0);
                if (prec > 0) sb.append(" · Precipitation: ").append(prec).append(" mm");
                sb.append("\n");
            }
            if (daily != null) {
                JSONArray dates = daily.optJSONArray("time");
                JSONArray mx = daily.optJSONArray("temperature_2m_max");
                JSONArray mn = daily.optJSONArray("temperature_2m_min");
                JSONArray rain = daily.optJSONArray("precipitation_probability_max");
                JSONArray wcodes = daily.optJSONArray("weather_code");
                for (int i = 0; i < (dates != null ? Math.min(3, dates.length()) : 0); i++) {
                    String label = i == 0 ? "Today" : (i == 1 ? "Tomorrow" : dates.optString(i));
                    sb.append("\n• ").append(label).append(": ");
                    if (mx != null && mn != null) sb.append(mn.optDouble(i)).append("° / ").append(mx.optDouble(i)).append("°C");
                    if (wcodes != null && i < wcodes.length()) sb.append(", ").append(wmoText(wcodes.optInt(i)));
                    if (rain != null && i < rain.length() && !rain.isNull(i)) sb.append(" (rain ").append(rain.optInt(i)).append("%)");
                }
            }
            sb.append("\n\nSource: Open-Meteo live API (no API key needed).");
            return sb.toString();
        } catch (Exception e) {
            return "Weather connector error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static String wmoText(int code) {
        switch (code) {
            case 0: return "Clear sky";
            case 1: return "Mainly clear";
            case 2: return "Partly cloudy";
            case 3: return "Overcast";
            case 45: case 48: return "Foggy";
            case 51: case 53: case 55: return "Drizzle";
            case 56: case 57: return "Freezing drizzle";
            case 61: case 63: case 65: return "Rain";
            case 66: case 67: return "Freezing rain";
            case 71: case 73: case 75: case 77: return "Snow";
            case 80: case 81: case 82: return "Rain showers";
            case 85: case 86: return "Snow showers";
            case 95: case 96: case 99: return "Thunderstorms";
            default: return "Code " + code;
        }
    }

    private static String wmoEmoji(int code) {
        if (code == 0) return "☀️";
        if (code <= 3) return "⛅";
        if (code <= 48) return "🌫";
        if (code <= 67) return "🌧";
        if (code <= 86) return "❄️";
        return "⛈";
    }

    private String runWikipedia(String input) {
        String topic = input == null ? "" : input.trim();
        String tl = topic.toLowerCase(Locale.US);
        for (String p : new String[]{"wikipedia ", "wiki ", "what is ", "tell me about ", "search wikipedia for "}) {
            if (tl.startsWith(p)) { topic = topic.substring(p.length()).trim(); break; }
        }
        topic = topic.replaceAll("[?.!]+$", "").trim();
        if (topic.isEmpty()) return "What topic should I look up on Wikipedia? Example: wiki photosynthesis";

        try {
            String title = topic;
            GitHubClient.ApiResult r = wikiSummary(topic);
            if (r == null || !r.ok() || r.json() == null || r.json().optString("extract", "").isEmpty()) {
                // Search fallback
                GitHubClient.ApiResult sr = gh.request("GET", "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=" + urlEnc(topic) + "&format=json&srlimit=1", null, 1024 * 1024);
                if (sr.ok() && sr.json() != null) {
                    JSONObject q = sr.json().optJSONObject("query");
                    JSONArray srArr = q != null ? q.optJSONArray("search") : null;
                    if (srArr != null && srArr.length() > 0) {
                        title = srArr.optJSONObject(0).optString("title", topic);
                        r = wikiSummary(title);
                    }
                }
            }
            if (r == null || !r.ok() || r.json() == null) return "No Wikipedia article found for \"" + topic + "\" (HTTP " + (r == null ? -1 : r.code) + ").";
            JSONObject j = r.json();
            String extract = j.optString("extract", "");
            String t = j.optString("title", title);
            String url = "https://en.wikipedia.org/wiki/" + GitHubClient.encPath(t.replace(' ', '_'));
            JSONObject cu = j.optJSONObject("content_urls");
            if (cu != null && cu.optJSONObject("desktop") != null) url = cu.optJSONObject("desktop").optString("page", url);
            if (extract.isEmpty()) return "Wikipedia page found for \"" + t + "\", but it has no summary text.\n" + url;
            return "📚 " + t + " (Wikipedia)\n\n" + firstChars(extract, 5000) + "\n\nRead more: " + url;
        } catch (Exception e) {
            return "Wikipedia connector error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private GitHubClient.ApiResult wikiSummary(String title) {
        String u = "https://en.wikipedia.org/api/rest_v1/page/summary/" + urlEnc(title.replace(' ', '_'));
        return gh.request("GET", u, null, 2 * 1024 * 1024);
    }

    private String runGenericHttp(CustomConnector c, String input) {
        if (c.urlTemplate == null || !c.urlTemplate.startsWith("http")) {
            return "Connector \"" + c.name + "\" has an invalid URL template (must start with http:// or https://).";
        }
        String method = (c.method == null || c.method.trim().isEmpty()) ? "GET" : c.method.trim().toUpperCase(Locale.US);
        String urlStr;
        if (c.urlTemplate.contains("{input}")) {
            // URL-encode input when it lands in query or path segment
            urlStr = c.urlTemplate.replace("{input}", urlEnc(input)).replace("{query}", urlEnc(input));
        } else {
            urlStr = c.urlTemplate;
        }
        urlStr = urlStr.replace("{input_json}", stripOuterQuotes(JSONObject.quote(input))).replace("{input_raw}", input);

        String bodyStr = c.bodyTemplate == null ? "" : c.bodyTemplate
                .replace("{input_json}", stripOuterQuotes(JSONObject.quote(input)))
                .replace("{input}", input);
        // If body template had unquoted {input} placeholders for strings, replace raw quoted-escaped values safely:
        bodyStr = bodyStr.replace("{{input_raw}}", input);

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod(method);
            conn.setRequestProperty("User-Agent", "MyLocal-Android/1.4.0");
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");

            if (c.headers != null) {
                for (String line : c.headers.split("\n")) {
                    String l = line.trim();
                    if (l.isEmpty()) continue;
                    int colon = l.indexOf(':');
                    if (colon > 0) {
                        String k = l.substring(0, colon).trim();
                        String v = l.substring(colon + 1).trim().replace("{input}", input);
                        conn.setRequestProperty(k, v);
                    }
                }
            }
            if (!bodyStr.trim().isEmpty() && ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method))) {
                conn.setDoOutput(true);
                if (conn.getRequestProperty("Content-Type") == null) {
                    conn.setRequestProperty("Content-Type", bodyStr.trim().startsWith("{") || bodyStr.trim().startsWith("[")
                            ? "application/json; charset=utf-8" : "text/plain; charset=utf-8");
                }
                byte[] b = bodyStr.getBytes("UTF-8");
                OutputStream os = conn.getOutputStream();
                os.write(b);
                os.close();
            }

            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String raw = readStream(is, 8 * 1024 * 1024);

            String formatted = raw;
            try {
                String tr = raw.trim();
                if (tr.startsWith("{")) formatted = new JSONObject(tr).toString(2);
                else if (tr.startsWith("[")) formatted = new JSONArray(tr).toString(2);
            } catch (Exception ignored) {}

            StringBuilder sb = new StringBuilder();
            sb.append("🔌 ").append(c.name).append(" · HTTP ").append(code).append("\n\n");
            if (formatted.length() > 12000) formatted = formatted.substring(0, 12000) + "\n\n… (response truncated — " + formatted.length() + " chars total)";
            sb.append(formatted);
            return sb.toString();
        } catch (Exception e) {
            return "Connector \"" + c.name + "\" request failed: " + (e.getMessage() == null ? e.toString() : e.getMessage())
                    + "\nURL: " + urlStr;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String stripOuterQuotes(String jsonQuoted) {
        if (jsonQuoted != null && jsonQuoted.length() >= 2 && jsonQuoted.startsWith("\"") && jsonQuoted.endsWith("\"")) {
            return jsonQuoted.substring(1, jsonQuoted.length() - 1);
        }
        return jsonQuoted;
    }

    private static String readStream(InputStream is, int maxBytes) throws Exception {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
                total += n;
                if (total > maxBytes) break;
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { is.close(); } catch (Exception ignored) {}
        }
    }

    private static String safeStr(String s, String def) {
        return (s == null || s.isEmpty() || "null".equals(s)) ? def : s;
    }

    private static String firstChars(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
