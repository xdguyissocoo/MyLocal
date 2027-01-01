package com.mylocal.plugins;

import android.content.Context;

import com.mylocal.ai.LocalModelEngine;
import com.mylocal.mcp.McpManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/**
 * Shared slash-command & natural-message router for Claude skills, commands, agents, plugins,
 * GitHub connector, and custom REST connectors. Used by both MainActivity (chat) and TerminalActivity.
 * All methods that may touch network MUST be called from a background thread (see MainActivity wiring).
 */
public class PluginCommands {
    /** Built-in chat commands that an installed Claude command must never shadow. */
    public static final Set<String> RESERVED = new HashSet<String>(Arrays.asList(
            "train", "remember", "knowledge", "memory", "forget", "restrict", "restrictions", "unrestrict",
            "name", "imagine", "help", "mcp", "tool", "skill", "skills", "plugin", "plugins", "github", "gh",
            "connector", "connectors", "clear", "ai"));

    public interface Opener {
        /** Open PluginsActivity on given tab ("connectors", "marketplace", or null), optionally auto-installing installUrl or loading openMarketplace. */
        void openPlugins(String tab, String installUrl, String openMarketplace);
    }

    private final Context appCtx;
    private final SkillStore store;
    private final ConnectorStore connStore;
    private final McpBridge mcpBridge;
    private final ConnectorRunner connRunner;
    private final SkillRunner skillRunner;

    public PluginCommands(Context ctx) {
        this(ctx, SkillStore.get(ctx), ConnectorStore.get(ctx), new McpManagerBridge(ctx.getApplicationContext()));
    }

    public PluginCommands(Context ctx, SkillStore store, ConnectorStore connStore, McpBridge bridge) {
        Context a = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        this.appCtx = a;
        this.store = store;
        this.connStore = connStore;
        this.mcpBridge = bridge;
        this.connRunner = new ConnectorRunner(connStore);
        this.skillRunner = new SkillRunner(a, store, bridge, connStore);
    }

    public String runItemDirect(SkillItem item, String args, LocalModelEngine engine) {
        return skillRunner.runSync(item, args, engine, true);
    }

    public SkillStore getStore() { return store; }
    public ConnectorStore getConnStore() { return connStore; }

    private static String headOf(String text) {
        String t = text == null ? "" : text.trim();
        if (t.startsWith("/")) t = t.substring(1);
        int sp = t.indexOf(' ');
        if (sp < 0) sp = t.indexOf('\n');
        return (sp > 0 ? t.substring(0, sp) : t).toLowerCase(Locale.US);
    }

    private static String restOf(String text) {
        String t = text == null ? "" : text.trim();
        if (t.startsWith("/")) t = t.substring(1);
        int sp = t.indexOf(' ');
        int nl = t.indexOf('\n');
        if (sp < 0 || (nl >= 0 && nl < sp)) sp = nl;
        return sp >= 0 ? t.substring(sp + 1).trim() : "";
    }

    /** Exact name or slug match (never ambiguous-prefix matches) so /<word> is predictable. */
    public SkillItem findExact(String nameOrSlug) {
        if (nameOrSlug == null) return null;
        String q = nameOrSlug.trim();
        while (q.startsWith("/")) q = q.substring(1);
        if (q.isEmpty()) return null;
        List<SkillItem> all = store.listAll();
        for (SkillItem s : all) if (s.name.equalsIgnoreCase(q) && s.enabled) return s;
        for (SkillItem s : all) if (s.name.equalsIgnoreCase(q)) return s;
        String qs = SkillItem.slug(q);
        for (SkillItem s : all) if (SkillItem.slug(s.name).equals(qs) && s.enabled) return s;
        for (SkillItem s : all) if (SkillItem.slug(s.name).equals(qs)) return s;
        return null;
    }

    /** Does this slash command belong to plugins/skills/github/connectors? */
    public boolean isPluginSlash(String text) {
        if (text == null || !text.trim().startsWith("/")) return false;
        String h = headOf(text);
        if (h.equals("plugin") || h.equals("plugins") || h.equals("skill") || h.equals("skills")
                || h.equals("agent") || h.equals("github") || h.equals("gh")
                || h.equals("connector") || h.equals("connectors")) return true;
        if (RESERVED.contains(h)) return false;
        return findExact(h) != null;
    }

