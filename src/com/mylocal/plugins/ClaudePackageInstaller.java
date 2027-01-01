package com.mylocal.plugins;

import com.mylocal.mcp.McpServerConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.URI;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Installs Claude Skills (SKILL.md), slash commands (commands/*.md), subagents (agents/*.md),
 * Claude plugins (.claude-plugin/plugin.json + .mcp.json), Claude marketplaces (marketplace.json),
 * .zip / .skill archives, and pasted markdown.
 */
public class ClaudePackageInstaller {

    public interface ProgressCb {
        void onProgress(String message, int done, int total);
    }

    public static class MarketplaceEntry {
        public String name = "";
        public String description = "";
        public String sourceRepo = "";   // "owner/repo" (empty if non-GitHub external)
        public String sourceRef = "";    // branch/ref or "" (uses repo default)
        public String subPath = "";      // path inside sourceRepo
        public List<String> skillPaths = new ArrayList<String>(); // optional explicit skill dirs (repo-root-relative) from marketplace entry
        public String externalUrl = "";  // non-GitHub URL if source is not GitHub
        public String category = "";
        public String version = "";
        public String marketplaceRepo = "";
        public String marketplaceRef = "";
        public String marketplaceSubRoot = ""; // subdir inside marketplace repo containing .claude-plugin
        public String rawSourceLabel = "";
        public String installBlockedReason = "";

        public String locationSummary() {
            if (sourceRepo != null && !sourceRepo.isEmpty()) {
                return sourceRepo + (subPath != null && !subPath.isEmpty() ? "/" + subPath : "");
            }
            return externalUrl.isEmpty() ? "(relative)" : externalUrl;
        }

        public String targetInstallUrl() {
            if (sourceRepo != null && !sourceRepo.isEmpty()) {
                String u = "https://github.com/" + sourceRepo;
                if (sourceRef != null && !sourceRef.isEmpty()) {
                    u += (subPath != null && !subPath.isEmpty()) ? ("/tree/" + sourceRef + "/" + subPath) : ("/tree/" + sourceRef);
                } else if (subPath != null && !subPath.isEmpty()) {
                    u += "/tree/HEAD/" + subPath;
                }
                return u;
            }
            return externalUrl;
        }
    }

    public static class PendingMcp {
        public McpServerConfig cfg;
        public String groupKey = ""; // plugin root key this server belongs to
        public PendingMcp(McpServerConfig c, String g) { cfg = c; groupKey = g == null ? "" : g; }
    }

    public static class InstallReport {
        public boolean isMarketplace = false;
        public String marketplaceName = "";
        public String marketplaceRepoLabel = "";
        public List<MarketplaceEntry> marketplaceEntries = new ArrayList<MarketplaceEntry>();

        public List<SkillItem> items = new ArrayList<SkillItem>();
        public Map<String, Map<String, byte[]>> bundledByItemId = new HashMap<String, Map<String, byte[]>>();
        public Map<String, String> itemMcpGroup = new HashMap<String, String>();
        public List<PendingMcp> pendingMcp = new ArrayList<PendingMcp>();
        public Set<String> unresolvedVars = new TreeSet<String>();
        public List<String> skippedStdio = new ArrayList<String>();
        public List<String> notes = new ArrayList<String>();

        public String sourceLabel = "";
        public String sourceUrl = "";

        // Populated after finalizeInstall
        public int skillsAdded = 0, skillsUpdated = 0;
        public int commandsAdded = 0, commandsUpdated = 0;
        public int agentsAdded = 0, agentsUpdated = 0;
        public int mcpAdded = 0, mcpUpdated = 0;
        public List<String> installedNames = new ArrayList<String>();
        public List<String> mcpNamesSaved = new ArrayList<String>();

        public int countType(String t) {
            int n = 0;
            for (SkillItem s : items) if (t.equals(s.type)) n++;
            return n;
        }

        public String summaryText() {
            if (isMarketplace) {
                StringBuilder sb = new StringBuilder();
                sb.append("📚 Marketplace \"").append(marketplaceName).append("\" loaded — ")
                        .append(marketplaceEntries.size()).append(" plugin(s) available in the Marketplace tab.");
                return sb.toString();
            }
            StringBuilder sb = new StringBuilder();
            int totalAdded = skillsAdded + commandsAdded + agentsAdded;
            int totalUpd = skillsUpdated + commandsUpdated + agentsUpdated;
            sb.append("Installed from ").append(sourceLabel).append(":\n");
            sb.append("• ").append(skillsAdded + skillsUpdated).append(" skill(s) (").append(skillsAdded).append(" new, ").append(skillsUpdated).append(" updated)\n");
            sb.append("• ").append(commandsAdded + commandsUpdated).append(" slash command(s), ").append(agentsAdded + agentsUpdated).append(" agent(s)");
            if (mcpAdded + mcpUpdated > 0) {
                sb.append("\n• ").append(mcpAdded + mcpUpdated).append(" MCP server(s) added/updated");
                if (!mcpNamesSaved.isEmpty()) {
                    sb.append(" (").append(joinLimited(mcpNamesSaved, 6)).append(")");
                }
            }
            if (totalAdded == 0 && totalUpd == 0 && mcpAdded + mcpUpdated == 0) {
                sb.setLength(0);
                sb.append("No Claude skills, commands, agents, or HTTP MCP servers were found in ").append(sourceLabel).append(".");
                if (!notes.isEmpty()) sb.append("\nNotes: ").append(joinLimited(notes, 4));
            } else {
                if (!installedNames.isEmpty()) {
                    sb.append("\n\nNew items: ").append(joinLimited(installedNames, 14));
                }
                sb.append("\n\nHow to use:\n");
                sb.append("• Type /skill <name> [args] or /<command> [args] in chat\n");
                sb.append("• Ask naturally — enabled skills can auto-trigger\n");
                sb.append("• Open Plugins to view instructions, bundled files, or train your model on a skill.");
            }
            if (!skippedStdio.isEmpty()) {
                sb.append("\n\nSkipped ").append(skippedStdio.size()).append(" local (stdio) MCP server(s) that run local shell commands rather than HTTP URLs: ")
                        .append(joinLimited(skippedStdio, 4));
            }
            if (!unresolvedVars.isEmpty()) {
                List<String> vars = new ArrayList<String>(unresolvedVars);
                Collections.sort(vars);
                sb.append("\n\n⚠ API tokens still needed for full MCP auth (add in Plugins → Connectors → Plugin API Tokens, then Reinstall this plugin):\n• ")
                        .append(joinLimited(vars, 10)).append("\n(Until then, MCP servers requiring auth may reject calls with 401).");
            }
            if (!notes.isEmpty() && (totalAdded + totalUpd + mcpAdded + mcpUpdated) > 0) {
                sb.append("\n\nNotes:\n• ").append(joinLimited(notes, 5));
            }
            return sb.toString();
        }
    }

    private static String joinLimited(List<String> list, int max) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(list.size(), max);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            sb.append(list.get(i));
        }
        if (list.size() > max) sb.append(" and ").append(list.size() - max).append(" more");
        return sb.toString();
    }

    // ==================== GitHub URL / shorthand parsing ====================

    public static class RepoTarget {
        public String owner = "";
        public String repo = "";
        public String ref = "";      // branch/tag/commit or raw after /tree/ when unresolved
        public String subPath = "";  // path inside repo
        public boolean isFile = false;
        public String original = "";
        public boolean isZipUrl = false;
        public String zipUrl = "";
        public boolean isRawFile = false;
        public String rawOwner = "", rawRepo = "", rawRef = "", rawPath = "";
    }

    public static RepoTarget parseTarget(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;
        RepoTarget t = new RepoTarget();
        t.original = s;

        if (s.startsWith("github:")) s = s.substring("github:".length());

        if (s.startsWith("http://") || s.startsWith("https://")) {
            String lower = s.toLowerCase(Locale.US);
            if (lower.contains("codeload.github.com") || lower.endsWith(".zip") || lower.contains("/archive/")) {
                t.isZipUrl = true;
                t.zipUrl = s;
                return t;
            }
            try {
                URI uri = URI.create(s);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
                String path = uri.getPath() == null ? "" : uri.getPath();
                while (path.startsWith("/")) path = path.substring(1);
                String[] parts = path.split("/");
                if (host.equals("raw.githubusercontent.com") && parts.length >= 4) {
                    t.isRawFile = true;
                    t.rawOwner = parts[0];
                    t.rawRepo = parts[1];
                    t.rawRef = parts[2];
                    StringBuilder pb = new StringBuilder();
                    for (int i = 3; i < parts.length; i++) { if (pb.length() > 0) pb.append('/'); pb.append(parts[i]); }
                    t.rawPath = pb.toString();
                    t.owner = t.rawOwner; t.repo = t.rawRepo; t.ref = t.rawRef; t.subPath = t.rawPath; t.isFile = true;
                    return t;
                }
                if (host.equals("github.com") && parts.length >= 2) {
                    t.owner = parts[0];
                    t.repo = parts[1];
                    if (t.repo.endsWith(".git")) t.repo = t.repo.substring(0, t.repo.length() - 4);
                    if (parts.length >= 4 && ("tree".equals(parts[2]) || "blob".equals(parts[2]))) {
                        StringBuilder rest = new StringBuilder();
                        for (int i = 3; i < parts.length; i++) { if (rest.length() > 0) rest.append('/'); rest.append(parts[i]); }
                        t.ref = rest.toString(); // resolved later via /commits/{ref}
                        t.isFile = "blob".equals(parts[2]);
                    } else if (parts.length >= 3 && "releases".equals(parts[2])) {
                        // github.com/owner/repo/releases/download/tag/file.zip
                        if (lower.endsWith(".zip")) { t.isZipUrl = true; t.zipUrl = s; return t; }
                        return null;
                    }
                    return t;
                }
            } catch (Exception ignored) {}
            return null;
        }

        // Bare owner/repo[/sub/path]
        if (s.matches("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(/.*)?$")) {
            String[] parts = s.split("/");
            t.owner = parts[0];
            t.repo = parts[1];
            if (t.repo.endsWith(".git")) t.repo = t.repo.substring(0, t.repo.length() - 4);
            if (parts.length > 2) {
                StringBuilder sb = new StringBuilder();
                for (int i = 2; i < parts.length; i++) { if (sb.length() > 0) sb.append('/'); sb.append(parts[i]); }
                t.subPath = sb.toString();
            }
            return t;
        }
        return null;
    }

    private static class ResolvedRepo {
        String owner, repo, branchLabel, commitSha, subPath;
        boolean isFile;
        String scopeLabel;
    }

    private ResolvedRepo resolveRepoTarget(GitHubClient gh, RepoTarget t, ProgressCb cb) {
        ResolvedRepo r = new ResolvedRepo();
        r.owner = t.owner;
        r.repo = t.repo;
        r.isFile = t.isFile;
        if (t.ref != null && !t.ref.isEmpty()) {
            if (t.ref.matches("[0-9a-fA-F]{40}")) {
                // Full commit SHA already given (common for marketplace pinned sources) — zero extra API calls
                r.branchLabel = t.ref;
                r.commitSha = t.ref;
                r.subPath = t.subPath == null ? "" : t.subPath;
            } else {
            // Resolve branch (may contain '/') from left to right using lightweight commit lookup
            String[] segs = t.ref.split("/");
            StringBuilder cand = new StringBuilder();
            String foundSha = null, foundRef = null, remaining = "";
            for (int i = 0; i < segs.length; i++) {
                if (cand.length() > 0) cand.append('/');
                cand.append(segs[i]);
                GitHubClient.ApiResult cr = gh.api("GET", "/repos/" + GitHubClient.encSeg(r.owner) + "/" + GitHubClient.encSeg(r.repo)
                        + "/commits/" + GitHubClient.encPath(cand.toString()), null);
                if (cr.ok()) {
                    JSONObject cj = cr.json();
                    foundSha = cj != null ? cj.optString("sha", "") : cand.toString();
                    foundRef = cand.toString();
                    StringBuilder rb = new StringBuilder();
                    for (int k = i + 1; k < segs.length; k++) { if (rb.length() > 0) rb.append('/'); rb.append(segs[k]); }
                    remaining = rb.toString();
                    break;
                }
            }
            if (foundRef == null) {
                throw new RuntimeException("Could not find branch/tag/ref \"" + t.ref + "\" in " + r.owner + "/" + r.repo);
            }
            r.branchLabel = foundRef;
            r.commitSha = foundSha;
            r.subPath = remaining;
            }
        } else {
            GitHubClient.TreeInfo ti = gh.getTree(r.owner, r.repo, null, false);
            r.branchLabel = "HEAD";
            r.commitSha = ti.commitSha;
            r.subPath = t.subPath == null ? "" : t.subPath;
        }
        if (r.subPath == null) r.subPath = "";
        while (r.subPath.startsWith("/")) r.subPath = r.subPath.substring(1);
        if (!r.isFile && !r.subPath.isEmpty()) {
            try {
                GitHubClient.TreeInfo tiCheck = gh.getTree(r.owner, r.repo, r.commitSha, false);
                if (tiCheck.blobs.contains(r.subPath)) r.isFile = true;
            } catch (Exception treeErr) {
                if (r.subPath.toLowerCase(Locale.US).endsWith(".md")) r.isFile = true;
            }
        }
        while (r.subPath.endsWith("/")) r.subPath = r.subPath.substring(0, r.subPath.length() - 1);
        r.scopeLabel = r.owner + "/" + r.repo + (r.subPath.isEmpty() ? "" : "/" + r.subPath);
        return r;
    }

    // ==================== Public entry points ====================

    public InstallReport inspectGitHub(GitHubClient gh, String input, ProgressCb cb) throws Exception {
        RepoTarget t = parseTarget(input);
        if (t == null) {
            throw new RuntimeException("Not a recognized GitHub URL or owner/repo.\nExamples:\n• anthropics/skills\n• https://github.com/anthropics/skills/tree/main/skills/pdf\n• https://github.com/anthropics/claude-plugins-official");
        }
        if (t.isZipUrl) {
            progress(cb, "Downloading archive…", 0, 1);
            byte[] zipBytes = gh.downloadBytes(t.zipUrl, 80 * 1024 * 1024);
            progress(cb, "Extracting archive…", 1, 1);
            return inspectZip(new ByteArrayInputStream(zipBytes), t.zipUrl, null);
        }

        try {
            ResolvedRepo r;
            if (t.isRawFile) {
                r = new ResolvedRepo();
                r.owner = t.rawOwner; r.repo = t.rawRepo; r.branchLabel = t.rawRef; r.subPath = t.rawPath; r.isFile = true;
                if (t.rawRef.matches("[0-9a-fA-F]{40}")) r.commitSha = t.rawRef;
                else {
                    GitHubClient.ApiResult cr = gh.api("GET", "/repos/" + r.owner + "/" + r.repo + "/commits/" + GitHubClient.encPath(t.rawRef), null);
                    r.commitSha = (cr.ok() && cr.json() != null) ? cr.json().optString("sha", t.rawRef) : t.rawRef;
                }
                r.scopeLabel = r.owner + "/" + r.repo + "/" + r.subPath;
            } else {
                r = resolveRepoTarget(gh, t, cb);
            }

            String canonicalUrl = "https://github.com/" + r.owner + "/" + r.repo;
            String scopeUrl = canonicalUrl + (r.subPath.isEmpty() ? "" : ("/tree/" + r.branchLabel + "/" + r.subPath));

            // Single file install (blob URL or raw file URL)
            if (r.isFile) {
                GitHubFileSource src = new GitHubFileSource(gh, r.owner, r.repo, r.commitSha, null);
                String content = src.readText(r.subPath, 2 * 1024 * 1024);
                if (content == null) throw new RuntimeException("File not found on GitHub: " + r.subPath);
                return buildSingleFileReport(content, r.subPath, r.owner + "/" + r.repo, r.branchLabel, r.scopeLabel, scopeUrl);
            }

            GitHubFileSource src = new GitHubFileSource(gh, r.owner, r.repo, r.commitSha, r.subPath);

            // Check for marketplace.json at scope root
            String mpPath = findMarketplaceManifest(src, r.subPath);
            if (mpPath != null) {
                InstallReport mp = new InstallReport();
                mp.isMarketplace = true;
                mp.sourceLabel = r.scopeLabel;
                mp.sourceUrl = scopeUrl;
                String mpDir = marketplaceRootDir(mpPath);
                String text = src.readText(mpPath, 4 * 1024 * 1024);
                parseMarketplaceJson(mp, text, r.owner + "/" + r.repo, r.branchLabel, mpDir);
                return mp;
            }

            return scanSource(src, r.subPath, r.scopeLabel, scopeUrl, cb);
        } catch (Exception apiPathErr) {
            String owner = t.isRawFile ? t.rawOwner : t.owner;
            String repo = t.isRawFile ? t.rawRepo : t.repo;
            progress(cb, "GitHub API unavailable (" + shortErr(apiPathErr) + ") — trying direct archive download…", 0, 1);
            List<String[]> candidates = new ArrayList<String[]>();
            if (t.isRawFile) {
                candidates.add(new String[]{t.rawRef, t.rawPath == null ? "" : t.rawPath});
            } else if (t.ref != null && !t.ref.isEmpty()) {
                String combined = t.ref + (t.subPath != null && !t.subPath.isEmpty() ? "/" + t.subPath : "");
                if (combined.matches("[0-9a-fA-F]{40}")) {
                    candidates.add(new String[]{combined, ""});
                } else {
                    String[] segs = combined.split("/");
                    int maxI = Math.min(segs.length, 5);
                    for (int ci = 1; ci <= maxI; ci++) {
                        StringBuilder rb = new StringBuilder(), sb2 = new StringBuilder();
                        for (int k = 0; k < ci; k++) { if (rb.length() > 0) rb.append('/'); rb.append(segs[k]); }
                        for (int k = ci; k < segs.length; k++) { if (sb2.length() > 0) sb2.append('/'); sb2.append(segs[k]); }
                        candidates.add(new String[]{rb.toString(), sb2.toString()});
                    }
                }
            } else {
                candidates.add(new String[]{"HEAD", t.subPath == null ? "" : t.subPath});
            }
            Exception lastCodeloadErr = null;
            for (String[] cand : candidates) {
                try {
                    InstallReport fb = inspectViaCodeload(gh, owner, repo, cand[0], cand[1], false, null, null, cb);
                    fb.notes.add(0, "Used direct GitHub archive download because GitHub API lookup failed (" + shortErr(apiPathErr) + ").");
                    return fb;
                } catch (Exception codeloadErr) {
                    lastCodeloadErr = codeloadErr;
                    if (t.isRawFile || (t.ref != null && t.ref.matches("[0-9a-fA-F]{40}")) || (t.ref == null || t.ref.isEmpty())) break;
                }
            }
            throw new RuntimeException("GitHub fetch failed: " + shortErr(apiPathErr)
                    + (lastCodeloadErr != null ? " (archive fallback also failed: " + shortErr(lastCodeloadErr) + ")" : ""));
        }
    }

    private static String shortErr(Exception e) {
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.toString();
        m = m.replaceAll("\\s+", " ").trim();
        return m.length() > 160 ? m.substring(0, 160) + "…" : m;
    }

    private InstallReport inspectResolvedGitHub(GitHubClient gh, ResolvedRepo r, ProgressCb cb) throws Exception {
        String canonicalUrl = "https://github.com/" + r.owner + "/" + r.repo;
        String scopeUrl = canonicalUrl + (r.subPath.isEmpty() ? "" : ("/tree/" + r.branchLabel + "/" + r.subPath));

        // Single file install (blob URL or raw file URL)
        if (r.isFile) {
            GitHubFileSource src = new GitHubFileSource(gh, r.owner, r.repo, r.commitSha, null);
            String content = src.readText(r.subPath, 2 * 1024 * 1024);
            if (content == null) throw new RuntimeException("File not found on GitHub: " + r.subPath);
            return buildSingleFileReport(content, r.subPath, r.owner + "/" + r.repo, r.branchLabel, r.scopeLabel, scopeUrl);
        }

        GitHubFileSource src = new GitHubFileSource(gh, r.owner, r.repo, r.commitSha, r.subPath);

        // Check for marketplace.json at scope root
        String mpPath = findMarketplaceManifest(src, r.subPath);
        if (mpPath != null) {
            InstallReport mp = new InstallReport();
            mp.isMarketplace = true;
            mp.sourceLabel = r.scopeLabel;
            mp.sourceUrl = scopeUrl;
            String mpDir = marketplaceRootDir(mpPath);
            String text = src.readText(mpPath, 4 * 1024 * 1024);
            parseMarketplaceJson(mp, text, r.owner + "/" + r.repo, r.branchLabel, mpDir);
            return mp;
        }

        return scanSource(src, r.subPath, r.scopeLabel, scopeUrl, cb);
    }

    /** Public so callers can also install directly from a codeload archive without api.github.com rate limits. */
    public InstallReport inspectViaCodeload(GitHubClient gh, String owner, String repo, String ref, String subScope,
                                            boolean forceScanOnly, Set<String> allowSkillDirsRepoRel,
                                            String labelOverride, ProgressCb cb) throws Exception {
        String useRef = (ref == null || ref.trim().isEmpty()) ? "HEAD" : ref.trim();
        String zipUrl = "https://codeload.github.com/" + GitHubClient.encSeg(owner) + "/" + GitHubClient.encSeg(repo) + "/zip/" + GitHubClient.encPath(useRef);
        progress(cb, "Downloading repository archive from GitHub…", 0, 1);
        byte[] zipBytes = gh.downloadBytes(zipUrl, 100 * 1024 * 1024);
        ZipBytesFileSource zsrc = new ZipBytesFileSource(zipBytes);

        String cleanSub = subScope == null ? "" : trimSlashes(subScope);
        String scopeUrl = "https://github.com/" + owner + "/" + repo + (cleanSub.isEmpty() ? "" : "/tree/" + useRef + "/" + cleanSub);
        String scopeLabel = labelOverride != null ? labelOverride : (owner + "/" + repo + (cleanSub.isEmpty() ? "" : "/" + cleanSub));

        if (!forceScanOnly) {
            if (!cleanSub.isEmpty() && zsrc.hasFile(cleanSub)) {
                String content = zsrc.readText(cleanSub, 2 * 1024 * 1024);
                InstallReport one = buildSingleFileReport(content, cleanSub, owner + "/" + repo, useRef, scopeLabel, scopeUrl);
                if (one != null) return one;
            }
            String mpPath = findMarketplaceManifest(zsrc, cleanSub);
            if (mpPath != null) {
                InstallReport mp = new InstallReport();
                mp.isMarketplace = true;
                mp.sourceLabel = scopeLabel;
                mp.sourceUrl = scopeUrl;
                String mpDir = marketplaceRootDir(mpPath);
                String text = zsrc.readText(mpPath, 4 * 1024 * 1024);
                parseMarketplaceJson(mp, text, owner + "/" + repo, useRef, mpDir);
                return mp;
            }
        }
        InstallReport rep = scanSource(zsrc, cleanSub, scopeLabel, scopeUrl, cb, allowSkillDirsRepoRel);
        if (labelOverride != null) rep.sourceLabel = labelOverride + " (" + owner + "/" + repo + ")";
        return rep;
    }

    private static InstallReport buildSingleFileReport(String content, String subPathFull, String ownerRepo, String branchLabel, String scopeLabel, String scopeUrl) {
        if (content == null) return null;
        InstallReport rep = new InstallReport();
        rep.sourceLabel = scopeLabel;
        rep.sourceUrl = scopeUrl;
        String low = subPathFull.toLowerCase(Locale.US);
        if (low.endsWith(".json")) {
            parseMcpJsonInto(rep, content, "", baseNameNoExt(subPathFull));
            if (rep.pendingMcp.isEmpty() && low.endsWith("marketplace.json")) {
                rep.isMarketplace = true;
                parseMarketplaceJson(rep, content, ownerRepo, branchLabel, marketplaceRootDir(subPathFull));
            }
            return rep;
        }
        String fallbackName = baseNameNoExt(subPathFull);
        if (fallbackName.equalsIgnoreCase("SKILL")) fallbackName = new File(parentDir(subPathFull)).getName();
        SkillItem item = buildItemFromMarkdown(content, fallbackName, guessTypeFromPath(subPathFull), scopeLabel, scopeUrl, "", ownerRepo, subPathFull);
        if (item != null) {
            item.pluginName = "";
            rep.items.add(item);
        }
        return rep;
    }

    private static class ZipBytesFileSource implements FileSource {
        final Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
        List<String> cachedList;

        ZipBytesFileSource(byte[] zipBytes) throws IOException {
            String commonPrefix = null;
            ZipInputStream probe = new ZipInputStream(new ByteArrayInputStream(zipBytes));
            try {
                ZipEntry e;
                while ((e = probe.getNextEntry()) != null) {
                    String n = e.getName().replace('\\', '/');
                    if (n.startsWith("__MACOSX/") || n.contains("/__MACOSX/")) continue;
                    int slash = n.indexOf('/');
                    String top = slash >= 0 ? n.substring(0, slash + 1) : "";
                    if (top.isEmpty()) { commonPrefix = ""; break; }
                    if (commonPrefix == null) commonPrefix = top;
                    else if (!commonPrefix.equals(top)) { commonPrefix = ""; break; }
                }
            } finally { try { probe.close(); } catch (Exception ignored) {} }
            final String strip = commonPrefix == null ? "" : commonPrefix;

            ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes));
            long totalBytes = 0;
            try {
                ZipEntry e;
                byte[] buf = new byte[32768];
                while ((e = zis.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String n = e.getName().replace('\\', '/');
                    if (!strip.isEmpty() && n.startsWith(strip)) n = n.substring(strip.length());
                    if (n.isEmpty() || n.startsWith("../") || n.contains("/../") || n.startsWith("/")) continue;
                    if (n.startsWith("__MACOSX/") || !isRelevantPath(n)) continue;
                    if (files.size() >= 20000) break;
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    int r, entryBytes = 0;
                    boolean overCap = false;
                    while ((r = zis.read(buf)) != -1) {
                        bos.write(buf, 0, r);
                        entryBytes += r;
                        totalBytes += r;
                        if (entryBytes > 4 * 1024 * 1024 || totalBytes > 96 * 1024 * 1024) { overCap = true; break; }
                    }
                    if (overCap) continue;
                    files.put(n, bos.toByteArray());
                }
            } finally { try { zis.close(); } catch (Exception ignored) {} }
        }

        boolean hasFile(String path) { return files.containsKey(path); }

        @Override public List<String> listAllFiles() {
            if (cachedList == null) cachedList = new ArrayList<String>(files.keySet());
            return cachedList;
        }

        @Override public String readText(String relPath, int maxBytes) {
            byte[] b = readBytes(relPath, maxBytes);
            return b == null ? null : new String(b, java.nio.charset.Charset.forName("UTF-8"));
        }

        @Override public byte[] readBytes(String relPath, int maxBytes) {
            byte[] b = files.get(relPath);
            if (b == null) return null;
            if (b.length <= maxBytes) return b;
            byte[] cut = new byte[maxBytes];
            System.arraycopy(b, 0, cut, 0, maxBytes);
            return cut;
        }
    }

    public InstallReport inspectZip(InputStream zipIn, String label, ProgressCb cb) throws Exception {
        return inspectZip(zipIn, label, null, cb);
    }

    public InstallReport inspectZip(InputStream zipIn, String label, File parentDirForTemp, ProgressCb cb) throws Exception {
        File baseTmp = parentDirForTemp != null ? parentDirForTemp : new File(System.getProperty("java.io.tmpdir", "."));
        File tmpRoot = new File(baseTmp, "mylocal_skill_import_" + System.currentTimeMillis());
        tmpRoot.mkdirs();
        try {
            extractZipSafely(zipIn, tmpRoot, cb);
            // Unwrap single wrapper directory (e.g. repo-main/) if present
            File root = tmpRoot;
            File[] entries = tmpRoot.listFiles();
            List<File> nonMeta = new ArrayList<File>();
            if (entries != null) {
                for (File f : entries) {
                    String n = f.getName();
                    if (n.equals("__MACOSX") || n.equals(".DS_Store")) continue;
                    nonMeta.add(f);
                }
            }
            if (nonMeta.size() == 1 && nonMeta.get(0).isDirectory()) {
                root = nonMeta.get(0);
            }

            LocalDirFileSource src = new LocalDirFileSource(root);
            InstallReport rep = scanSource(src, "", label == null ? "ZIP archive" : label, label == null ? "" : label, cb);

            // If a marketplace.json was inside the zip and it has relative local plugin sources not found at root, scan their dirs too
            String mpRel = findMarketplaceManifest(src, "");
            if (mpRel != null && rep.items.isEmpty()) {
                String text = src.readText(mpRel, 4 * 1024 * 1024);
                InstallReport tmp = new InstallReport();
                String mpDir = marketplaceRootDir(mpRel);
                parseMarketplaceJson(tmp, text, label == null ? "archive" : label, "", mpDir);
                Set<String> localPaths = new HashSet<String>();
                for (MarketplaceEntry e : tmp.marketplaceEntries) {
                    if (!e.subPath.isEmpty() && (e.sourceRepo == null || e.sourceRepo.equals(label))) {
                        localPaths.add(e.subPath);
                    }
                }
                for (String lp : localPaths) {
                    InstallReport sub = scanSource(src, lp, label == null ? "ZIP archive" : label, label, cb);
                    mergeInto(rep, sub);
                }
            }
            return rep;
        } finally {
            SkillStore.deleteRecursively(tmpRoot);
        }
    }

    public SkillItem installPastedMarkdown(String markdown, String name, String type, String sourceLabel) {
        String fallback = (name == null || name.trim().isEmpty()) ? "custom-skill" : name.trim();
        String url = "pasted://" + SkillItem.slug(sourceLabel == null ? "user" : sourceLabel) + "/" + SkillItem.slug(fallback);
        SkillItem item = buildItemFromMarkdown(markdown, fallback, type == null ? "skill" : type, sourceLabel == null ? "Pasted by user" : sourceLabel, url, "", url, url + "|" + fallback);
        return item;
    }

    public InstallReport loadMarketplaceEntryItems(GitHubClient gh, MarketplaceEntry entry, ProgressCb cb) throws Exception {
        if (entry.installBlockedReason != null && !entry.installBlockedReason.isEmpty()) {
            throw new RuntimeException(entry.installBlockedReason);
        }
        if (entry.sourceRepo != null && !entry.sourceRepo.isEmpty()) {
            String[] orp = entry.sourceRepo.split("/", 2);
            String eRef = (entry.sourceRef != null && !entry.sourceRef.isEmpty()) ? entry.sourceRef : "HEAD";
            String eSub = entry.subPath == null ? "" : entry.subPath;
            Set<String> allowDirs = entry.skillPaths.isEmpty() ? null : new HashSet<String>(entry.skillPaths);
            try {
                String input = entry.targetInstallUrl();
                RepoTarget t = parseTarget(input);
                if (t == null) throw new RuntimeException("Invalid plugin source for " + entry.name);
                ResolvedRepo r = resolveRepoTarget(gh, t, cb);
                String scopeUrl = "https://github.com/" + r.owner + "/" + r.repo + (r.subPath.isEmpty() ? "" : "/tree/" + r.branchLabel + "/" + r.subPath);
                GitHubFileSource src = new GitHubFileSource(gh, r.owner, r.repo, r.commitSha, r.subPath);
                InstallReport rep = scanSource(src, r.subPath, r.owner + "/" + r.repo + (r.subPath.isEmpty() ? "" : "/" + r.subPath), scopeUrl, cb, allowDirs);
                rep.sourceLabel = entry.name + " (" + r.owner + "/" + r.repo + ")";
                rep.sourceUrl = scopeUrl;
                return rep;
            } catch (Exception apiErr) {
                InstallReport fb = inspectViaCodeload(gh, orp[0], orp[1], eRef, eSub, true, allowDirs, entry.name, cb);
                fb.notes.add(0, "Loaded via direct archive download (GitHub API lookup failed: " + shortErr(apiErr) + ").");
                return fb;
            }
        }
        if (entry.externalUrl != null && entry.externalUrl.startsWith("http")) {
            return inspectGitHub(gh, entry.externalUrl, cb);
        }
        throw new RuntimeException("Plugin \"" + entry.name + "\" uses a non-GitHub source (" + entry.locationSummary() + ") that can't be fetched automatically.");
    }

    public static void mergeInto(InstallReport dst, InstallReport src) {
        if (dst.sourceUrl == null || dst.sourceUrl.isEmpty()) dst.sourceUrl = src.sourceUrl;
        if (dst.sourceLabel == null || dst.sourceLabel.isEmpty()) dst.sourceLabel = src.sourceLabel;
        String ns = src.sourceUrl + "#";
        Set<String> existingIds = new HashSet<String>();
        for (SkillItem it : dst.items) existingIds.add(it.id);
        for (SkillItem it : src.items) {
            if (existingIds.add(it.id)) {
                dst.items.add(it);
                Map<String, byte[]> bf = src.bundledByItemId.get(it.id);
                if (bf != null) dst.bundledByItemId.put(it.id, bf);
                String g = src.itemMcpGroup.get(it.id);
                dst.itemMcpGroup.put(it.id, ns + (g == null ? "" : g));
            }
        }
        for (PendingMcp pm : src.pendingMcp) {
            dst.pendingMcp.add(new PendingMcp(pm.cfg, ns + (pm.groupKey == null ? "" : pm.groupKey)));
        }
        dst.unresolvedVars.addAll(src.unresolvedVars);
        for (String s : src.skippedStdio) if (!dst.skippedStdio.contains(s)) dst.skippedStdio.add(s);
        for (String n : src.notes) if (!dst.notes.contains(n)) dst.notes.add(n);
    }

    /**
     * Write parsed items & MCP servers (substituting env placeholders) into SkillStore and McpBridge.
     * Safe to call on background thread. Does not wipe existing tokens when user leaves a field blank.
     */
    public void finalizeInstall(InstallReport report, Map<String, String> envValues, Map<String, String> savedSecrets,
                                SkillStore store, McpBridge mcpBridge) {
        Map<String, String> env = new HashMap<String, String>();
        if (savedSecrets != null) env.putAll(savedSecrets);
        if (envValues != null) {
            for (Map.Entry<String, String> e : envValues.entrySet()) {
                if (e.getValue() != null && !e.getValue().trim().isEmpty()) env.put(e.getKey(), e.getValue().trim());
            }
        }
        report.skillsAdded = report.skillsUpdated = 0;
        report.commandsAdded = report.commandsUpdated = 0;
        report.agentsAdded = report.agentsUpdated = 0;
        report.mcpAdded = report.mcpUpdated = 0;
        report.installedNames.clear();
        report.mcpNamesSaved.clear();

        for (SkillItem item : report.items) {
            boolean isNew = store.put(item);
            Map<String, byte[]> bf = report.bundledByItemId.get(item.id);
            if (bf != null) store.writeBundledFiles(item.id, bf);
            if ("skill".equals(item.type)) { if (isNew) report.skillsAdded++; else report.skillsUpdated++; }
            else if ("command".equals(item.type)) { if (isNew) report.commandsAdded++; else report.commandsUpdated++; }
            else { if (isNew) report.agentsAdded++; else report.agentsUpdated++; }
            if (isNew) report.installedNames.add(item.name);
        }

        Map<String, List<String>> mcpIdsByGroup = new HashMap<String, List<String>>();
        if (mcpBridge != null && !report.pendingMcp.isEmpty()) {
            List<McpServerConfig> existingServers = mcpBridge.listServers();
            Set<String> savedServerIdsThisRun = new HashSet<String>();
            for (PendingMcp pm : report.pendingMcp) {
                McpServerConfig raw = pm.cfg;
                McpServerConfig cfg = new McpServerConfig();
                cfg.id = raw.id;
                cfg.name = raw.name;
                cfg.transport = raw.transport == null ? "auto" : raw.transport;
                cfg.enabled = true;
                cfg.url = substituteEnv(raw.url, env);
                cfg.authToken = substituteEnv(raw.authToken, env);
                cfg.customHeaders = substituteEnv(raw.customHeaders, env);

                // Reuse existing server with same URL so re-installing never creates duplicates
                McpServerConfig existing = null;
                for (McpServerConfig ex : existingServers) {
                    if (ex.url != null && ex.url.equalsIgnoreCase(cfg.url) && !cfg.url.isEmpty()) { existing = ex; break; }
                }
                if (existing != null) {
                    cfg.id = existing.id;
                    cfg.name = existing.name; // keep user's custom name
                    // Never overwrite a working saved token with an empty placeholder result
                    boolean headersHaveEmptyBearer = cfg.customHeaders != null && cfg.customHeaders.matches("(?s).*Authorization:\\s*Bearer\\s*(\\n|$).*");
                    if (existing.customHeaders != null && !existing.customHeaders.isEmpty() && (cfg.customHeaders.isEmpty() || headersHaveEmptyBearer)) {
                        cfg.customHeaders = existing.customHeaders;
                    }
                    if (existing.authToken != null && !existing.authToken.isEmpty() && cfg.authToken.isEmpty()) {
                        cfg.authToken = existing.authToken;
                    }
                }
                McpServerConfig saved = mcpBridge.saveServer(cfg);
                existingServers = mcpBridge.listServers();
                if (existing != null && savedServerIdsThisRun.contains(saved.id)) {
                    // Multiple plugins referencing the same server URL — still link group, don't double count
                } else {
                    if (existing != null) report.mcpUpdated++; else report.mcpAdded++;
                    report.mcpNamesSaved.add(saved.name);
                }
                savedServerIdsThisRun.add(saved.id);

                List<String> grp = mcpIdsByGroup.get(pm.groupKey);
                if (grp == null) { grp = new ArrayList<String>(); mcpIdsByGroup.put(pm.groupKey, grp); }
                if (!grp.contains(saved.id)) grp.add(saved.id);

            }
            mcpBridge.prewarm();
        }

        // Attach linked MCP server IDs to items in store
        for (SkillItem item : report.items) {
            SkillItem stored = store.getById(item.id);
            if (stored == null) continue;
            String g = report.itemMcpGroup.get(item.id);
            if (g == null) g = "";
            List<String> ids = new ArrayList<String>();
            List<String> direct = mcpIdsByGroup.get(g);
            if (direct != null) ids.addAll(direct);
            if (!g.isEmpty()) {
                // Items belonging to a plugin also see root-level MCP servers? No — only exact group plus root MCPs if item had none of its own.
            }
            if (!ids.isEmpty() || !stored.mcpServerIds.isEmpty()) {
                // Merge with existing linked ids, removing duplicates
                Set<String> merged = new LinkedHashSet<String>(stored.mcpServerIds);
                merged.addAll(ids);
                stored.mcpServerIds = new ArrayList<String>(merged);
                store.put(stored);
            }
        }

        Set<String> stillMissing = new TreeSet<String>();
        for (String v : report.unresolvedVars) {
            String val = env.get(v);
            if (val == null || val.trim().isEmpty()) stillMissing.add(v);
        }
        report.unresolvedVars.clear();
        report.unresolvedVars.addAll(stillMissing);
    }

    // ==================== Core scanner (shared by GitHub & local zip) ====================

    private interface FileSource {
        List<String> listAllFiles() throws Exception;
        String readText(String relPath, int maxBytes) throws Exception;
        byte[] readBytes(String relPath, int maxBytes) throws Exception;
    }

    private static class GitHubFileSource implements FileSource {
        private final GitHubClient gh;
        private final String owner, repo, sha, scopePrefix;
        private final Map<String, String> textCache = new ConcurrentHashMap<String, String>();
        private List<String> all;

        GitHubFileSource(GitHubClient gh, String owner, String repo, String sha, String subScope) {
            this.gh = gh;
            this.owner = owner;
            this.repo = repo;
            this.sha = sha;
            this.scopePrefix = (subScope == null || subScope.isEmpty()) ? "" : (subScope.endsWith("/") ? subScope : subScope + "/");
        }

        @Override public List<String> listAllFiles() throws Exception {
            if (all != null) return all;
            GitHubClient.TreeInfo ti = gh.getTree(owner, repo, sha, false);
            List<String> out = new ArrayList<String>();
            for (String p : ti.blobs) {
                if (!isRelevantPath(p)) continue;
                if (!scopePrefix.isEmpty()) {
                    // Match files inside scope folder OR exact file match when scope is a file
                    if (p.startsWith(scopePrefix)) out.add(p);
                    else if (p.equals(scopePrefix.substring(0, scopePrefix.length() - 1))) out.add(p);
                } else out.add(p);
            }
            all = out;
            return out;
        }

        @Override public String readText(String relPath, int maxBytes) throws Exception {
            if (textCache.containsKey(relPath)) return textCache.get(relPath);
            String t = gh.rawText(owner, repo, sha, relPath, maxBytes);
            if (t != null) textCache.put(relPath, t);
            return t;
        }

        @Override public byte[] readBytes(String relPath, int maxBytes) throws Exception {
            String t = readText(relPath, maxBytes);
            return t == null ? null : t.getBytes("UTF-8");
        }

        void putCached(String path, String text) { if (text != null) textCache.put(path, text); }
    }

    private static class LocalDirFileSource implements FileSource {
        private final File root;
        private List<String> all;

        LocalDirFileSource(File root) { this.root = root; }

        @Override public List<String> listAllFiles() {
            if (all != null) return all;
            List<String> out = new ArrayList<String>();
            collect(root, out);
            all = out;
            return out;
        }

        private void collect(File dir, List<String> out) {
            File[] kids = dir.listFiles();
            if (kids == null) return;
            for (File f : kids) {
                String name = f.getName();
                if (name.equals(".git") || name.equals("node_modules") || name.equals("__MACOSX")) continue;
                String rel = root.toURI().relativize(f.toURI()).getPath();
                if (f.isDirectory()) collect(f, out);
                else if (isRelevantPath(rel)) out.add(rel);
            }
        }

        @Override public String readText(String relPath, int maxBytes) throws Exception {
            byte[] b = readBytes(relPath, maxBytes);
            return b == null ? null : new String(b, "UTF-8");
        }

        @Override public byte[] readBytes(String relPath, int maxBytes) throws Exception {
            File f = new File(root, relPath);
            if (!f.getCanonicalPath().startsWith(root.getCanonicalPath())) return null;
            if (!f.exists() || f.isDirectory() || f.length() > maxBytes) return null;
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    total += n;
                    if (total > maxBytes) return null;
                }
                return bos.toByteArray();
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static boolean isRelevantPath(String p) {
        String low = p.toLowerCase(Locale.US);
        return !low.contains("node_modules/") && !low.contains("/.git/") && !low.startsWith(".git/")
                && !low.contains("__pycache__/") && !low.contains("/.venv/");
    }

    private static InstallReport scanSource(final FileSource src, final String subScope, final String sourceLabel, final String sourceUrl, final ProgressCb cb) throws Exception {
        return scanSource(src, subScope, sourceLabel, sourceUrl, cb, null);
    }

    private static InstallReport scanSource(final FileSource src, final String subScope, final String sourceLabel, final String sourceUrl, final ProgressCb cb, final Set<String> allowedSkillDirsRepoRel) throws Exception {
        final InstallReport report = new InstallReport();
        report.sourceLabel = sourceLabel;
        report.sourceUrl = sourceUrl;

        List<String> scopeFiles = src.listAllFiles();
        String scopePrefix = (subScope == null || subScope.isEmpty()) ? "" : (subScope.endsWith("/") ? subScope : subScope + "/");
        List<String> relFiles = new ArrayList<String>();
        final Map<String, String> fullForRel = new HashMap<String, String>();
        for (String p : scopeFiles) {
            String r = null;
            if (scopePrefix.isEmpty()) r = p;
            else if (p.startsWith(scopePrefix)) r = p.substring(scopePrefix.length());
            else if (p.equals(subScope)) r = p.substring(p.lastIndexOf('/') + 1);
            if (r != null) { relFiles.add(r); fullForRel.put(r, p); }
        }

        // 1. Discover SKILL.md paths, plugin.json paths, command/agent markdown paths, mcp json paths
        List<String> skillMdPaths = new ArrayList<String>(); // repo-relative paths
        List<String> pluginJsonPaths = new ArrayList<String>();
        for (String rel : relFiles) {
            String full = fullForRel.containsKey(rel) ? fullForRel.get(rel) : (scopePrefix.isEmpty() ? rel : scopePrefix + rel);
            String fileName = rel.substring(rel.lastIndexOf('/') + 1);
            if (fileName.equalsIgnoreCase("SKILL.md")) skillMdPaths.add(full);
            else if (fileName.equals("plugin.json") && (rel.endsWith(".claude-plugin/plugin.json") || rel.equals("plugin.json") || rel.endsWith("/plugin.json"))) {
                // Verify plugin.json only (not arbitrary package plugin.json inside skill scripts)
                if (!rel.contains("/scripts/")) pluginJsonPaths.add(full);
            }
        }

        if (allowedSkillDirsRepoRel != null && !allowedSkillDirsRepoRel.isEmpty()) {
            List<String> filtered = new ArrayList<String>();
            for (String skFull : skillMdPaths) {
                String dir = parentDir(skFull);
                for (String ad : allowedSkillDirsRepoRel) {
                    String cleanAd = trimSlashes(ad);
                    if (cleanAd.isEmpty() || dir.equals(cleanAd) || dir.startsWith(cleanAd + "/")) {
                        filtered.add(skFull);
                        break;
                    }
                }
            }
            skillMdPaths.clear();
            skillMdPaths.addAll(filtered);
        }

        // Sort plugin roots so parent plugins are processed before nested ones
        final Map<String, String> pluginRootToName = new LinkedHashMap<String, String>(); // scope-relative plugin root -> plugin name
        final Map<String, JSONObject> pluginJsonData = new HashMap<String, JSONObject>();
        final List<String> pluginRootKeys = new ArrayList<String>(); // scope-relative plugin root

        for (String pj : pluginJsonPaths) {
            String pjRel = scopePrefix.isEmpty() ? pj : pj.substring(scopePrefix.length());
            String pRoot;
            if (pjRel.endsWith("/.claude-plugin/plugin.json")) pRoot = pjRel.substring(0, pjRel.length() - "/.claude-plugin/plugin.json".length());
            else pRoot = parentDir(pjRel);
            String text = src.readText(pj, 512 * 1024);
            JSONObject obj = null;
            try { if (text != null) obj = new JSONObject(text); } catch (Exception ignored) {}
            if (obj == null) continue;
            // Avoid mistaking random package plugin.json for Claude plugin unless it has Claude fields or is in .claude-plugin
            if (!pjRel.endsWith(".claude-plugin/plugin.json")) {
                boolean claudeLike = obj.has("mcpServers") || obj.has("skills") || obj.has("commands") || obj.has("agents");
                if (!claudeLike) continue;
            }
            String pName = obj.optString("name", "").trim();
            if (pName.isEmpty()) pName = new File(pRoot.isEmpty() ? sourceLabel : pRoot).getName();
            pluginRootToName.put(pRoot, pName);
            pluginJsonData.put(pRoot, obj);
            pluginRootKeys.add(pRoot);
        }

        // Helper to find innermost enclosing plugin root (scope-relative) for a scope-relative path
        // Build list of all relevant content file paths we need to prefetch for GitHub speed
        Set<String> toPrefetch = new LinkedHashSet<String>();
        for (String p : skillMdPaths) toPrefetch.add(p);

        // Identify command & agent files under plugins or root-level commands/ agents/ dirs
        Map<String, String> commandFiles = new LinkedHashMap<String, String>(); // full path -> scope-rel dir label
        Map<String, String> agentFiles = new LinkedHashMap<String, String>();
        Set<String> skillDirsScopeRel = new HashSet<String>();
        for (String sk : skillMdPaths) {
            String skRel = scopePrefix.isEmpty() ? sk : sk.substring(scopePrefix.length());
            skillDirsScopeRel.add(parentDir(skRel));
        }

        // Compute innermost plugin root for any scope-relative path
        for (String rel : relFiles) {
            String full = fullForRel.containsKey(rel) ? fullForRel.get(rel) : (scopePrefix.isEmpty() ? rel : scopePrefix + rel);
            if (!rel.endsWith(".md")) continue;
            String fileName = rel.substring(rel.lastIndexOf('/') + 1);
            if (fileName.equalsIgnoreCase("SKILL.md") || fileName.equalsIgnoreCase("README.md")) continue;
            String relDir = parentDir(rel);
            if (isInsideAny(relDir, skillDirsScopeRel)) continue; // don't treat skill reference docs as commands

            String innerPlugin = innermostPluginRoot(rel, pluginRootKeys);
            if (innerPlugin != null) {
                String sub = rel.substring(innerPlugin.isEmpty() ? 0 : innerPlugin.length() + 1);
                if (sub.startsWith("commands/") && sub.endsWith(".md")) {
                    commandFiles.put(full, innerPlugin);
                    toPrefetch.add(full);
                } else if (sub.startsWith("agents/") && sub.endsWith(".md") && sub.indexOf('/', "agents/".length()) < 0) {
                    agentFiles.put(full, innerPlugin);
                    toPrefetch.add(full);
                } else if (pluginJsonData.get(innerPlugin) != null) {
                    JSONObject pj = pluginJsonData.get(innerPlugin);
                    String customCmd = pj.optString("commands", "");
                    if (!customCmd.isEmpty() && sub.startsWith(trimSlashes(customCmd) + "/") && sub.endsWith(".md")) {
                        commandFiles.put(full, innerPlugin);
                        toPrefetch.add(full);
                    }
                }
            } else {
                // No enclosing plugin: accept root-level commands/, .claude/commands/, agents/, .claude/agents/
                if ((rel.startsWith("commands/") || rel.startsWith(".claude/commands/")) && rel.endsWith(".md")) {
                    commandFiles.put(full, "");
                    toPrefetch.add(full);
                } else if ((rel.startsWith("agents/") || rel.startsWith(".claude/agents/")) && rel.endsWith(".md")) {
                    agentFiles.put(full, "");
                    toPrefetch.add(full);
                }
            }
        }

        // MCP config files to read
        List<String> mcpJsonFiles = new ArrayList<String>(); // full path
        for (String pRoot : pluginRootKeys) {
            String mpFull = joinRepoPath(scopePrefix, pRoot.isEmpty() ? ".mcp.json" : pRoot + "/.mcp.json");
            JSONObject pj = pluginJsonData.get(pRoot);
            String mcpFieldPath = null;
            if (pj != null && pj.opt("mcpServers") instanceof String) {
                String customMcp = pj.optString("mcpServers");
                if (!customMcp.isEmpty()) mcpFieldPath = joinRepoPath(scopePrefix, pRoot.isEmpty() ? customMcp : pRoot + "/" + customMcp);
            }
            if (mcpFieldPath != null) mcpJsonFiles.add(mcpFieldPath);
            else mcpJsonFiles.add(mpFull);
        }
        // Root .mcp.json when not already inside a plugin root
        for (String rootMcpCandidate : new String[]{".mcp.json", ".claude/.mcp.json"}) {
            String relCand = scopePrefix.isEmpty() ? rootMcpCandidate : scopePrefix + rootMcpCandidate;
            if (relFiles.contains(rootMcpCandidate)) {
                if (innermostPluginRoot(rootMcpCandidate, pluginRootKeys) == null || innermostPluginRoot(rootMcpCandidate, pluginRootKeys).isEmpty()) {
                    String full = scopePrefix.isEmpty() ? rootMcpCandidate : scopePrefix + rootMcpCandidate;
                    if (!mcpJsonFiles.contains(full)) mcpJsonFiles.add(full);
                }
            }
        }
        for (String rel : relFiles) {
            if (rel.equals(".mcp.json") || rel.endsWith("/.mcp.json")) {
                String full = fullForRel.containsKey(rel) ? fullForRel.get(rel) : (scopePrefix.isEmpty() ? rel : scopePrefix + rel);
                if (!mcpJsonFiles.contains(full)) mcpJsonFiles.add(full);
            }
        }
        toPrefetch.addAll(mcpJsonFiles);

        // Inline mcpServers from plugin.json
        for (String pRoot : pluginRootKeys) {
            JSONObject pj = pluginJsonData.get(pRoot);
            Object ms = pj == null ? null : pj.opt("mcpServers");
            if (ms instanceof JSONObject) {
                parseMcpServersObject(report, (JSONObject) ms, pRoot, pNameForRoot(pRoot, pluginRootToName));
            }
        }

        // Parallel prefetch of markdown/json files (crucial for GitHub rate & latency)
        final List<String> fetchList = new ArrayList<String>(toPrefetch);
        progress(cb, "Downloading skill & plugin files from GitHub…", 0, Math.max(1, fetchList.size()));
        if (src instanceof GitHubFileSource && !fetchList.isEmpty()) {
            final GitHubFileSource gsrc = (GitHubFileSource) src;
            ExecutorService pool = Executors.newFixedThreadPool(Math.min(6, Math.max(1, fetchList.size())));
            List<Future<?>> futures = new ArrayList<Future<?>>();
            final int[] doneCounter = new int[]{0};
            for (final String path : fetchList) {
                futures.add(pool.submit(new Runnable() {
                    @Override public void run() {
                        try { gsrc.readText(path, 2 * 1024 * 1024); } catch (Exception ignored) {}
                        int d;
                        synchronized (doneCounter) { d = ++doneCounter[0]; }
                        if (d % 5 == 0 || d == fetchList.size()) progress(cb, "Downloading files… (" + d + "/" + fetchList.size() + ")", d, fetchList.size());
                    }
                }));
            }
            for (Future<?> f : futures) {
                try { f.get(60, TimeUnit.SECONDS); } catch (Exception ignored) {}
            }
            pool.shutdownNow();
        }

        // Parallel prefetch of bundled text resources so bundling doesn't download sequentially
        if (src instanceof GitHubFileSource && !skillMdPaths.isEmpty()) {
            final Set<String> bPrefetch = new LinkedHashSet<String>();
            for (String skP : skillMdPaths) bPrefetch.addAll(collectBundledCandidatePaths(scopeFiles, scopePrefix, skP, skillMdPaths));
            if (!bPrefetch.isEmpty()) {
                final GitHubFileSource gsrc = (GitHubFileSource) src;
                final List<String> bList = new ArrayList<String>(bPrefetch);
                progress(cb, "Downloading bundled skill files…", 0, bList.size());
                ExecutorService bpool = Executors.newFixedThreadPool(Math.min(8, bList.size()));
                List<Future<?>> bfuts = new ArrayList<Future<?>>();
                final int[] bDone = new int[]{1};
                for (final String bp : bList) {
                    bfuts.add(bpool.submit(new Runnable() { public void run() {
                        try { gsrc.readText(bp, 512 * 1024); } catch (Exception ignored) {}
                        int d;
                        synchronized (bDone) { d = bDone[0]++; }
                        if (d % 20 == 0 || d == bList.size()) progress(cb, "Downloading bundled files… (" + d + "/" + bList.size() + ")", d, bList.size());
                    }}));
                }
                for (Future<?> f : bfuts) { try { f.get(45, TimeUnit.SECONDS); } catch (Exception ignored) {} }
                bpool.shutdownNow();
            }
        }

        // 2. Build SkillItem for each SKILL.md + gather bundled files list
        progress(cb, "Parsing SKILL.md files…", 0, Math.max(1, skillMdPaths.size()));
        List<String> bundledFetchPaths = new ArrayList<String>();
        Map<String, String> bundledOwnerByPath = new HashMap<String, String>(); // full path -> skill item id (pre-assign via temp key)
        Map<String, Map<String, byte[]>> bundledTextTemp = new HashMap<String, Map<String, byte[]>>();

        for (String skPath : skillMdPaths) {
            String text;
            try { text = src.readText(skPath, 3 * 1024 * 1024); } catch (Exception e) { text = null; }
            if (text == null || text.trim().isEmpty()) continue;

            String skRel = scopePrefix.isEmpty() ? skPath : skPath.substring(scopePrefix.length());
            String skDirRel = parentDir(skRel);
            String innerPlugin = innermostPluginRoot(skDirRel, pluginRootKeys);
            String pName = innerPlugin != null ? pluginRootToName.get(innerPlugin) : "";
            if (innerPlugin != null && pName == null) pName = "";

            String fallbackName;
            if (skDirRel.isEmpty()) {
                String base = new File(sourceLabel).getName().replaceAll("\\.(zip|skill)$", "");
                fallbackName = base.isEmpty() ? "skill" : base;
            } else fallbackName = new File(skDirRel).getName();
            String repoKey = repoKeyFromUrl(sourceUrl, sourceLabel);
            SkillItem item = buildItemFromMarkdown(text, fallbackName, "skill", sourceLabel, sourceUrl, pName, repoKey, skPath);
            if (item == null) continue;
            item.autoTrigger = true;

            String groupKey = innerPlugin != null ? innerPlugin : "";
            String itemKey = item.id;
            report.items.add(item);
            report.itemMcpGroup.put(itemKey, groupKey);

            // Collect bundled resource files in the skill folder
            String skillFullDir = parentDir(skPath);
            Map<String, byte[]> bundledMap = new LinkedHashMap<String, byte[]>();
            int countFiles = 0;
            long totalBytes = 0;

            List<String> candPaths = collectBundledCandidatePaths(scopeFiles, scopePrefix, skPath, skillMdPaths);
            for (String cf : candPaths) {
                String prefix2 = skillFullDir.isEmpty() ? "" : skillFullDir + "/";
                String relInsideSkill = cf.substring(prefix2.length());
                if (countFiles >= 30) break;
                try {
                    byte[] data = src.readBytes(cf, 512 * 1024);
                    if (data == null || data.length == 0) continue;
                    if (looksBinary(data)) continue;
                    totalBytes += data.length;
                    if (totalBytes > 4 * 1024 * 1024) break;
                    bundledMap.put(relInsideSkill, data);
                    countFiles++;
                } catch (Exception ignored) {}
            }
            bundledTextTemp.put(itemKey, bundledMap);
            // Put placeholder (files may exceed bundled root for local FS? Already loaded bytes — good for both!)
            bundledFetchPaths.add(itemKey); // reusing list name to track keys processed
        }

        // 3. Build commands
        for (Map.Entry<String, String> en : commandFiles.entrySet()) {
            String full = en.getKey();
            String groupKey = en.getValue();
            String text;
            try { text = src.readText(full, 2 * 1024 * 1024); } catch (Exception e) { text = null; }
            if (text == null || text.trim().isEmpty()) continue;
            String fileName = full.substring(full.lastIndexOf('/') + 1);
            String fallbackName = baseNameNoExt(fileName);
            SkillItem item = buildItemFromMarkdown(text, fallbackName, "command", sourceLabel, sourceUrl, groupKey.isEmpty() ? "" : pluginRootToName.get(groupKey), repoKeyFromUrl(sourceUrl, sourceLabel), full);
            if (item == null) continue;
            item.autoTrigger = false;
            report.items.add(item);
            report.itemMcpGroup.put(item.id, groupKey);
        }

        // 4. Build agents
        for (Map.Entry<String, String> en : agentFiles.entrySet()) {
            String full = en.getKey();
            String groupKey = en.getValue();
            String text;
            try { text = src.readText(full, 2 * 1024 * 1024); } catch (Exception e) { text = null; }
            if (text == null || text.trim().isEmpty()) continue;
            String fileName = full.substring(full.lastIndexOf('/') + 1);
            String fallbackName = baseNameNoExt(fileName);
            SkillItem item = buildItemFromMarkdown(text, fallbackName, "agent", sourceLabel, sourceUrl, groupKey.isEmpty() ? "" : pluginRootToName.get(groupKey), repoKeyFromUrl(sourceUrl, sourceLabel), full);
            if (item == null) continue;
            item.autoTrigger = false;
            report.items.add(item);
            report.itemMcpGroup.put(item.id, groupKey);
        }

        // 5. Parse .mcp.json files
        Set<String> parsedMcpPaths = new HashSet<String>();
        for (String mpFull : mcpJsonFiles) {
            if (!parsedMcpPaths.add(mpFull)) continue;
            String text;
            try { text = src.readText(mpFull, 2 * 1024 * 1024); } catch (Exception e) { text = null; }
            if (text == null || text.trim().isEmpty()) continue;
            String mpRel = scopePrefix.isEmpty() ? mpFull : mpFull.substring(scopePrefix.length());
            String groupKey = innermostPluginRoot(mpRel, pluginRootKeys);
            if (groupKey == null) groupKey = "";
            parseMcpJsonInto(report, text, groupKey, groupKey.isEmpty() ? "" : pluginRootToName.get(groupKey));
        }

        // 6. Attach unresolved env vars & clean duplicate MCP definitions per group
        for (PendingMcp pm : report.pendingMcp) {
            collectEnvVars(pm.cfg.url, report.unresolvedVars);
            collectEnvVars(pm.cfg.customHeaders, report.unresolvedVars);
            collectEnvVars(pm.cfg.authToken, report.unresolvedVars);
        }

        progress(cb, "Done parsing (" + report.items.size() + " items)", 1, 1);

        // Move temp bundled map into report (keyed by final item.id)
        for (SkillItem item : report.items) {
            Map<String, byte[]> m = bundledTextTemp.remove(item.id);
            if (m != null && !m.isEmpty()) report.bundledByItemId.put(item.id, m);
        }
        return report;
    }

    private static List<String> collectBundledCandidatePaths(List<String> scopeFiles, String scopePrefix, String skPath, List<String> skillMdPaths) {
        List<String> out = new ArrayList<String>();
        String skillFullDir = parentDir(skPath);
        String prefix = skillFullDir.isEmpty() ? "" : skillFullDir + "/";
        List<String> nestedDirs = new ArrayList<String>();
        for (String otherSk : skillMdPaths) {
            String otherDir = parentDir(otherSk);
            if (!otherDir.equals(skillFullDir) && otherDir.startsWith(prefix)) nestedDirs.add(otherDir);
        }
        for (String candidateFull : scopeFiles) {
            if (!candidateFull.startsWith(prefix) || candidateFull.equals(skPath)) continue;
            String relInsideSkill = candidateFull.substring(prefix.length());
            if (relInsideSkill.startsWith(".") || relInsideSkill.contains("/.")) continue;
            boolean insideNested = false;
            for (String nd : nestedDirs) {
                if (candidateFull.startsWith(nd + "/")) { insideNested = true; break; }
            }
            if (insideNested) continue;
            if (skillFullDir.isEmpty() && relInsideSkill.contains("/")) continue;
            if (!isTextResource(relInsideSkill)) continue;
            if (relInsideSkill.equals("plugin.json") || relInsideSkill.endsWith("/plugin.json")) continue;
            out.add(candidateFull);
            if (out.size() >= 30) break;
        }
        return out;
    }

    private static String repoKeyFromUrl(String sourceUrl, String fallback) {
        if (sourceUrl != null) {
            Matcher m = Pattern.compile("https?://github\\.com/([^/]+/[^/]+)").matcher(sourceUrl);
            if (m.find()) return m.group(1);
        }
        return fallback == null ? "" : fallback;
    }

    private static String pNameForRoot(String root, Map<String, String> map) {
        String n = map.get(root);
        return n == null ? "" : n;
    }

    private static boolean isInsideAny(String relDir, Set<String> skillDirs) {
        for (String sd : skillDirs) {
            if (sd.isEmpty()) {
                if (!relDir.contains("/")) return true; // only root-level files when skill at root? Keep conservative: root skill bundles non-subdir files
                continue;
            }
            if (relDir.equals(sd) || relDir.startsWith(sd + "/")) return true;
        }
        return false;
    }

    private static boolean isTextResource(String name) {
        String low = name.toLowerCase(Locale.US);
        String ext = low.contains(".") ? low.substring(low.lastIndexOf('.')) : "";
        Set<String> ok = new HashSet<String>(Arrays.asList(
                ".md", ".txt", ".py", ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".sh", ".bash", ".json",
                ".yaml", ".yml", ".toml", ".csv", ".tsv", ".html", ".htm", ".css", ".xml", ".svg", ".tex", ".rst",
                ".jinja", ".j2", ".template", ".sql", ".rb", ".go", ".java", ".c", ".h", ".cpp", ".hpp", ".ini", ".cfg", ".env.example"
        ));
        if (ok.contains(ext)) return true;
        String base = low.substring(low.lastIndexOf('/') + 1);
        return ext.isEmpty() && (base.startsWith("license") || base.equals("makefile") || base.equals("dockerfile"));
    }

    private static boolean looksBinary(byte[] data) {
        int n = Math.min(data.length, 8000);
        int nonText = 0;
        for (int i = 0; i < n; i++) {
            int b = data[i] & 0xff;
            if (b == 0) return true;
            if (b < 9 || (b > 13 && b < 32)) nonText++;
        }
        return n > 0 && nonText > n * 0.05;
    }

    private static SkillItem buildItemFromMarkdown(String text, String fallbackName, String type, String sourceLabel, String sourceUrl, String pluginName, String repoKey, String pathKey) {
        if (text == null) return null;
        YamlFrontmatter.Result fm = YamlFrontmatter.parse(text);
        String body = fm.body == null ? "" : fm.body;
        if (body.isEmpty() && fm.data.isEmpty()) return null;

        String name = YamlFrontmatter.getString(fm.data, "name");
        if (name.isEmpty() && "agent".equals(type)) {
            // no explicit name -> filename fallback
        }
        if (name.isEmpty()) {
            // For commands, filename is the canonical slash name; for skills/agents fallback dir/file name
            name = fallbackName;
        }
        // Clean name: Claude command names shouldn't contain spaces or slashes
        name = name.trim().replaceAll("\\s+", "-").replaceAll("/", "-");
        if (name.isEmpty()) return null;

        String description = YamlFrontmatter.getString(fm.data, "description");
        if (description.isEmpty()) description = YamlFrontmatter.getString(fm.data, "when_to_use");
        if (description.isEmpty()) {
            for (String line : body.split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("```")) continue;
                description = t.length() > 180 ? t.substring(0, 180) + "…" : t;
                break;
            }
        }

        SkillItem s = new SkillItem();
        s.name = name;
        s.type = ("command".equals(type) || "agent".equals(type)) ? type : "skill";
        s.description = description.replaceAll("\\s+", " ").trim();
        if (s.description.length() > 500) s.description = s.description.substring(0, 500) + "…";
        s.argumentHint = YamlFrontmatter.getString(fm.data, "argument-hint");
        s.body = body.isEmpty() ? text.trim() : body;
        s.source = sourceLabel;
        s.sourceUrl = sourceUrl;
        s.pluginName = pluginName == null ? "" : pluginName;
        s.autoTrigger = "skill".equals(s.type);
        s.enabled = true;
        s.namedArgs = extractNamedArgs(fm.data);
        String rk = (repoKey == null || repoKey.isEmpty()) ? sourceUrl : repoKey;
        String pk = (pathKey == null || pathKey.isEmpty()) ? fallbackName : pathKey;
        s.id = SkillItem.slug(s.type + "-" + s.name) + "-" + Integer.toHexString((rk + "|" + pk).hashCode() & 0x7fffffff);
        return s;
    }

    private static List<String> extractNamedArgs(Map<String, Object> data) {
        List<String> out = new ArrayList<String>();
        String argHint = YamlFrontmatter.getString(data, "argument-hint");
        String argsField = YamlFrontmatter.getString(data, "arguments");

        Matcher m = Pattern.compile("<([A-Za-z_][A-Za-z0-9_]*)>").matcher(argHint);
        while (m.find()) out.add(m.group(1));
        if (out.isEmpty()) {
            Matcher m2 = Pattern.compile("\\[([A-Za-z_][A-Za-z0-9_]*)\\]").matcher(argHint);
            while (m2.find()) {
                String v = m2.group(1);
                if (!v.startsWith("--")) out.add(v);
            }
        }
        if (out.isEmpty() && !argsField.isEmpty()) {
            for (String tok : argsField.split("[\\s,]+")) {
                String clean = tok.replaceAll("[<>\\[\\]]", "").trim();
                if (clean.matches("[A-Za-z_][A-Za-z0-9_]*") && !clean.startsWith("--")) out.add(clean);
            }
        }
        return out;
    }

    private static String guessTypeFromPath(String path) {
        String low = path.toLowerCase(Locale.US);
        if (low.contains("/commands/")) return "command";
        if (low.contains("/agents/")) return "agent";
        return "skill";
    }

    private static String findMarketplaceManifest(FileSource src, String subScope) throws Exception {
        String scopePrefix = (subScope == null || subScope.isEmpty()) ? "" : (subScope.endsWith("/") ? subScope : subScope + "/");
        for (String full : src.listAllFiles()) {
            String rel = scopePrefix.isEmpty() ? full : (full.startsWith(scopePrefix) ? full.substring(scopePrefix.length()) : null);
            if (rel == null) continue;
            if (rel.equals(".claude-plugin/marketplace.json") || rel.equals("marketplace.json")) return full;
        }
        return null;
    }

    private static void parseMarketplaceJson(InstallReport report, String jsonText, String repoLabel, String refLabel, String mpDirInRepo) {
        JSONObject root;
        try { root = new JSONObject(jsonText); } catch (Exception e) {
            report.notes.add("marketplace.json is not valid JSON.");
            return;
        }
        String mpName = root.optString("name", "marketplace");
        report.marketplaceName = mpName;
        report.marketplaceRepoLabel = repoLabel;
        String ownerRepo = repoLabel.contains("/") ? repoLabel : "";

        JSONArray plugins = root.optJSONArray("plugins");
        if (plugins == null) {
            report.notes.add("marketplace.json has no \"plugins\" array.");
            return;
        }
        Set<String> seenNames = new HashSet<String>();
        for (int i = 0; i < plugins.length(); i++) {
            JSONObject p = plugins.optJSONObject(i);
            if (p == null) continue;
            MarketplaceEntry e = new MarketplaceEntry();
            e.name = p.optString("name", "plugin-" + i);
            e.description = p.optString("description", "");
            e.category = p.optString("category", "");
            e.version = p.optString("version", "");
            e.marketplaceRepo = ownerRepo;
            e.marketplaceRef = refLabel;
            e.marketplaceSubRoot = mpDirInRepo;

            Object srcObj = p.opt("source");
            String rawLabel = "";
            if (srcObj instanceof String) {
                String s = ((String) srcObj).trim();
                rawLabel = s;
                // Relative path inside marketplace repo if starts with . or / or has more than 2 path segments pointing inside tree
                if (s.startsWith("./") || s.startsWith("../") || s.startsWith("/") || s.isEmpty()) {
                    e.sourceRepo = ownerRepo;
                    e.sourceRef = refLabel;
                    e.subPath = resolveRelativeDir(mpDirInRepo, s);
                } else if (s.matches("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")) {
                    // Could be "owner/repo" external OR "plugins/foo" local folder — prefer local folder if conventional
                    if (s.startsWith("plugins/") || s.startsWith("external_plugins/") || s.startsWith("skills/")) {
                        e.sourceRepo = ownerRepo;
                        e.sourceRef = refLabel;
                        e.subPath = s;
                    } else {
                        e.sourceRepo = s;
                        e.subPath = "";
                    }
                } else if (s.startsWith("http")) {
                    RepoTarget rt = parseTarget(s);
                    if (rt != null && rt.owner != null && !rt.owner.isEmpty()) {
                        e.sourceRepo = rt.owner + "/" + rt.repo;
                        e.subPath = rt.subPath;
                        e.sourceRef = "";
                    } else e.externalUrl = s;
                } else {
                    // e.g. github:owner/repo
                    String t = s.startsWith("github:") ? s.substring(7) : s;
                    RepoTarget rt = parseTarget(t);
                    if (rt != null) { e.sourceRepo = rt.owner + "/" + rt.repo; e.subPath = rt.subPath; }
                }
            } else if (srcObj instanceof JSONObject) {
                JSONObject so = (JSONObject) srcObj;
                String kind = so.optString("source", "").toLowerCase(Locale.US);
                rawLabel = so.toString();
                if ("github".equals(kind) || so.has("repo")) {
                    String repoStr = so.optString("repo", "");
                    if (repoStr.startsWith("https://")) {
                        RepoTarget rt = parseTarget(repoStr);
                        if (rt != null) { repoStr = rt.owner + "/" + rt.repo; }
                    }
                    e.sourceRepo = repoStr;
                    String shaP = so.optString("sha", "");
                    e.sourceRef = !shaP.isEmpty() ? shaP : so.optString("ref", "");
                    e.subPath = so.optString("path", "");
                    if (e.subPath.isEmpty()) e.subPath = so.optString("subdir", "");
                } else if (so.has("url")) {
                    String u = so.optString("url", "");
                    RepoTarget rt = parseTarget(u);
                    if (rt != null && rt.owner != null && !rt.owner.isEmpty()) {
                        e.sourceRepo = rt.owner + "/" + rt.repo;
                        String shaPin = so.optString("sha", "");
                        String ref = so.optString("ref", "");
                        e.sourceRef = !shaPin.isEmpty() ? shaPin : (!ref.isEmpty() ? ref : (rt.ref == null ? "" : rt.ref));
                        String pSub = so.optString("path", "");
                        e.subPath = !pSub.isEmpty() ? pSub : rt.subPath;
                    } else e.externalUrl = u;
                } else if ("command".equals(kind) || so.has("command")) {
                    e.installBlockedReason = "Plugin uses a local shell command source (\"" + so.optString("command", "") + "\") rather than a GitHub URL.";
                } else if (so.has("path")) {
                    e.sourceRepo = ownerRepo;
                    e.sourceRef = refLabel;
                    e.subPath = resolveRelativeDir(mpDirInRepo, so.optString("path", ""));
                }
            } else {
                // Missing source: try directory named after plugin under marketplace root
                e.sourceRepo = ownerRepo;
                e.sourceRef = refLabel;
                e.subPath = mpDirInRepo.isEmpty() ? ("plugins/" + e.name) : (mpDirInRepo + "/plugins/" + e.name);
            }

            JSONArray skArr = p.optJSONArray("skills");
            if (skArr != null) {
                for (int si = 0; si < skArr.length(); si++) {
                    String sp = skArr.optString(si, "").trim();
                    if (sp.isEmpty()) continue;
                    String resolved;
                    if (sp.startsWith(".") || sp.startsWith("/")) resolved = resolveRelativeDir(mpDirInRepo, sp);
                    else resolved = trimSlashes(sp);
                    if (!resolved.isEmpty() && !e.skillPaths.contains(resolved)) e.skillPaths.add(resolved);
                }
            }

            e.rawSourceLabel = rawLabel;
            if (seenNames.add(e.name.toLowerCase(Locale.US))) {
                report.marketplaceEntries.add(e);
            }
        }
    }

    private static String marketplaceRootDir(String mpPath) {
        String p = mpPath == null ? "" : mpPath.replace('\\', '/');
        String suffix = ".claude-plugin/marketplace.json";
        if (p.endsWith(suffix)) {
            String base = p.substring(0, p.length() - suffix.length());
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            return base;
        }
        String pd = parentDir(p);
        return pd == null ? "" : pd;
    }

    private static String resolveRelativeDir(String baseDir, String rel) {
        String clean = rel.replace('\\', '/');
        while (clean.startsWith("./")) clean = clean.substring(2);
        while (clean.startsWith("/")) clean = clean.substring(1);
        String joined = (baseDir == null || baseDir.isEmpty()) ? clean : baseDir + "/" + clean;
        // Normalize .. segments
        Deque<String> stack = new ArrayDeque<String>();
        for (String seg : joined.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) { if (!stack.isEmpty()) stack.removeLast(); }
            else stack.addLast(seg);
        }
        StringBuilder sb = new StringBuilder();
        for (String s : stack) { if (sb.length() > 0) sb.append('/'); sb.append(s); }
        return sb.toString();
    }

    // ==================== MCP config parsing & env placeholders ====================

    private static void parseMcpJsonInto(InstallReport report, String jsonText, String groupKey, String pluginNamePrefix) {
        JSONObject root;
        try { root = new JSONObject(jsonText.trim()); } catch (Exception e) {
            report.notes.add("Invalid JSON in .mcp.json for " + (pluginNamePrefix.isEmpty() ? groupKey : pluginNamePrefix));
            return;
        }
        JSONObject serversObj;
        if (root.optJSONObject("mcpServers") != null) serversObj = root.optJSONObject("mcpServers");
        else serversObj = root; // bare { "name": { ... } } format (used by official github plugin!)

        parseMcpServersObject(report, serversObj, groupKey, pluginNamePrefix);
    }

    private static void parseMcpServersObject(InstallReport report, JSONObject serversObj, String groupKey, String pluginNamePrefix) {
        Iterator<String> it = serversObj.keys();
        while (it.hasNext()) {
            String srvName = it.next();
            if (srvName.equals("mcpServers") && serversObj.optJSONObject("mcpServers") != null) {
                parseMcpServersObject(report, serversObj.optJSONObject("mcpServers"), groupKey, pluginNamePrefix);
                continue;
            }
            JSONObject sc = serversObj.optJSONObject(srvName);
            if (sc == null) continue;

            String url = sc.optString("url", "").trim();
            String command = sc.optString("command", "").trim();
            String displayName = pluginNamePrefix != null && !pluginNamePrefix.isEmpty()
                    ? (srvName.startsWith(pluginNamePrefix) ? srvName : pluginNamePrefix + "-" + srvName)
                    : srvName;

            if (url.isEmpty() && !command.isEmpty()) {
                JSONArray args = sc.optJSONArray("args");
                String argPreview = args != null && args.length() > 0 ? " " + args.optString(0) : "";
                report.skippedStdio.add(displayName + " (" + command + argPreview + ")");
                continue;
            }
            if (url.isEmpty()) continue; // neither url nor stdio — ignore

            McpServerConfig cfg = new McpServerConfig();
            cfg.name = displayName;
            cfg.url = cleanEnvTemplates(url, report.unresolvedVars);
            cfg.authToken = cleanEnvTemplates(sc.optString("authToken", ""), report.unresolvedVars);

            String type = sc.optString("type", "").toLowerCase(Locale.US);
            if (type.equals("http") || type.equals("streamable-http") || type.equals("streamhttp")) cfg.transport = "http";
            else if (type.equals("sse")) cfg.transport = "sse";
            else cfg.transport = "auto";

            JSONObject headers = sc.optJSONObject("headers");
            StringBuilder hdr = new StringBuilder();
            if (headers != null) {
                Iterator<String> hk = headers.keys();
                while (hk.hasNext()) {
                    String k = hk.next();
                    String v = headers.optString(k, "");
                    v = cleanEnvTemplates(v, report.unresolvedVars);
                    hdr.append(k).append(": ").append(v).append("\n");
                }
            }
            // Also support env block auth for HTTP headers if specified via "bearerTokenEnvVar" (Claude Code convention!)
            String bearerEnv = sc.optString("bearerTokenEnvVar", "");
            if (!bearerEnv.isEmpty()) {
                report.unresolvedVars.add(bearerEnv);
                cfg.authToken = "${" + bearerEnv + "}";
            }
            cfg.customHeaders = hdr.toString().trim();
            report.pendingMcp.add(new PendingMcp(cfg, groupKey));
        }
    }

    private static final Pattern ENV_PAT = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(:-([^}]*))?\\}");

    private static String cleanEnvTemplates(String input, Set<String> unresolvedOut) {
        if (input == null || input.isEmpty()) return input == null ? "" : input;
        Matcher m = ENV_PAT.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String var = m.group(1);
            String def = m.group(3); // null if no :-
            String repl;
            if (var.startsWith("CLAUDE_")) {
                repl = "";
            } else if (def != null) {
                repl = Matcher.quoteReplacement(def);
            } else {
                unresolvedOut.add(var);
                repl = Matcher.quoteReplacement("${" + var + "}");
            }
            m.appendReplacement(sb, repl);
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void collectEnvVars(String s, Set<String> out) {
        if (s == null) return;
        Matcher m = ENV_PAT.matcher(s);
        while (m.find()) {
            if (m.group(3) == null && !m.group(1).startsWith("CLAUDE_")) out.add(m.group(1));
        }
    }

    private static String substituteEnv(String s, Map<String, String> env) {
        if (s == null || s.isEmpty()) return "";
        Matcher m = ENV_PAT.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String val = env.get(m.group(1));
            if (val == null) val = m.group(3) != null ? m.group(3) : "";
            m.appendReplacement(sb, Matcher.quoteReplacement(val));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ==================== Zip extraction (Zip-Slip & zip-bomb guarded) ====================

    private static void extractZipSafely(InputStream zipIn, File destDir, ProgressCb cb) throws Exception {
        String rootCanon = destDir.getCanonicalPath();
        ZipInputStream zis = new ZipInputStream(new BufferedInputStream(zipIn));
        long totalBytes = 0;
        int entries = 0;
        try {
            ZipEntry entry;
            byte[] buf = new byte[32768];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.contains("__MACOSX/") || name.startsWith("__MACOSX")) { zis.closeEntry(); continue; }
                entries++;
                if (entries > 5000) throw new RuntimeException("Archive has too many files (limit 5000)");
                File outFile = new File(destDir, name);
                String canon = outFile.getCanonicalPath();
                if (!canon.equals(rootCanon) && !canon.startsWith(rootCanon + File.separator)) {
                    throw new RuntimeException("Unsafe zip entry path blocked: " + name);
                }
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                    zis.closeEntry();
                    continue;
                }
                outFile.getParentFile().mkdirs();
                FileOutputStream fos = new FileOutputStream(outFile);
                int n;
                long entryBytes = 0;
                while ((n = zis.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    entryBytes += n;
                    totalBytes += n;
                    if (entryBytes > 25 * 1024 * 1024) { fos.close(); throw new RuntimeException("Archive entry exceeds 25MB limit: " + name); }
                    if (totalBytes > 150 * 1024 * 1024) { fos.close(); throw new RuntimeException("Archive exceeds 150MB uncompressed limit"); }
                }
                fos.close();
                zis.closeEntry();
            }
        } finally {
            try { zis.close(); } catch (Exception ignored) {}
        }
        if (entries == 0) throw new RuntimeException("The zip archive is empty.");
    }

    // ==================== Small path helpers ====================

    private static String parentDir(String path) {
        if (path == null || path.isEmpty()) return "";
        String p = path.replace('\\', '/');
        int sl = p.lastIndexOf('/');
        return sl < 0 ? "" : p.substring(0, sl);
    }

    private static String trimSlashes(String s) {
        String t = s == null ? "" : s.trim();
        while (t.startsWith("/")) t = t.substring(1);
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private static String joinRepoPath(String scopePrefix, String rel) {
        String p = scopePrefix + rel;
        while (p.startsWith("/")) p = p.substring(1);
        return p;
    }

    private static String innermostPluginRoot(String scopeRelPath, List<String> pluginRoots) {
        String best = null;
        for (String pr : pluginRoots) {
            if (pr.isEmpty()) {
                if (best == null) best = "";
                continue;
            }
            boolean contains = scopeRelPath.equals(pr) || scopeRelPath.startsWith(pr + "/");
            if (contains) {
                if (best == null || pr.length() > best.length()) best = pr;
            }
        }
        return best;
    }

    private static String baseNameNoExt(String name) {
        if (name == null) return "item";
        String n = name;
        int sl = n.lastIndexOf('/');
        if (sl >= 0) n = n.substring(sl + 1);
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n;
    }

    private static void progress(ProgressCb cb, String msg, int done, int total) {
        if (cb != null) {
            try { cb.onProgress(msg, done, total); } catch (Exception ignored) {}
        }
    }
}
