package com.mylocal.plugins;

import android.content.Context;

import com.mylocal.ai.LocalModelEngine;
import com.mylocal.mcp.McpArgBuilder;
import com.mylocal.mcp.McpModels;
import com.mylocal.mcp.McpServerConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Executes a Claude skill / command / agent on-device honestly:
 * - Expands $ARGUMENTS, $1..$9, and named $arg placeholders
 * - Runs Claude Code !`command` dynamic shell injections (explicit invocations only)
 * - Runs explicit mcp:/tool:/connector:/github: directives and @tool mentions
 * - Runs safe read-only MCP tools on linked MCP servers when they clearly match arguments
 * - Loads bundled skill reference files (REFERENCE.md etc.)
 * - Runs matching connectors (GitHub, weather, Wikipedia, custom REST)
 * - Includes learned recall from the local model if the skill was trained into it
 * Never claims an LLM executed instructions that were only displayed as text.
 */
public class SkillRunner {
    private final Context ctx;
    private final SkillStore store;
    private final McpBridge mcpBridge;
    private final ConnectorStore connStore;
    private final ConnectorRunner connRunner;

    public SkillRunner(Context ctx, SkillStore store, McpBridge mcpBridge, ConnectorStore connStore) {
        this.ctx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        this.store = store;
        this.mcpBridge = mcpBridge;
        this.connStore = connStore;
        this.connRunner = new ConnectorRunner(connStore);
    }

    public String runSync(SkillItem item, String args, LocalModelEngine engine) {
        return runSync(item, args, engine, true);
    }