    /** Commands like bare /plugins or /plugin open that should open the Plugins UI in chat. */
    public boolean shouldOpenUi(String text) {
        if (text == null || !text.trim().startsWith("/")) return false;
        String h = headOf(text);
        String r = restOf(text).trim().toLowerCase(Locale.US);
        if (h.equals("plugins") || h.equals("plugin")) {
            return r.isEmpty() || r.equals("open") || r.equals("ui") || r.equals("settings");
        }
        if (h.equals("skills")) return r.equals("open") || r.equals("ui");
        return false;
    }

    public String pluginHelpText(boolean terminalMode) {
        StringBuilder sb = new StringBuilder();
        sb.append("Plugins, Claude Skills & Connectors\n");
        sb.append("Installed: ").append(store.countByType("skill")).append(" skills, ")
                .append(store.countByType("command")).append(" commands, ").append(store.countByType("agent")).append(" agents\n\n");
        sb.append(terminalMode ? "Plugin commands (no leading slash needed):\n" : "Plugin commands:\n");
        String p = terminalMode ? "  " : "/";
        sb.append(p).append("plugin open            - open Plugins & Connectors screen\n");
        sb.append(p).append("plugin list            - list installed skills, commands, agents\n");
        sb.append(p).append("plugin install <url>   - install Claude skills/plugins from GitHub URL or owner/repo\n");
        sb.append(p).append("plugin marketplace [url] - browse a Claude plugin marketplace\n");
        sb.append(p).append("skills [filter]        - list installed skills\n");
        sb.append(p).append("skill <name> [args]    - run a skill or command\n");
        sb.append(p).append("agent <name> [args]    - run an installed agent persona\n");
        sb.append(p).append("<commandName> [args]  - run an installed Claude slash command directly\n");
        sb.append(p).append("github <op>            - GitHub connector: repos, repo, issues, issue, create_issue, read, ls, prs, search_repos…\n");
        sb.append("  @github <request>   - natural GitHub request in chat (e.g. @github issues anthropics/skills)\n");
        sb.append(p).append("connector list         - list REST connectors (weather, Wikipedia, custom)\n");
        sb.append(p).append("connector run <name> <input> - run a connector\n\n");
        sb.append("Skill subcommands: plugin train <name>, plugin enable|disable <name>, plugin auto <name>, plugin remove <name>\n");
        sb.append("Also: /mcp add <url> connects MCP tools by URL; Plugins → Marketplace has 300+ Claude plugins with one-tap install.");
        return sb.toString();
    }

    public String listInstalledText(String filter) {
        List<SkillItem> all = store.listAll();
        String f = filter == null ? "" : filter.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("🧩 Installed Plugins, Skills & Commands\n");
        sb.append("Skills: ").append(store.countByType("skill"))
                .append(" · Commands: ").append(store.countByType("command"))
                .append(" · Agents: ").append(store.countByType("agent")).append("\n\n");
        int shown = 0;
        for (SkillItem s : all) {
            if (!f.isEmpty() && !(s.name + " " + s.description + " " + s.pluginName + " " + s.source).toLowerCase(Locale.US).contains(f)) continue;
            if (shown >= 80) { sb.append("… and more (use /skills <filter> to narrow down)\n"); break; }
            String tag = "skill".equals(s.type) ? "🧩" : ("command".equals(s.type) ? "⌨️ /" : "🤖 ");
            sb.append(s.enabled ? "" : "⏸ ").append(tag).append(s.name);
            if (!s.enabled) sb.append(" (disabled)");
            else if ("skill".equals(s.type) && s.autoTrigger) sb.append(" [auto-apply]");
            if (s.trainedToModel) sb.append(" 🧠");
            sb.append("\n");
            if (s.description != null && !s.description.isEmpty()) {
                String d = s.description.replace('\n', ' ');
                sb.append("   ").append(d.length() > 110 ? d.substring(0, 110) + "…" : d).append("\n");
            }
            shown++;
        }
        if (shown == 0) {
            sb.append(f.isEmpty() ? "Nothing installed yet. Try:\n• /plugin install anthropics/skills\n• /plugin open → Marketplace tab for 300+ Claude plugins\n• /plugin install https://github.com/anthropics/skills/tree/main/skills/pdf\n"
                    : "Nothing matches \"" + filter + "\". Open Plugins to install more.");
        } else {
            sb.append("\nRun a skill with /skill <name> <args> (or /<commandName> <args>).");
        }
        return sb.toString().trim();
    }

