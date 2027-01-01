package com.mylocal.plugins;

import java.util.*;

/**
 * Minimal, dependency-free YAML frontmatter parser for Claude SKILL.md, commands/*.md, agents/*.md.
 * Supports key: value, quoted strings, block scalars (| and > with +/- chomping), inline lists [a, b],
 * dash lists (- item), and colons inside values (splits on the first colon only).
 */
public class YamlFrontmatter {
    public static class Result {
        public Map<String, Object> data = new LinkedHashMap<String, Object>();
        public String body = "";
    }

    public static Result parse(String text) {
        Result r = new Result();
        if (text == null) return r;
        String s = text;
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        String[] lines = s.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);

        int first = 0;
        while (first < lines.length && lines[first].trim().isEmpty()) first++;
        if (first >= lines.length || !lines[first].trim().equals("---")) {
            r.body = s.trim();
            return r;
        }

        int close = -1;
        for (int i = first + 1; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.equals("---") || t.equals("...")) { close = i; break; }
        }
        if (close < 0) {
            r.body = s.trim();
            return r;
        }

        int i = first + 1;
        while (i < close) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) { i++; continue; }
            int indent = leadingSpaces(line);
            if (indent > 0) { i++; continue; } // stray indented line outside a block

            int colon = indexOfKeyColon(line);
            if (colon <= 0) { i++; continue; }
            String key = line.substring(0, colon).trim();
            if ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'"))) {
                if (key.length() >= 2) key = key.substring(1, key.length() - 1);
            }
            String val = line.substring(colon + 1).trim();
            i++;

            if (val.startsWith("|") || val.startsWith(">")) {
                char style = val.charAt(0);
                boolean stripTrailing = val.indexOf('-') >= 0;
                List<String> blockLines = new ArrayList<String>();
                int blockIndent = -1;
                while (i < close) {
                    String bl = lines[i];
                    if (bl.trim().isEmpty()) {
                        blockLines.add("");
                        i++;
                        continue;
                    }
                    int bi = leadingSpaces(bl);
                    if (bi <= indent) break;
                    if (blockIndent < 0) blockIndent = bi;
                    int cut = Math.min(blockIndent, bl.length());
                    blockLines.add(bl.substring(cut));
                    i++;
                }
                // Remove trailing blank lines for clean chomping
                while (!blockLines.isEmpty() && blockLines.get(blockLines.size() - 1).isEmpty()) {
                    blockLines.remove(blockLines.size() - 1);
                }
                String joined;
                if (style == '|') {
                    StringBuilder sb = new StringBuilder();
                    for (int k = 0; k < blockLines.size(); k++) {
                        if (k > 0) sb.append('\n');
                        sb.append(blockLines.get(k));
                    }
                    joined = sb.toString();
                } else {
                    StringBuilder sb = new StringBuilder();
                    boolean prevBlank = true;
                    for (int k = 0; k < blockLines.size(); k++) {
                        String l = blockLines.get(k);
                        if (l.isEmpty()) { sb.append("\n\n"); prevBlank = true; }
                        else {
                            if (!prevBlank) sb.append(' ');
                            sb.append(l.trim());
                            prevBlank = false;
                        }
                    }
                    joined = sb.toString().replaceAll("\n{3,}", "\n\n").trim();
                }
                if (!stripTrailing) joined = joined + "\n";
                r.data.put(key, joined.trim());
            } else if (val.isEmpty()) {
                // Look ahead for dash list items
                List<String> items = new ArrayList<String>();
                int j = i;
                while (j < close) {
                    String nl = lines[j];
                    String nt = nl.trim();
                    if (nt.isEmpty()) { j++; continue; }
                    if (leadingSpaces(nl) > indent && nt.startsWith("-")) {
                        items.add(unquote(nt.substring(1).trim()));
                        j++;
                    } else break;
                }
                if (!items.isEmpty()) {
                    r.data.put(key, items);
                    i = j;
                } else {
                    r.data.put(key, "");
                }
            } else if (val.startsWith("[") && val.endsWith("]")) {
                r.data.put(key, parseInlineList(val.substring(1, val.length() - 1)));
            } else {
                r.data.put(key, unquote(val));
            }
        }

        StringBuilder bodySb = new StringBuilder();
        for (int k = close + 1; k < lines.length; k++) {
            if (k > close + 1) bodySb.append('\n');
            bodySb.append(lines[k]);
        }
        r.body = bodySb.toString().trim();
        return r;
    }

    private static int leadingSpaces(String s) {
        int n = 0;
        while (n < s.length() && s.charAt(n) == ' ') n++;
        return n;
    }

    private static int indexOfKeyColon(String line) {
        boolean inS = false, inD = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inD) inS = !inS;
            else if (c == '"' && !inS && (i == 0 || line.charAt(i - 1) != '\\')) inD = !inD;
            else if (c == ':' && !inS && !inD) {
                if (i + 1 >= line.length() || line.charAt(i + 1) == ' ' || line.charAt(i + 1) == '\t') return i;
            }
        }
        return -1;
    }

    private static String unquote(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            String inner = s.substring(1, s.length() - 1);
            return inner.replace("\\\"", "\"").replace("\\n", "\n").replace("\\\\", "\\");
        }
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
            return s.substring(1, s.length() - 1).replace("''", "'");
        }
        // Strip trailing inline YAML comment (space before #)
        for (int i = 1; i < s.length() - 1; i++) {
            if (s.charAt(i) == '#' && Character.isWhitespace(s.charAt(i - 1))) {
                s = s.substring(0, i).trim();
                break;
            }
        }
        return s;
    }

    private static List<String> parseInlineList(String inner) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean inS = false, inD = false;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '\'' && !inD) { inS = !inS; cur.append(c); }
            else if (c == '"' && !inS) { inD = !inD; cur.append(c); }
            else if (c == ',' && !inS && !inD) {
                String t = unquote(cur.toString());
                if (!t.isEmpty()) out.add(t);
                cur.setLength(0);
            } else cur.append(c);
        }
        String last = unquote(cur.toString());
        if (!last.isEmpty()) out.add(last);
        return out;
    }

    public static String getString(Map<String, Object> data, String key) {
        if (data == null) return "";
        Object o = data.get(key);
        if (o == null) return "";
        if (o instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object item : (List<?>) o) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(String.valueOf(item));
            }
            return sb.toString();
        }
        return String.valueOf(o).trim();
    }

    public static List<String> getStringList(Map<String, Object> data, String key) {
        List<String> out = new ArrayList<String>();
        if (data == null) return out;
        Object o = data.get(key);
        if (o instanceof List) {
            for (Object item : (List<?>) o) out.add(String.valueOf(item));
        } else if (o instanceof String) {
            String s = (String) o;
            for (String part : s.split(",")) {
                String t = part.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }
}
