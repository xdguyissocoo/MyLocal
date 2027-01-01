package com.mylocal.plugins;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.*;

public class SkillItem {
    public String id = "";
    public String name = "";
    public String type = "skill"; // "skill", "command", "agent"
    public String description = "";
    public String argumentHint = "";
    public String body = "";
    public String source = "";      // e.g. "anthropics/skills"
    public String sourceUrl = "";   // original URL to reinstall/update
    public String pluginName = "";  // parent plugin name if part of a plugin, else ""
    public boolean enabled = true;
    public boolean autoTrigger = false;
    public boolean trainedToModel = false;
    public long createdAt = System.currentTimeMillis();
    public long updatedAt = System.currentTimeMillis();
    public int fileCount = 0;
    public List<String> mcpServerIds = new ArrayList<String>();
    public List<String> namedArgs = new ArrayList<String>();

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("type", type);
            o.put("description", description);
            o.put("argumentHint", argumentHint);
            o.put("body", body);
            o.put("source", source);
            o.put("sourceUrl", sourceUrl);
            o.put("pluginName", pluginName);
            o.put("enabled", enabled);
            o.put("autoTrigger", autoTrigger);
            o.put("trainedToModel", trainedToModel);
            o.put("createdAt", createdAt);
            o.put("updatedAt", updatedAt);
            o.put("fileCount", fileCount);
            o.put("mcpServerIds", new JSONArray(mcpServerIds));
            o.put("namedArgs", new JSONArray(namedArgs));
        } catch (Exception ignored) {}
        return o;
    }

    public static SkillItem fromJson(JSONObject o) {
        SkillItem s = new SkillItem();
        s.id = o.optString("id", "");
        s.name = o.optString("name", "");
        s.type = o.optString("type", "skill");
        s.description = o.optString("description", "");
        s.argumentHint = o.optString("argumentHint", "");
        s.body = o.optString("body", "");
        s.source = o.optString("source", "");
        s.sourceUrl = o.optString("sourceUrl", "");
        s.pluginName = o.optString("pluginName", "");
        s.enabled = o.optBoolean("enabled", true);
        s.autoTrigger = o.optBoolean("autoTrigger", false);
        s.trainedToModel = o.optBoolean("trainedToModel", false);
        s.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        s.updatedAt = o.optLong("updatedAt", s.createdAt);
        s.fileCount = o.optInt("fileCount", 0);
        JSONArray ma = o.optJSONArray("mcpServerIds");
        if (ma != null) for (int i = 0; i < ma.length(); i++) s.mcpServerIds.add(ma.optString(i));
        JSONArray na = o.optJSONArray("namedArgs");
        if (na != null) for (int i = 0; i < na.length(); i++) s.namedArgs.add(na.optString(i));
        return s;
    }

    public static String slug(String s) {
        if (s == null) return "";
        String out = s.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return out.length() > 64 ? out.substring(0, 64) : out;
    }

    public String typeLabel() {
        if ("command".equals(type)) return "Command";
        if ("agent".equals(type)) return "Agent";
        return "Skill";
    }

    public static List<String> tokenizeArgs(String args) {
        List<String> out = new ArrayList<String>();
        if (args == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean inS = false, inD = false, started = false;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == '\'' && !inD) { inS = !inS; started = true; }
            else if (c == '"' && !inS) { inD = !inD; started = true; }
            else if (Character.isWhitespace(c) && !inS && !inD) {
                if (started || cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); started = false; }
            } else { cur.append(c); started = true; }
        }
        if (started || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /** Substitute Claude placeholders: $ARGUMENTS, ${ARGUMENTS}, $1..$9, ${1}, and named $arg from frontmatter. */
    public String expandArguments(String args) {
        String raw = args == null ? "" : args;
        String b = body == null ? "" : body;
        List<String> toks = tokenizeArgs(raw);

        boolean hadArgsPlaceholder = b.contains("$ARGUMENTS") || b.contains("${ARGUMENTS}");
        b = b.replace("${ARGUMENTS}", raw).replace("$ARGUMENTS", raw);

        // Named args (positional by order in arguments list or <name> tokens in argument-hint)
        for (int i = 0; i < namedArgs.size() && i < 20; i++) {
            String key = namedArgs.get(i).replaceAll("[^A-Za-z0-9_]", "");
            if (key.isEmpty() || key.matches("\\d+")) continue;
            String val = i < toks.size() ? toks.get(i) : "";
            b = replaceTokenLiteral(b, "${" + key + "}", val, false);
            b = replaceTokenLiteral(b, "$" + key, val, true);
        }

        boolean hadPos = false;
        for (int i = 9; i >= 1; i--) {
            String ph1 = "${" + i + "}", ph2 = "$" + i;
            if (b.contains(ph1) || b.contains(ph2)) hadPos = true;
            String val = (i - 1) < toks.size() ? toks.get(i - 1) : "";
            b = replaceTokenLiteral(b, ph1, val, false);
            b = replaceTokenLiteral(b, ph2, val, true);
        }

        if (!hadArgsPlaceholder && !hadPos && !raw.trim().isEmpty()) {
            b = b + "\n\nUser arguments / request:\n" + raw.trim();
        }
        return b;
    }

    private static String replaceTokenLiteral(String text, String token, String replacement, boolean boundaryCheck) {
        if (token.startsWith("${")) {
            return text.replace(token, replacement); // braced form is exact and self-delimiting
        }
        if (!text.contains(token)) return text;
        String pattern = java.util.regex.Pattern.quote(token) + (boundaryCheck ? "(?![A-Za-z0-9_])" : "");
        return java.util.regex.Pattern.compile(pattern).matcher(text)
                .replaceAll(java.util.regex.Matcher.quoteReplacement(replacement == null ? "" : replacement));
    }

    private static final Set<String> AUTO_STOP = new HashSet<String>(Arrays.asList(
            "this", "that", "with", "from", "your", "have", "will", "when", "what", "want", "need", "make",
            "create", "write", "using", "use", "used", "into", "files", "file", "user", "should", "would",
            "could", "them", "they", "their", "there", "then", "also", "like", "such", "each", "more", "some",
            "skill", "command", "agent", "about", "helps", "help", "work", "works", "anything", "things"
    ));

    /**
     * Conservative auto-trigger score in [0, 1] for matching a user message to this skill.
     * Name words count strongest; distinctive description keywords add supporting signal.
     */
    public double autoTriggerScore(String userInput) {
        if (!enabled || !autoTrigger || userInput == null) return 0;
        String in = " " + userInput.toLowerCase(Locale.US).replaceAll("[^a-z0-9+#.\\s]", " ").replaceAll("\\s+", " ").trim() + " ";
        if (in.trim().length() < 3) return 0;

        String cleanName = name.toLowerCase(Locale.US).replace('-', ' ').replace('_', ' ').trim();
        double score = 0;

        // Exact multi-word name phrase match
        if (cleanName.length() >= 4 && in.contains(" " + cleanName + " ")) {
            score = 0.85;
        } else {
            String[] nameParts = cleanName.split("\\s+");
            int hit = 0, total = 0;
            for (String p : nameParts) {
                if (p.length() < 3 || AUTO_STOP.contains(p)) continue;
                total++;
                if (in.contains(" " + p + " ")) hit++;
            }
            if (total > 0 && hit == total) score = 0.8;
            else if (total > 0 && hit >= 2) score = 0.55;
        }

        // Distinctive keywords from description (longer words that are specific to this skill's domain)
        Set<String> descKw = new TreeSet<String>();
        for (String w : description.toLowerCase(Locale.US).split("[^a-z0-9]+")) {
            if (w.length() >= 5 && !AUTO_STOP.contains(w) && !w.equals("whenever")) descKw.add(w);
        }
        int descHits = 0;
        for (String kw : descKw) {
            if (in.contains(" " + kw + " ") || (kw.length() >= 6 && in.contains(kw))) descHits++;
        }
        if (score >= 0.5) {
            score = Math.min(0.95, score + Math.min(0.1, descHits * 0.02));
        } else if (descHits >= 3) {
            score = Math.min(0.72, 0.5 + 0.05 * (descHits - 2));
        }

        // Never auto-fire on very short messages unless exact name match
        if (in.trim().length() < 8 && score < 0.8) return 0;
        return score;
    }
}