    /** Install a GitHub URL / owner/repo synchronously (call off UI thread!). */
    public String installFromUrlSync(String target, boolean quietPromptNote) {
        if (target == null || target.trim().isEmpty()) {
            return "Usage: /plugin install <github-url-or-owner/repo>\nExample: /plugin install anthropics/skills\nOr a single skill folder: /plugin install https://github.com/anthropics/skills/tree/main/skills/pdf";
        }
        String t = target.trim();
        // Raw URL pasted as markdown? If user passed markdown starting with --- handle separately.
        connStore.applyTokenToClient();
        GitHubClient gh = new GitHubClient();
        try {
            ClaudePackageInstaller installer = new ClaudePackageInstaller();
            final ClaudePackageInstaller.InstallReport rep = installer.inspectGitHub(gh, t, null);
            if (rep.isMarketplace) {
                return "📚 \"" + rep.marketplaceName + "\" is a Claude plugin marketplace with " + rep.marketplaceEntries.size() + " plugins.\n\n"
                        + "Open Plugins → Marketplace (or tap below via /plugin open) to install individual plugins with one tap, or use:\n"
                        + "• /plugin install <owner/repo> for a plugin repo directly.\n"
                        + "Sample plugins in this marketplace: " + sampleMarketNames(rep.marketplaceEntries, 12);
            }
            MapEnvResult mer = applyEnvNonInteractive(rep);
            installer.finalizeInstall(rep, mer.vals, connStore.getAllEnvSecrets(), store, mcpBridge);
            String summary = rep.summaryText();
            if (!mer.missing.isEmpty()) {
                summary += "\n\n⚠ Missing API token env vars for full MCP auth: " + android.text.TextUtils.join(", ", mer.missing)
                        + "\nAdd them in Plugins → Connectors → Plugin API Tokens (or /plugin open → install again to get the prompt).";
            }
            if (!quietPromptNote) {
                summary += "\n\nRun a skill: /skill <name> <args>  ·  Command: /<name> <args>\nSee all: /plugin list or tap Plugins in the top bar.";
            }
            return summary;
        } catch (Exception e) {
            return "Install failed from " + t + ":\n" + (e.getMessage() == null ? e.toString() : e.getMessage())
                    + "\n\nTips:\n• Check the repo/folder URL is public (or add your GitHub token in Plugins → Connectors).\n"
                    + "• Install a specific skill folder with .../tree/main/skills/<name> to avoid rate limits.\n"
                    + "• You can also tap Plugins → Import .zip / .skill or Import .md on your device.";
        }
    }