    public String runSync(SkillItem item, String args, LocalModelEngine engine, boolean explicitInvocation) {
        if (item == null) return "Skill not found.";
        if (!item.enabled && !explicitInvocation) {
            return "Skill \"" + item.name + "\" is disabled. Enable it in Plugins to let it auto-apply.";
        }

        final String argStr = args == null ? "" : args.trim();
        final String expanded = item.expandArguments(argStr);
        final StringBuilder out = new StringBuilder();

        String icon = "command".equals(item.type) ? "⌨️" : ("agent".equals(item.type) ? "🤖" : "🧩");
        out.append(icon).append(" ").append(item.name).append(" (").append(item.typeLabel()).append(")");
        if (item.pluginName != null && !item.pluginName.isEmpty()) out.append(" · plugin: ").append(item.pluginName);
        out.append("\n");
        if (argStr.isEmpty()) out.append("No arguments given.");
        else out.append("Arguments: ").append(argStr);
        out.append("\n\n");

        List<String> toolSections = new ArrayList<String>();
        List<String> shellSections = new ArrayList<String>();
        Set<String> executedToolKeys = new HashSet<String>();
        boolean[] explicitMcpRan = new boolean[]{false};

        // 1. Claude Code !`command` dynamic context blocks
        List<BangBlock> bangs = findBangBlocks(expanded);
        String expandedAfterShell = expanded;
        if (!bangs.isEmpty()) {
            if (explicitInvocation) {
                StringBuilder sbReplace = new StringBuilder();
                int last = 0;
                for (BangBlock bb : bangs) {
                    sbReplace.append(expanded, last, bb.start);
                    String result = runShellCommandWithDir(bb.command, item.id, store);
                    shellSections.add("$ " + bb.command + "\n" + result);
                    sbReplace.append(result.length() > 1200 ? result.substring(0, 1200) + "\n…(truncated)" : result);
                    last = bb.end;
                }
                sbReplace.append(expanded.substring(last));
                expandedAfterShell = sbReplace.toString();
            } else {
                shellSections.add("Auto-apply skipped " + bangs.size() + " shell command(s) for safety (e.g. `"
                        + bangs.get(0).command + "`). Run explicitly with /skill " + item.name + " " + argStr + " to execute shell commands.");
            }
        }

        // 2. Explicit directives (mcp:, tool:, connector:, github:, fenced ```mcp blocks, @tool)
        runExplicitDirectives(item, expandedAfterShell, argStr, explicitInvocation, executedToolKeys, toolSections, explicitMcpRan);

        // 3. Auto safe read-only MCP matching against linked MCP servers (or mentioned tool names)
        runAutoLinkedMcp(item, argStr, expanded, explicitInvocation, executedToolKeys, toolSections);

        // 4. Connectors (GitHub, weather, custom connectors) matching args or skill keywords
        runMatchingConnectors(item, argStr, explicitInvocation, toolSections);

        // Emit real tool/action results first
        boolean realResultsProduced = !toolSections.isEmpty() || (explicitInvocation && !shellSections.isEmpty());
        if (!toolSections.isEmpty() || !shellSections.isEmpty()) {
            out.append(realResultsProduced ? "════════ Real execution results ════════\n" : "════════ Execution notes (no external actions run) ════════\n");
            for (String ts : toolSections) out.append(ts).append("\n\n");
            for (String ss : shellSections) out.append(ss).append("\n\n");
        }

        // 5. Load referenced bundled files
        Map<String, String> refs = loadReferencedFiles(item, expandedAfterShell + "\n" + argStr);
        if (!refs.isEmpty()) {
            out.append("════════ Bundled skill reference files ════════\n");
            int budget = 12000;
            for (Map.Entry<String, String> en : refs.entrySet()) {
                if (budget <= 0) break;
                String content = en.getValue();
                if (content.length() > budget) content = content.substring(0, budget) + "\n… (truncated)";
                budget -= content.length();
                out.append("📄 ").append(en.getKey()).append(":\n").append(content).append("\n\n");
            }
        }

        // 6. Model recall if trained on this skill (honest: only learned text recall, never fake LLM execution)
        String recallSection = null;
        if (engine != null) {
            String query = item.name + (argStr.isEmpty() ? "" : " " + firstChars(argStr, 120));
            String r = engine.generate(query);
            if (r != null && !isUnmatchedModelReply(r) && !r.trim().isEmpty()) {
                recallSection = "🧠 Your model's learned recall on this skill:\n" + firstChars(r.trim(), 1800);
            }
        }
        if (recallSection != null) {
            out.append("════════ Local model memory recall ════════\n").append(recallSection).append("\n\n");
        }

        // 7. The skill's actual instructions (expanded with arguments) — what Claude would follow
        out.append("════════ Skill instructions (expanded) ════════\n");
        out.append("Type: ").append(item.typeLabel());
        if (!item.enabled) out.append(" · DISABLED (enable in Plugins for auto-apply)");
        out.append("\n");
        String instr = expandedAfterShell.trim();
        int maxInstr = 7500;
        if (instr.length() > maxInstr) {
            out.append(instr.substring(0, maxInstr)).append("\n\n… (instructions truncated at ").append(maxInstr)
                    .append(" chars — full text in Plugins → tap this item → View full text / Copy full prompt)");
        } else {
            out.append(instr);
        }

        // Honest footer explaining what ran vs. what remains for an LLM
        out.append("\n\n──────── How MyLocal runs skills ────────\n");
        boolean anyRealAction = realResultsProduced;
        if (!anyRealAction && recallSection == null) {
            out.append("No external tool, shell command, or connector produced output for this input yet");
            if (!item.mcpServerIds.isEmpty()) out.append(" (this skill has linked MCP servers — make sure they're connected in MCP)");
            out.append(".\n");
            out.append("MyLocal's small on-device model is not Claude: it executes real tools/commands above and can memorize a skill's text via 'Train model on skill', but it doesn't run Claude's reasoning over prose instructions.\n");
            out.append("To get Claude-style reasoning on these exact instructions: tap Copy Full Prompt in Plugins (or use /skill ").append(item.name).append(" args) and paste into your preferred AI, or connect an LLM MCP server and call it with these instructions.");
        } else if (anyRealAction) {
            out.append("Results above come from real commands/tools/APIs run on your device. The skill instructions are also included so you (or an LLM you paste them into) can apply any remaining reasoning steps.");
        }
        if (!item.mcpServerIds.isEmpty()) {
            out.append("\nLinked MCP servers: ").append(item.mcpServerIds.size()).append(" (").append(item.mcpServerIds.get(0)).append(item.mcpServerIds.size() > 1 ? ", …" : "").append(")");
        }
        return out.toString();
    }

    private static boolean isUnmatchedModelReply(String r) {
        String t = r.trim();
        return t.startsWith("I haven't been taught that specific request yet")
                || t.startsWith("I do not know that yet")
                || t.startsWith("I can't respond to that because of a restriction");
    }

