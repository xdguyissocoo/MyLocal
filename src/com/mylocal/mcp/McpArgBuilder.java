package com.mylocal.mcp;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** Builds tool arguments from JSON, key=value text, or plain natural language. Pure Java. */
public class McpArgBuilder {
    public static class ToolMatch {
        public McpModels.ToolInfo tool;
        public double score;
        public String reason;
        public ToolMatch(McpModels.ToolInfo t, double s, String r) { this.tool = t; this.score = s; this.reason = r; }
    }

    private static final Set<String> GENERIC_NAME_WORDS = new HashSet<String>(Arrays.asList(
        "get", "fetch", "a", "an", "the", "tool", "for", "of", "by", "from", "mcp", "api", "my", "with"
    ));

    public static List<String> splitToolNameWords(String toolName) {
        String s = toolName.replaceAll("([a-z])([A-Z])", "$1 $2").replace('_', ' ').replace('-', ' ').toLowerCase(Locale.US);
        List<String> out = new ArrayList<String>();
        for (String w : s.split("\\s+")) if (w.length() > 0) out.add(w);
        return out;
    }

    public static String humanizeToolName(String toolName) {
        List<String> words = new ArrayList<String>(splitToolNameWords(toolName));
        while (words.size() > 1 && GENERIC_NAME_WORDS.contains(words.get(0))) words.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String w : words) { if (sb.length() > 0) sb.append(' '); sb.append(w); }
        return sb.toString();
    }

    private static boolean hasWord(String text, String word) {
        return text.matches("(?s).*\\b" + java.util.regex.Pattern.quote(word) + "\\b.*");
    }

    /** Match user chat text against known MCP tools. */
    public static ToolMatch findBestToolMatch(String input, List<McpModels.ToolInfo> tools) {
        if (input == null || tools == null || tools.isEmpty()) return null;
        String in = input.toLowerCase(Locale.US).trim();
        if (in.startsWith("/")) return null;

        ToolMatch best = null;
        for (McpModels.ToolInfo t : tools) {
            if (t.name == null) continue;
            String tn = t.name.toLowerCase(Locale.US);
            String human = humanizeToolName(tn);
            List<String> words = splitToolNameWords(tn);
            List<String> distinctive = new ArrayList<String>();
            for (String w : words) {
                if (!GENERIC_NAME_WORDS.contains(w) && w.length() >= 2) distinctive.add(w);
            }

            double score = 0;
            String reason = "";

            // 1. Explicit mentions of exact tool name
            if (hasWord(in, tn) || in.contains("use " + tn) || in.contains("call " + tn)) {
                score = 12 + tn.length() * 0.05;
                reason = "tool name mentioned";
            } else if (hasWord(in, tn.replace('_', ' ').trim())) {
                score = 10;
                reason = "tool name mentioned";
            } else if (human.length() >= 4 && !human.equals("text") && !human.equals("data") && !human.equals("file") && !human.equals("info")) {
                if (hasWord(in, human)) {
                    score = 6.5;
                    reason = "topic matches " + human;
                } else if (distinctive.size() >= 2) {
                    // All distinctive parts present separately (e.g. web + search)
                    boolean all = true;
                    int matched = 0;
                    for (String d : distinctive) {
                        if (hasWord(in, d)) matched++; else all = false;
                    }
                    if (all && matched >= 2) {
                        score = 4.8;
                        reason = "matches " + human;
                    }
                }
            }

            // Also allow distinctive single keywords like "weather" or "bitcoin" when tool is query-like
            if (score == 0 && distinctive.size() == 1) {
                String d = distinctive.get(0);
                if (d.length() >= 5 && hasWord(in, d) && t.isReadOnlyOrSafe()) {
                    // Make sure input has more than just the bare keyword
                    String extra = in.replaceAll("(?s).*\\b" + java.util.regex.Pattern.quote(d) + "\\b", "").trim();
                    if (extra.replaceAll("[^a-z0-9]", "").length() >= 2) {
                        score = 4.2;
                        reason = "keyword \"" + d + "\"";
                    }
                }
            }

            if (score > 0) {
                boolean exactNameMentioned = hasWord(in, tn);
                // Safety gate: destructive tools only on exact tool-name mention; non-read-only tools require explicit name mention (no loose keyword triggers)
                if (t.annotations != null && t.annotations.optBoolean("destructiveHint", false) && !exactNameMentioned) score = 0;
                else if (!t.isReadOnlyOrSafe() && score < 8) score = 0;
                if (score > 0 && !canAutoFillRequired(t, input)) score = 0;
                if (score > 0 && (best == null || score > best.score)) {
                    best = new ToolMatch(t, score, reason);
                }
            }
        }
        // Conservative threshold so ordinary chat isn't hijacked
        return (best != null && best.score >= 4.2) ? best : null;
    }

    public static boolean canAutoFillRequired(McpModels.ToolInfo tool, String userText) {
        JSONObject props = tool.properties();
        List<String> req = tool.requiredParams();
        if (req.isEmpty()) return true;
        // Try building args from natural text and verify every required param is present
        JSONObject args = buildFromNatural(tool, userText, true);
        for (String r : req) {
            if (args.isNull(r)) return false;
            Object v = args.opt(r);
            if (v instanceof String && ((String) v).replaceAll("[^A-Za-z0-9]", "").isEmpty()) return false;
        }
        return true;
    }

    public static JSONObject buildFromNatural(McpModels.ToolInfo tool, String userText, boolean cleanTriggerWords) {
        JSONObject schema = tool.inputSchema;
        String input = userText == null ? "" : userText.trim();
        String cleaned = cleanTriggerWords ? stripTriggerPhrases(input, tool.name) : input;
        JSONObject out = new JSONObject();
        JSONObject props = schema == null ? null : schema.optJSONObject("properties");
        List<String> req = tool.requiredParams();
        try {
            if (cleaned.trim().startsWith("{") || cleaned.contains("=")) {
                out = buildArgs(schema, cleaned);
            } else {
                // Natural language: fill string params with extracted clean remainder
                List<String> fillOrder = new ArrayList<String>(req);
                if (props != null) {
                    java.util.Iterator<String> it = props.keys();
                    while (it.hasNext()) { String k = it.next(); if (!fillOrder.contains(k)) fillOrder.add(k); }
                }
                String cleanQ = extractParamValue(input, req.isEmpty() ? "" : req.get(0), cleaned);
                if (cleanQ.isEmpty() && !cleanTriggerWords) cleanQ = cleanQueryRemainder(input);
                for (String k : fillOrder) {
                    JSONObject p = props != null ? props.optJSONObject(k) : null;
                    String type = p != null ? p.optString("type", "string") : "string";
                    boolean isReq = req.contains(k);
                    if ("string".equals(type) || "any".equals(type) || type.isEmpty()) {
                        if (isReq || (!cleanQ.isEmpty() && req.isEmpty() && fillOrder.indexOf(k) == 0)) {
                            String val = cleanQueryRemainder(cleaned);
                            if (pnLooksLikeLocation(k)) val = extractParamValue(input, k, cleaned);
                            if (val.isEmpty() && !cleanTriggerWords) val = cleanQueryRemainder(input);
                            if (!val.isEmpty() && !isJustPunctuation(val)) out.put(k, val);
                            break; // fill primary string field from natural text
                        }
                    }
                }
                if (out.length() == 0) out = buildArgs(schema, cleaned);
            }
            // Apply defaults
            if (props != null) {
                java.util.Iterator<String> it = props.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (!out.has(k)) {
                        JSONObject p = props.optJSONObject(k);
                        if (p != null && p.has("default")) out.put(k, p.opt("default"));
                    }
                }
            }
        } catch (Exception ignored) {}

        // If cleaning removed useful context, verify required string fields have a fallback
        for (String r : req) {
            if (out.isNull(r) && props != null) {
                JSONObject p = props.optJSONObject(r);
                String type = p != null ? p.optString("type", "string") : "string";
                if ("string".equals(type)) {
                    String val = cleanQueryRemainder(cleaned);
                    if (!val.isEmpty()) putCoerced(out, r, val, p);
                }
            }
        }
        return out;
    }

    private static String stripTriggerPhrases(String input, String toolName) {
        String out = input;
        String lower = out.toLowerCase(Locale.US);
        String tn = toolName.toLowerCase(Locale.US);
        String human = humanizeToolName(tn);

        String[] triggers = {"@" + tn, "please use " + tn, "use the tool " + tn, "use tool " + tn, "use " + tn, "call " + tn,
                "run " + tn, "please use " + human, "use the " + human + " tool", "use " + human, "call " + human,
                "using " + tn, "with " + tn, tn, human};
        for (String trig : triggers) {
            if (trig == null || trig.trim().isEmpty()) continue;
            int idx = lower.indexOf(trig);
            if (idx >= 0) {
                String before = out.substring(0, idx).trim();
                String after = out.substring(idx + trig.length()).trim();
                // If tool name was at start, use what follows
                if (before.replace("@", "").trim().isEmpty()) out = after;
                else out = before + " " + after;
                break;
            }
        }
        return cleanQueryRemainder(out);
    }

    private static boolean pnLooksLikeLocation(String k) {
        String pn = k == null ? "" : k.toLowerCase(Locale.US);
        return pn.contains("city") || pn.contains("location") || pn.contains("town") || pn.contains("place");
    }

    private static String cleanQueryRemainder(String s) {
        String out = s == null ? "" : s.trim().replaceAll("^[@\\s,:;\\-–—]+|[\\s]+$", "").trim();
        String l = out.toLowerCase(Locale.US);
        String[] lead = {"what is the ", "what is ", "what's the ", "what's ", "whats the ", "whats ", "how is the ", "how is ", "how's ", "hows ",
                "can you tell me ", "can you ", "could you ", "would you ", "please tell me ", "please ", "tell me ", "find out ", "give me ",
                "show me ", "get me ", "get ", "use ", "call ", "know "};
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String p : lead) {
                if (l.startsWith(p)) { out = out.substring(p.length()).trim(); l = out.toLowerCase(Locale.US); changed = true; }
            }
        }
        String[] prep = {"in ", "for ", "about ", "on "};
        for (String p : prep) {
            if (l.startsWith(p)) { out = out.substring(p.length()).trim(); break; }
        }
        return out.replaceAll("^[\\s,:;\\-]+|[\\s?.,!]+$", "").trim();
    }

    private static String extractParamValue(String input, String paramName, String cleanedInput) {
        String pn = paramName == null ? "" : paramName.toLowerCase(Locale.US);
        java.util.regex.Pattern locPat = java.util.regex.Pattern.compile(
            "(?:\\bin\\b|\\bfor\\b|\\bat\\b|\\bnear\\b)\\s+([A-Za-z][A-Za-z0-9'\\-]*(?:\\s+[A-Za-z0-9'\\-]+){0,3}?)(?=\\s+(?:today|tomorrow|tonight|now|currently|right now|this|please|morning|evening|afternoon)\\b|[?.,!]|$)",
            java.util.regex.Pattern.CASE_INSENSITIVE);
        if (pn.contains("city") || pn.contains("location") || pn.contains("town") || pn.contains("place") || pn.equals("q") || pn.contains("query") || pn.contains("search")) {
            java.util.regex.Matcher m = locPat.matcher(input == null ? "" : input);
            if (m.find()) { String c = m.group(1).trim(); if (!c.isEmpty()) return c; }
            if (cleanedInput != null && !cleanedInput.equals(input)) {
                m = locPat.matcher(cleanedInput);
                if (m.find()) { String c = m.group(1).trim(); if (!c.isEmpty()) return c; }
            }
        }
        String src = cleanedInput != null ? cleanedInput : (input == null ? "" : input);
        String fromClean = cleanQueryRemainder(src);
        if (!fromClean.isEmpty() && !isJustPunctuation(fromClean)) return fromClean;
        return "";
    }

    private static boolean isJustPunctuation(String s) {
        return s == null || s.replaceAll("[^A-Za-z0-9]", "").isEmpty();
    }

    /** Parse JSON, key=value pairs, or plain text into a JSONObject matching inputSchema. */
    public static JSONObject buildArgs(JSONObject schema, String rawInput) {
        JSONObject out = new JSONObject();
        try {
            String raw = rawInput == null ? "" : rawInput.trim();
            JSONObject props = schema == null ? null : schema.optJSONObject("properties");
            List<String> req = new ArrayList<String>();
            if (schema != null) {
                JSONArray r = schema.optJSONArray("required");
                if (r != null) for (int i = 0; i < r.length(); i++) req.add(r.optString(i));
            }

            if (raw.startsWith("{")) {
                JSONObject j = new JSONObject(raw);
                Iterator<String> it = j.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    Object v = j.opt(k);
                    out.put(k, v);
                }
            } else if (!raw.isEmpty()) {
                // Extract key=value / key: value pairs for known keys
                String remaining = raw;
                if (props != null) {
                    Iterator<String> it = props.keys();
                    List<String> keys = new ArrayList<String>();
                    while (it.hasNext()) keys.add(it.next());
                    // Longest keys first to avoid partial overlaps
                    Collections.sort(keys, new Comparator<String>() { public int compare(String a, String b) { return b.length() - a.length(); }});
                    for (String key : keys) {
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("(?:^|[\\s,])" + java.util.regex.Pattern.quote(key) + "\\s*[=:]\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s,]+))")
                                .matcher(remaining);
                        if (m.find()) {
                            String val = m.group(2) != null ? m.group(2) : (m.group(3) != null ? m.group(3) : m.group(4));
                            putCoerced(out, key, val, props.optJSONObject(key));
                            remaining = remaining.substring(0, m.start()) + " " + remaining.substring(m.end());
                        }
                    }
                }

                // If no props or remaining unfilled values, fill required/missing string props
                String leftover = remaining.replaceAll("\\s+", " ").trim();
                if (!leftover.isEmpty()) {
                    if (props == null || props.length() == 0) {
                        out.put("input", leftover);
                        out.put("query", leftover);
                    } else {
                        // Pick target property: first required unfilled string prop, else single unfilled string prop
                        List<String> candidates = new ArrayList<String>();
                        for (String r : req) if (!out.has(r)) candidates.add(r);
                        if (candidates.isEmpty()) {
                            Iterator<String> it = props.keys();
                            while (it.hasNext()) { String k = it.next(); if (!out.has(k)) candidates.add(k); }
                        }
                        if (!candidates.isEmpty()) {
                            String target = candidates.get(0);
                            JSONObject p = props.optJSONObject(target);
                            String type = p != null ? p.optString("type", "string") : "string";
                            if ("number".equals(type) || "integer".equals(type)) {
                                java.util.regex.Matcher nm = java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?").matcher(leftover);
                                List<String> nums = new ArrayList<String>();
                                while (nm.find()) nums.add(nm.group());
                                int ni = 0;
                                // Fill target then any remaining unfilled numeric required params in order
                                for (String cand : candidates) {
                                    JSONObject cp = props.optJSONObject(cand);
                                    String ct = cp != null ? cp.optString("type", "string") : "string";
                                    if (("number".equals(ct) || "integer".equals(ct)) && !out.has(cand) && ni < nums.size()) {
                                        putCoerced(out, cand, nums.get(ni), cp);
                                        ni++;
                                    }
                                }
                            } else if ("string".equals(type) || "any".equals(type) || type.isEmpty()) {
                                // For single-string tools strip leading prepositions; keep full leftover for rich queries
                                String val = leftover;
                                if (candidates.size() == 1) val = cleanQueryRemainder(leftover);
                                putCoerced(out, target, val.isEmpty() ? leftover : val, p);
                            }
                        }
                    }
                }
            }

            // Apply defaults from schema for missing keys that define defaults
            if (props != null) {
                Iterator<String> it = props.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (!out.has(k)) {
                        JSONObject p = props.optJSONObject(k);
                        if (p != null && p.has("default")) out.put(k, p.opt("default"));
                    }
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static void putCoerced(JSONObject out, String key, String val, JSONObject propSchema) {
        try {
            String type = propSchema != null ? propSchema.optString("type", "string") : "string";
            if (propSchema != null && propSchema.optJSONArray("enum") != null) {
                out.put(key, val);
                return;
            }
            if ("integer".equals(type)) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("-?\\d+").matcher(val);
                if (m.find()) out.put(key, Long.parseLong(m.group()));
                else out.put(key, val);
            } else if ("number".equals(type)) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?").matcher(val);
                if (m.find()) out.put(key, Double.parseDouble(m.group()));
                else out.put(key, val);
            } else if ("boolean".equals(type)) {
                String v = val.toLowerCase(Locale.US);
                out.put(key, v.equals("true") || v.equals("yes") || v.equals("1") || v.equals("on"));
            } else if ("array".equals(type)) {
                if (val.startsWith("[")) out.put(key, new JSONArray(val));
                else {
                    JSONArray arr = new JSONArray();
                    for (String s : val.split(",")) if (!s.trim().isEmpty()) arr.put(s.trim());
                    out.put(key, arr);
                }
            } else if ("object".equals(type)) {
                if (val.startsWith("{")) out.put(key, new JSONObject(val));
            } else {
                out.put(key, val);
            }
        } catch (Exception e) {
            try { out.put(key, val); } catch (Exception ignored) {}
        }
    }
}