    private static String sampleMarketNames(List<ClaudePackageInstaller.MarketplaceEntry> list, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size() && i < n; i++) {
            if (i > 0) sb.append(", ");
            sb.append(list.get(i).name);
        }
        if (list.size() > n) sb.append(", …");
        return sb.toString();
    }

    private static class MapEnvResult {
        Map<String, String> vals = new java.util.HashMap<String, String>();
        List<String> missing = new ArrayList<String>();
    }

    private MapEnvResult applyEnvNonInteractive(ClaudePackageInstaller.InstallReport rep) {
        MapEnvResult r = new MapEnvResult();
        String ghTok = connStore.getGitHubToken();
        if (!ghTok.isEmpty()) {
            r.vals.put("GITHUB_TOKEN", ghTok);
            r.vals.put("GITHUB_PERSONAL_ACCESS_TOKEN", ghTok);
        }
        for (String v : rep.unresolvedVars) {
            String saved = connStore.getEnvSecret(v);
            if (saved != null && !saved.isEmpty()) r.vals.put(v, saved);
            else if (!r.vals.containsKey(v)) r.missing.add(v);
        }
        return r;
    }

    private String missingSkillText(String name, String type) {
        StringBuilder sb = new StringBuilder("No installed " + type + " named \"" + name + "\"");
        List<SkillItem> all = store.listAll();
        String nl = name.toLowerCase(Locale.US);
        List<String> close = new ArrayList<String>();
        for (SkillItem s : all) {
            if (s.name.toLowerCase(Locale.US).contains(nl) || nl.contains(s.name.toLowerCase(Locale.US))) {
                close.add(s.name + " (" + s.typeLabel() + ")");
            }
        }
        if (!close.isEmpty()) {
            sb.append(". Did you mean:\n• ").append(android.text.TextUtils.join("\n• ", close.subList(0, Math.min(8, close.size()))));
        } else {
            sb.append(".");
        }
        sb.append("\n\nType /skills to see everything installed, or /plugin install <github-url> to install more.");
        return sb.toString();
    }

    /**
     * Execute a plugin slash command synchronously.
     * Network / shell / MCP execution happens inline — call from a background thread in MainActivity.
     * `opener` may be null (Terminal): when null, `open` commands return list/help text instead.
     */
    public String runSlashSync(String text, LocalModelEngine engine, Opener opener) {
        String h = headOf(text);
        String rest = restOf(text);

        if (h.equals("plugins") || h.equals("plugin")) {
            String rl = rest.toLowerCase(Locale.US);
            if (rest.isEmpty() || rl.equals("open") || rl.equals("ui") || rl.equals("settings")) {
                if (opener != null) {
                    opener.openPlugins(null, null, null);
                    return "Opened Plugins & Connectors. Install from GitHub, browse Marketplaces (300+ plugins), or manage Connectors.";
                }
                return listInstalledText("");
            }
            if (rl.equals("list") || rl.equals("ls")) return listInstalledText("");
            if (rl.startsWith("list ") || rl.startsWith("ls ")) return listInstalledText(rest.substring(rest.indexOf(' ') + 1));
            if (rl.equals("help")) return pluginHelpText(opener == null);
            if (rl.equals("connectors") || rl.equals("connector")) {
                if (opener != null) {
                    opener.openPlugins("connectors", null, null);
                    return "Opened Connectors tab (GitHub token, built-in & custom REST connectors, MCP presets, API secrets).";
                }
                return connectorsListText();
            }
            if (rl.startsWith("install ") || rl.startsWith("add ")) {
                String target = rest.substring(rest.indexOf(' ') + 1).trim();
                // Support "marketplace <url>" phrasing
                if (target.toLowerCase(Locale.US).startsWith("marketplace ")) target = target.substring(12).trim();
                return installFromUrlSync(target, false);
            }
            if (rl.equals("marketplace") || rl.equals("market") || rl.startsWith("marketplace ") || rl.startsWith("market ")) {
                String url = rest.contains(" ") ? rest.substring(rest.indexOf(' ') + 1).trim() : "";
                if (url.isEmpty()) url = "anthropics/claude-plugins-official";
                if (opener != null) {
                    opener.openPlugins("marketplace", null, url);
                    return "📚 Opening Marketplace browser and loading " + url + "…";
                }
                return installFromUrlSync(url, true);
            }
            if (rl.startsWith("train ")) {
                String q = rest.substring(6).trim();
                SkillItem it = store.findByName(q);
                if (it == null) return missingSkillText(q, "skill");
                int n = store.trainOnSkill(engine, it, it.trainedToModel);
                return n == -1 ? ("🧠 " + engine.getModelName() + " is already trained on \"" + it.name + "\". Use the Train model again button in Plugins to retrain from updated text.")
                        : ("🧠 Trained " + engine.getModelName() + " on \"" + it.name + "\" with " + n + " Q&A pairs + corpus text. Ask your model about " + it.name + "!");
            }
            if (rl.startsWith("enable ") || rl.startsWith("disable ") || rl.startsWith("auto ") || rl.startsWith("remove ") || rl.startsWith("uninstall ")) {
                String verb = rl.substring(0, rl.indexOf(' '));
                String q = rest.substring(verb.length() + 1).trim();
                SkillItem it = findExact(q);
                if (it == null) it = store.findByName(q);
                if (it == null) return missingSkillText(q, "item");
                if (verb.equals("enable")) { it.enabled = true; store.put(it); return "✅ Enabled " + it.typeLabel() + " \"" + it.name + "\"."; }
                if (verb.equals("disable")) { it.enabled = false; store.put(it); return "⏸ Disabled \"" + it.name + "\" (it stays installed; run explicitly any time)."; }
                if (verb.equals("auto")) { it.autoTrigger = !it.autoTrigger; store.put(it); return "🧩 Auto-apply for \"" + it.name + "\" is now " + (it.autoTrigger ? "ON" : "OFF") + "."; }
                store.remove(it.id);
                return "🗑 Uninstalled " + it.typeLabel() + " \"" + it.name + "\". Memories already taught to your model are kept (use /forget to remove those).";
            }
            return pluginHelpText(opener == null);
        }

        if (h.equals("skills")) {
            if (rest.equalsIgnoreCase("open") || rest.equalsIgnoreCase("ui")) {
                if (opener != null) { opener.openPlugins(null, null, null); return "Opened Skills & Plugins."; }
            }
            return listInstalledText(rest);
        }

        if (h.equals("skill")) {
            if (rest.isEmpty() || rest.equalsIgnoreCase("list")) return listSkillsOnlyText();
            String r = rest;
            if (r.toLowerCase(Locale.US).startsWith("run ")) r = r.substring(4).trim();
            String name = r;
            String args = "";
            int sp = r.indexOf(' ');
            if (sp > 0) { name = r.substring(0, sp); args = r.substring(sp + 1).trim(); }
            SkillItem it = findExact(name);
            if (it == null) it = store.findByName(name);
            if (it == null) return missingSkillText(name, "skill or command");
            return skillRunner.runSync(it, args, engine, true);
        }

        if (h.equals("agent")) {
            if (rest.isEmpty() || rest.equalsIgnoreCase("list")) {
                StringBuilder sb = new StringBuilder("🤖 Installed Agents:\n");
                int c = 0;
                for (SkillItem s : store.listAll()) {
                    if (!"agent".equals(s.type)) continue;
                    c++;
                    sb.append("• ").append(s.name).append(s.description.isEmpty() ? "" : (" — " + s.description)).append("\n");
                }
                if (c == 0) return "No agents installed yet. Agents come from agents/*.md inside Claude plugin repos, or marketplace plugins.\nRun with /agent <name> <task>.";
                sb.append("\nRun one with /agent <name> <task>.");
                return sb.toString();
            }
            String name = rest, args = "";
            int sp = rest.indexOf(' ');
            if (sp > 0) { name = rest.substring(0, sp); args = rest.substring(sp + 1).trim(); }
            SkillItem it = findExact(name);
            if (it == null) it = store.findByName(name);
            if (it == null) return missingSkillText(name, "agent");
            return skillRunner.runSync(it, args, engine, true);
        }

        if (h.equals("github") || h.equals("gh")) {
            connStore.applyTokenToClient();
            String out = connRunner.runGitHub(rest);
            // Refresh cached login in background-friendly way when whoami ran
            return out;
        }

        if (h.equals("connector") || h.equals("connectors")) {
            String rl = rest.toLowerCase(Locale.US);
            if (rest.isEmpty() || rl.equals("list")) return connectorsListText();
            String sub = rest;
            if (rl.startsWith("run ")) sub = rest.substring(4).trim();
            String name = sub, input = "";
            int sp = sub.indexOf(' ');
            if (sp > 0) { name = sub.substring(0, sp); input = sub.substring(sp + 1).trim(); }
            CustomConnector c = connStore.getCustom(name);
            if (c == null) {
                for (CustomConnector cc : connStore.listCustom()) {
                    if (cc.name.toLowerCase(Locale.US).contains(name.toLowerCase(Locale.US))) { c = cc; break; }
                }
            }
            if (c == null) return "No connector named \"" + name + "\".\n\n" + connectorsListText();
            if (!c.enabled) return "Connector \"" + c.name + "\" is disabled. Enable it in Plugins → Connectors.";
            return connRunner.runCustom(c, input);
        }

        // Direct /<installedName> [args] (skills and commands)
        if (!RESERVED.contains(h)) {
            SkillItem it = findExact(h);
            if (it != null) return skillRunner.runSync(it, rest, engine, true);
        }
        return "Unknown command /" + h + ". Type /help for commands, or /plugin list for installed plugins & skills.";
    }

    private String listSkillsOnlyText() {
        StringBuilder sb = new StringBuilder("🧩 Installed Skills (" + store.countByType("skill") + "):\n");
        int n = 0;
        for (SkillItem s : store.listAll()) {
            if (!"skill".equals(s.type)) continue;
            n++;
            sb.append("• /skill ").append(s.name).append(s.enabled ? "" : " (disabled)").append("\n");
            if (n >= 60) { sb.append("… (open Plugins to search all)\n"); break; }
        }
        if (n == 0) sb.append("None yet! Install from anthropics/skills:\n/plugin install anthropics/skills\nOr tap Plugins → Install anthropics/skills.");
        else sb.append("\nCommands can be run as /<commandName> <args> too. Full list: /plugin list");
        return sb.toString();
    }

    public String connectorsListText() {
        StringBuilder sb = new StringBuilder("🔌 Connectors\n\nGitHub: ")
                .append(connStore.getGitHubToken().isEmpty() ? "public read-only mode (add token in Plugins → Connectors for private repos, issues, PRs, files)" : ("token saved" + (connStore.getGitHubLogin().isEmpty() ? "" : " (@" + connStore.getGitHubLogin() + ")")))
                .append("\nUse: /github repos, /github issues owner/repo, /github read owner/repo README.md, or @github <request>\n\nREST Connectors:\n");
        for (CustomConnector c : connStore.listCustom()) {
            sb.append(c.enabled ? "• " : "⏸ ").append(c.name).append("  →  /connector run \"").append(c.name.replace("\"", "")).append("\" <input>\n");
            if (!c.description.isEmpty()) sb.append("   ").append(c.description).append("\n");
        }
        sb.append("\nOpen Plugins → Connectors to add custom REST APIs or one-tap MCP presets (DeepWiki, Context7, GitHub MCP).");
        return sb.toString();
    }

    /**
     * Handles natural (non-slash) plugin-related messages:
     *   - "@github ..." natural GitHub requests
     *   - Conservative auto-trigger skills (explicitInvocation=false so shell never auto-executes)
     * Returns null when nothing matched (caller continues normal chat flow).
     * Must be called on a background thread!
     */
    public String tryNaturalChatSync(String text, LocalModelEngine engine, boolean autoSkillsEnabled) {
        if (text == null || text.trim().isEmpty()) return null;
        String t = text.trim();
        String tl = t.toLowerCase(Locale.US);

        if (tl.startsWith("@github")) {
            connStore.applyTokenToClient();
            String sub = t.length() > 7 ? t.substring(7).trim() : "";
            if (sub.isEmpty()) return connRunner.githubHelp();
            String out = connRunner.runGitHub(sub);
            // If user wrote natural phrasing that runGitHub didn't know, try natural parser
            if (out.startsWith("Unrecognized GitHub command")) {
                String nat = connRunner.tryNaturalGitHub(t);
                if (nat != null) return nat;
            }
            return out;
        }

        if (autoSkillsEnabled) {
            SkillItem auto = store.findAutoTrigger(t);
            if (auto != null) {
                String res = skillRunner.runSync(auto, t, engine, false);
                return "🧩 Auto-applied skill: " + auto.name + "  (matched your message; disable Auto-apply per skill or globally in Plugins)\n\n" + res;
            }
        }
        return null;
    }
}