    /** Full copy-pasteable prompt for an external LLM, including arguments and bundled text references. */
    public String buildExternalPrompt(SkillItem item, String args) {
        StringBuilder sb = new StringBuilder();
        if (item.description != null && !item.description.isEmpty()) {
            sb.append("Skill: ").append(item.name).append(" — ").append(item.description).append("\n\n");
        }
        sb.append(item.expandArguments(args));
        Map<String, String> refs = loadReferencedFiles(item, item.body + "\n" + args);
        int budget = 30000;
        for (Map.Entry<String, String> en : refs.entrySet()) {
            if (budget <= 0) break;
            String c = en.getValue();
            if (c.length() > budget) c = c.substring(0, budget) + "\n…(truncated)";
            budget -= c.length();
            sb.append("\n\n--- Reference file: ").append(en.getKey()).append(" ---\n").append(c);
        }
        return sb.toString();
    }

    // ==================== Shell (!`cmd`) ====================

    private static class BangBlock {
        int start, end;
        String command;
        BangBlock(int s, int e, String c) { start = s; end = e; command = c; }
    }

    private static List<BangBlock> findBangBlocks(String text) {
        List<BangBlock> out = new ArrayList<BangBlock>();
        if (text == null) return out;
        // Claude Code dynamic syntax: !`command`
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("!`([^`\\n]+)`").matcher(text);
        while (m.find()) out.add(new BangBlock(m.start(), m.end(), m.group(1).trim()));
        return out;
    }

    public static String runShellCommand(String cmd, String skillItemIdWorkDir) {
        return runShellCommandWithDir(cmd, skillItemIdWorkDir, null);
    }

    public static String runShellCommandWithDir(String cmd, String skillItemIdWorkDir, SkillStore store) {
        String shell = new File("/system/bin/sh").exists() ? "/system/bin/sh" : (new File("/bin/sh").exists() ? "/bin/sh" : "sh");
        File cwd = null;
        if (store != null && skillItemIdWorkDir != null) cwd = store.getFilesDirForItem(skillItemIdWorkDir);
        if (cwd == null || !cwd.isDirectory()) cwd = new File(".");
        ProcessBuilder pb = new ProcessBuilder(shell, "-c", cmd);
        pb.directory(cwd);
        pb.redirectErrorStream(true);
        pb.environment().put("SKILL_DIR", cwd.getAbsolutePath());
        pb.environment().put("CLAUDE_PLUGIN_ROOT", cwd.getAbsolutePath());
        Process proc = null;
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            proc = pb.start();
            final InputStream is = proc.getInputStream();
            final StringBuilder captured = new StringBuilder();
            Future<?> reader = ex.submit(new Runnable() {
                @Override public void run() {
                    try {
                        InputStreamReader r = new InputStreamReader(is, "UTF-8");
                        char[] buf = new char[4096];
                        int n, total = 0;
                        while ((n = r.read(buf)) != -1) {
                            if (total < 16000) captured.append(buf, 0, n);
                            total += n;
                        }
                    } catch (Exception ignored) {}
                }
            });
            // Process.waitFor(long, TimeUnit) & destroyForcibly() require API 26; minSdk is 24 so use API-1-safe timeout loop.
            final Process p = proc;
            final boolean[] done = new boolean[]{false};
            Thread waiter = new Thread(new Runnable() {
                @Override public void run() {
                    try { p.waitFor(); } catch (Exception ignored) {}
                    synchronized (done) { done[0] = true; }
                }
            });
            waiter.setDaemon(true);
            waiter.start();
            long deadline = System.currentTimeMillis() + 15000L;
            while (System.currentTimeMillis() < deadline) {
                synchronized (done) { if (done[0]) break; }
                try { Thread.sleep(80); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
            boolean finished;
            synchronized (done) { finished = done[0]; }
            if (!finished) {
                try { proc.destroy(); } catch (Exception ignored) {}
                try { waiter.join(1500); } catch (Exception ignored) {}
                reader.cancel(true);
                return "[Command timed out after 15s and was terminated]\n" + captured.toString().trim();
            }
            try { reader.get(3, TimeUnit.SECONDS); } catch (Exception ignored) {}
            String outStr = captured.toString().trim();
            if (outStr.length() > 8000) outStr = outStr.substring(0, 8000) + "\n… (output truncated)";
            int code = -1;
            try { code = p.exitValue(); } catch (Exception ignored) {}
            return outStr.isEmpty() ? "[Exit code " + code + ", no output]" : (code == 0 ? outStr : "[Exit code " + code + "]\n" + outStr);
        } catch (Exception e) {
            if (proc != null) proc.destroy();
            return "Shell execution error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            ex.shutdownNow();
        }
    }

    // ==================== MCP directives & matching ====================

    private static class ExplicitMcpCall {
        String ref;      // tool name or server/tool
        String argText;  // raw args / JSON
        boolean isExplicit = true;
    }

    private void runExplicitDirectives(SkillItem item, String expanded, String argStr, boolean explicitInvocation,
                                       Set<String> executedKeys, List<String> toolSections, boolean[] explicitMcpRan) {
        List<ExplicitMcpCall> calls = new ArrayList<ExplicitMcpCall>();
        Set<String> connectorLines = new LinkedHashSet<String>();
        Set<String> githubLines = new LinkedHashSet<String>();

        // Parse lines & fenced mcp blocks from the SKILL's own directives (not from expanded user text unless user typed directives)
        String[] lines = expanded.split("\\n");
        boolean inMcpFence = false;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.startsWith("```")) {
                String tag = line.length() > 3 ? line.substring(3).trim().toLowerCase(Locale.US) : "";
                if (!inMcpFence && (tag.equals("mcp") || tag.equals("tool") || tag.startsWith("mcp "))) inMcpFence = true;
                else if (inMcpFence) inMcpFence = false;
                continue;
            }
            String low = line.toLowerCase(Locale.US);
            if (inMcpFence && !line.isEmpty()) {
                if (line.startsWith("{")) {
                    try {
                        JSONObject jo = new JSONObject(line);
                        String tool = jo.optString("tool", jo.optString("name", jo.optString("tool_name", "")));
                        Object a = jo.has("arguments") ? jo.opt("arguments") : (jo.has("args") ? jo.opt("args") : null);
                        if (!tool.isEmpty()) {
                            ExplicitMcpCall c = new ExplicitMcpCall();
                            c.ref = tool;
                            c.argText = a instanceof JSONObject ? ((JSONObject) a).toString() : (a != null ? String.valueOf(a) : "");
                            calls.add(c);
                        }
                    } catch (Exception ignored) {}
                } else {
                    ExplicitMcpCall c = parseMcpLine(line);
                    if (c != null) calls.add(c);
                }
                continue;
            }
            if (low.startsWith("mcp:") || low.startsWith("tool:") || low.startsWith("mcp ")) {
                ExplicitMcpCall c = parseMcpLine(line.replaceFirst("^(?i)(mcp|tool)[:\\s]+", ""));
                if (c != null) calls.add(c);
            } else if (low.startsWith("connector:")) {
                connectorLines.add(line.substring("connector:".length()).trim());
            } else if (low.startsWith("github:")) {
                githubLines.add(line.substring("github:".length()).trim());
            }
        }

        // Fenced ```bash blocks starting with connector: or explicit user arg directives
        String userArgTrim = argStr.trim();
        if (userArgTrim.toLowerCase(Locale.US).startsWith("mcp:") || userArgTrim.toLowerCase(Locale.US).startsWith("tool:")) {
            ExplicitMcpCall c = parseMcpLine(userArgTrim.replaceFirst("^(?i)(mcp|tool):\\s*", ""));
            if (c != null) calls.add(c);
        }
        if (userArgTrim.toLowerCase(Locale.US).startsWith("github:")) {
            githubLines.add(userArgTrim.substring(7).trim());
        }
        if (userArgTrim.toLowerCase(Locale.US).startsWith("connector:")) {
            connectorLines.add(userArgTrim.substring(10).trim());
        }

        // Also explicit @toolname in args (not auto-triggered from prose)
        if (!argStr.isEmpty()) {
            java.util.regex.Matcher am = java.util.regex.Pattern.compile("(?:^|\\s)@([A-Za-z_][A-Za-z0-9_/-]*)\\s*([^\\n]*)").matcher(argStr);
            while (am.find()) {
                ExplicitMcpCall c = new ExplicitMcpCall();
                c.ref = am.group(1);
                c.argText = am.group(2) == null ? "" : am.group(2).trim();
                calls.add(c);
            }
        }

        List<McpModels.ToolInfo> tools = mcpBridge != null ? safeTools() : new ArrayList<McpModels.ToolInfo>();
        for (ExplicitMcpCall call : calls) {
            McpModels.ToolInfo tool = resolveToolByRef(tools, call.ref, item.mcpServerIds);
            if (tool == null) {
                // Check linked servers even if not yet connected: try to connect? Bridge getConnectedTools only has connected tools.
                String key = "missing:" + call.ref;
                if (executedKeys.add(key)) {
                    toolSections.add("🔌 MCP " + call.ref + " — server not connected right now. Open MCP (/mcp connect) or Plugins → item → linked MCP servers to connect it, then retry.");
                }
                continue;
            }
            String key = tool.serverId + "/" + tool.name + "|" + call.argText;
            if (!executedKeys.add(key)) continue;
            explicitMcpRan[0] = true;
            toolSections.add(executeMcpTool(tool, call.argText));
        }

        for (String gh : githubLines) {
            if (gh.isEmpty()) continue;
            String key = "gh:" + gh;
            if (executedKeys.add(key)) toolSections.add(connRunner.runGitHub(gh));
        }

        for (String cl : connectorLines) {
            if (cl.isEmpty()) continue;
            String key = "conn:" + cl;
            if (!executedKeys.add(key)) continue;
            toolSections.add(runConnectorByText(cl));
        }
    }

    private static ExplicitMcpCall parseMcpLine(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) return null;
        // Format: server/tool {...} or toolname key=val ...
        String name = s;
        String rest = "";
        int ws = s.indexOf(' ');
        int tab = s.indexOf('\t');
        int cut = ws >= 0 ? (tab >= 0 ? Math.min(ws, tab) : ws) : tab;
        if (cut > 0) { name = s.substring(0, cut); rest = s.substring(cut + 1).trim(); }
        else name = s;
        ExplicitMcpCall c = new ExplicitMcpCall();
        c.ref = name.replaceFirst("^mcp__", "").replace("__", "/");
        // Handle claude tool id form mcp__server__tool -> server/tool
        String orig = name;
        if (orig.startsWith("mcp__")) {
            String stripped = orig.substring(5);
            int idx = stripped.indexOf("__");
            if (idx > 0) c.ref = stripped.substring(0, idx) + "/" + stripped.substring(idx + 2);
        }
        c.argText = rest;
        return c;
    }

    private static McpModels.ToolInfo resolveToolByRef(List<McpModels.ToolInfo> tools, String ref, List<String> preferredServerIds) {
        if (ref == null || ref.isEmpty()) return null;
        String r = ref.trim().toLowerCase(Locale.US);
        String wantSrv = null, wantTool = r;
        if (r.contains("/")) {
            int sl = r.indexOf('/');
            wantSrv = r.substring(0, sl);
            wantTool = r.substring(sl + 1);
        }
        McpModels.ToolInfo best = null;
        for (McpModels.ToolInfo t : tools) {
            String tn = t.name.toLowerCase(Locale.US);
            String srvId = t.serverId == null ? "" : t.serverId.toLowerCase(Locale.US);
            String srvName = t.serverName == null ? "" : t.serverName.toLowerCase(Locale.US);
            if (wantSrv != null) {
                if ((srvId.equals(wantSrv) || srvName.equals(wantSrv)) && tn.equals(wantTool)) return t;
                continue;
            }
            if (tn.equals(r)) {
                if (preferredServerIds != null && preferredServerIds.contains(t.serverId)) return t; // linked server wins immediately
                if (best == null) best = t;
            }
        }
        if (best != null) return best;
        // Suffix match for namespaced tools (e.g. "search" matching "github_search")
        for (McpModels.ToolInfo t : tools) {
            if (t.name.toLowerCase(Locale.US).endsWith("_" + r)) {
                if (preferredServerIds != null && preferredServerIds.contains(t.serverId)) return t;
                if (best == null) best = t;
            }
        }
        return best;
    }

    private String executeMcpTool(McpModels.ToolInfo tool, String argText) {
        try {
            JSONObject args;
            String raw = argText == null ? "" : argText.trim();
            if (!raw.isEmpty()) {
                args = McpArgBuilder.buildArgs(tool.inputSchema, raw);
                JSONObject nat = McpArgBuilder.buildFromNatural(tool, raw, false);
                if (nat != null) {
                    for (String req : tool.requiredParams()) {
                        if (args.isNull(req) && !nat.isNull(req)) args.put(req, nat.opt(req));
                    }
                }
            } else {
                args = McpArgBuilder.buildFromNatural(tool, tool.name.replace('_', ' '), false);
                // Don't pass the tool name itself as a fake search query for zero-required tools
                if (tool.requiredParams().isEmpty() && args.length() > 0) {
                    java.util.Iterator<String> keyIt = args.keys();
                        while (keyIt.hasNext()) { String r = keyIt.next();
                        Object v = args.opt(r);
                        if (v instanceof String && ((String) v).equals(tool.name.replace('_', ' '))) args.remove(r);
                    }
                }
            }
            McpModels.ToolResult res = mcpBridge.callTool(tool.serverId, tool.name, args);
            if (res == null) return "🔌 MCP " + tool.name + " — returned null result";
            StringBuilder sb = new StringBuilder();
            sb.append("🔌 MCP ").append(tool.serverName == null ? "" : tool.serverName + " / ").append(tool.name);
            if (args.length() > 0) sb.append("\nArgs: ").append(args.toString());
            sb.append("\n");
            if (res.isError) sb.append("⚠ Error: ");
            sb.append(res.displayText());
            if (res.images != null && !res.images.isEmpty()) {
                sb.append("\n[Tool also returned ").append(res.images.size()).append(" image(s) — call it via /tool or @tool in chat to view images inline]");
            }
            String text = sb.toString();
            if (text.length() > 12000) text = text.substring(0, 12000) + "\n… (result truncated)";
            return text;
        } catch (Exception e) {
            return "🔌 MCP " + tool.name + " failed: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private void runAutoLinkedMcp(SkillItem item, String argStr, String expanded, boolean explicitInvocation,
                                  Set<String> executedKeys, List<String> toolSections) {
        if (mcpBridge == null || argStr.isEmpty()) return;
        List<McpModels.ToolInfo> all = safeTools();
        if (all.isEmpty()) return;

        // Only auto-call read-only/safe tools on linked servers (or explicit invocation referencing a tool in skill body)
        List<McpModels.ToolInfo> pool = new ArrayList<McpModels.ToolInfo>();
        for (McpModels.ToolInfo t : all) {
            boolean linked = item.mcpServerIds != null && item.mcpServerIds.contains(t.serverId);
            if (linked && t.isReadOnlyOrSafe()) pool.add(t);
        }
        if (pool.isEmpty()) return;
        McpArgBuilder.ToolMatch m = McpArgBuilder.findBestToolMatch(argStr, pool);
        if (m != null && m.tool != null) {
            String key = m.tool.serverId + "/" + m.tool.name;
            boolean already = false;
            for (String k : executedKeys) if (k.startsWith(key + "|")) { already = true; break; }
            if (!already) {
                toolSections.add(executeMcpTool(m.tool, argStr));
            }
        }
    }

    private List<McpModels.ToolInfo> safeTools() {
        try {
            List<McpModels.ToolInfo> t = mcpBridge.getConnectedTools();
            return t != null ? t : new ArrayList<McpModels.ToolInfo>();
        } catch (Exception e) {
            return new ArrayList<McpModels.ToolInfo>();
        }
    }

    // ==================== Connectors ====================

    private void runMatchingConnectors(SkillItem item, String argStr, boolean explicitInvocation, List<String> toolSections) {
        if (argStr == null || argStr.trim().isEmpty()) return;
        String s = argStr.trim();
        String sl = s.toLowerCase(Locale.US);

        // @github or github intent
        if (sl.startsWith("@github")) {
            String r = connRunner.tryNaturalGitHub(s);
            if (r != null) toolSections.add(r);
        } else {
            String gh = connRunner.tryNaturalGitHub(s);
            if (gh != null) toolSections.add(gh);
        }

        // Built-in weather (only if user asked for weather and skill/args context isn't a strict code command)
        CustomConnector weather = connStore.getCustom("builtin_weather");
        if (weather != null && weather.enabled && (sl.startsWith("weather") || sl.contains("weather in ") || sl.startsWith("forecast "))) {
            toolSections.add(connRunner.runCustom(weather, s));
        }

        // Explicit custom connector by name mentioned in args or skill body (e.g. "wikipedia Albert Einstein" or custom REST connector)
        List<CustomConnector> customList = connStore.listCustom();
        for (CustomConnector c : customList) {
            if (!c.enabled || "builtin_weather".equals(c.id)) continue;
            String cn = c.name.toLowerCase(Locale.US);
            boolean matched = sl.startsWith("wiki ") || sl.startsWith("wikipedia ") ? "wikipedia".equals(c.builtinKind)
                    : (sl.startsWith(cn.toLowerCase(Locale.US) + " ") || sl.equals(cn.toLowerCase(Locale.US)) || c.autoEnabled && matchesTrigger(c, sl));
            if (matched) {
                String input = s;
                if (sl.startsWith(cn.toLowerCase(Locale.US) + " ")) input = s.substring(c.name.length()).trim();
                toolSections.add(connRunner.runCustom(c, input));
            }
        }
    }

    private boolean matchesTrigger(CustomConnector c, String lowerInput) {
        if (c.triggerWords == null || c.triggerWords.trim().isEmpty()) return false;
        for (String w : c.triggerWords.split(",")) {
            String kw = w.trim().toLowerCase(Locale.US);
            if (kw.length() >= 3 && (" " + lowerInput + " ").contains(" " + kw)) return true;
        }
        return false;
    }

    private String runConnectorByText(String text) {
        String s = text.trim();
        String sl = s.toLowerCase(Locale.US);
        if (sl.startsWith("github ") || sl.startsWith("gh ")) return connRunner.runGitHub(s);
        if (sl.startsWith("weather")) {
            CustomConnector w = connStore.getCustom("builtin_weather");
            if (w != null) return connRunner.runCustom(w, s);
        }
        for (CustomConnector c : connStore.listCustom()) {
            String cn = c.name.toLowerCase(Locale.US);
            if (sl.equals(cn) || sl.startsWith(cn + " ") || (c.builtinKind != null && !c.builtinKind.isEmpty() && sl.startsWith(c.builtinKind))) {
                String input = sl.equals(cn) ? "" : s.substring(cn.length()).trim();
                return connRunner.runCustom(c, input);
            }
        }
        return "Connector \"" + s + "\" not found. Check Plugins → Connectors for your configured connector names (e.g. connector: github repo owner/repo).";
    }

    // ==================== Bundled reference files ====================

    private Map<String, String> loadReferencedFiles(SkillItem item, String contextText) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        List<String> files = store.listBundledFiles(item.id);
        if (files.isEmpty()) return out;
        String ctxLow = contextText == null ? "" : contextText.toLowerCase(Locale.US);

        for (String rel : files) {
            String base = rel.substring(rel.lastIndexOf('/') + 1);
            boolean mentioned = containsToken(ctxLow, rel.toLowerCase(Locale.US)) || containsToken(ctxLow, base.toLowerCase(Locale.US));
            // Also include primary markdown references in the skill root when short and skill mentions "reference"/"form"
            if (!mentioned && (rel.equals("REFERENCE.md") || rel.equals("FORMS.md") || rel.equals("reference.md")) && ctxLow.contains("reference")) {
                mentioned = true;
            }
            if (!mentioned) continue;
            if (!isReadableTextFile(rel)) continue;
            String content = store.readBundledFile(item.id, rel, 14000);
            if (content != null) out.put(rel, content);
            if (out.size() >= 5) break;
        }
        return out;
    }

    private static boolean isReadableTextFile(String rel) {
        String l = rel.toLowerCase(Locale.US);
        return l.endsWith(".md") || l.endsWith(".txt") || l.endsWith(".json") || l.endsWith(".csv")
                || l.endsWith(".yaml") || l.endsWith(".yml") || l.endsWith(".tex") || l.endsWith(".rst") || l.endsWith(".html") || l.endsWith(".xml");
    }

    private static boolean containsToken(String hay, String needle) {
        if (needle.isEmpty()) return false;
        int idx = hay.indexOf(needle);
        while (idx >= 0) {
            int end = idx + needle.length();
            char before = idx == 0 ? ' ' : hay.charAt(idx - 1);
            char after = end >= hay.length() ? ' ' : hay.charAt(end);
            if (!Character.isLetterOrDigit(before) && before != '/' && !Character.isLetterOrDigit(after) && after != '/') return true;
            idx = hay.indexOf(needle, idx + 1);
        }
        return false;
    }

    private static String firstChars(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
