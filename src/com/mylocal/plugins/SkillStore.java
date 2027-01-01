package com.mylocal.plugins;

import android.content.Context;

import com.mylocal.ai.LocalModelEngine;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.util.*;

public class SkillStore {
    private static SkillStore instance;

    private final Context ctx;
    private final File baseDir;
    private final File filesRoot;
    private final File storeFile;
    private final Map<String, SkillItem> items = new LinkedHashMap<String, SkillItem>();
    private boolean loaded = false;

    public static synchronized SkillStore get(Context ctx) {
        if (instance == null) instance = new SkillStore(ctx.getApplicationContext());
        return instance;
    }

    public SkillStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.baseDir = new File(ctx.getFilesDir(), "plugins");
        this.filesRoot = new File(baseDir, "files");
        this.storeFile = new File(baseDir, "registry.json");
        baseDir.mkdirs();
        filesRoot.mkdirs();
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        items.clear();
        if (!storeFile.exists()) return;
        try {
            String raw = readFileText(storeFile);
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    SkillItem s = SkillItem.fromJson(o);
                    if (!s.id.isEmpty()) items.put(s.id, s);
                }
            }
        } catch (Exception e) {
            // Back up corrupt registry instead of wiping user data silently
            try { copyFile(storeFile, new File(baseDir, "registry.corrupt.bak")); } catch (Exception ignored) {}
        }
    }

    public synchronized void save() {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            JSONArray arr = new JSONArray();
            for (SkillItem s : items.values()) arr.put(s.toJson());
            root.put("items", arr);
            writeFileAtomic(storeFile, root.toString());
        } catch (Exception ignored) {}
    }

    public synchronized List<SkillItem> listAll() {
        ensureLoaded();
        List<SkillItem> out = new ArrayList<SkillItem>(items.values());
        Collections.sort(out, new Comparator<SkillItem>() {
            @Override public int compare(SkillItem a, SkillItem b) {
                return a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
            }
        });
        return out;
    }

    public synchronized List<SkillItem> listFiltered(String type, String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        List<SkillItem> out = new ArrayList<SkillItem>();
        for (SkillItem s : listAll()) {
            if (type != null && !type.isEmpty() && !"all".equals(type) && !type.equals(s.type)) continue;
            if (!q.isEmpty()) {
                String hay = (s.name + " " + s.description + " " + s.pluginName + " " + s.source).toLowerCase(Locale.US);
                boolean any = true;
                for (String term : q.split("\\s+")) {
                    if (!hay.contains(term)) { any = false; break; }
                }
                if (!any) continue;
            }
            out.add(s);
        }
        return out;
    }

    public synchronized int countByType(String type) {
        int n = 0;
        for (SkillItem s : listAll()) if (type.equals(s.type)) n++;
        return n;
    }

    public synchronized SkillItem getById(String id) {
        ensureLoaded();
        return items.get(id);
    }

    public synchronized SkillItem findByName(String nameOrCommand) {
        ensureLoaded();
        if (nameOrCommand == null) return null;
        String q = nameOrCommand.trim();
        while (q.startsWith("/")) q = q.substring(1);
        String ql = q.toLowerCase(Locale.US);
        // Exact name match (prefer enabled)
        SkillItem fallback = null;
        for (SkillItem s : items.values()) {
            if (s.name.equalsIgnoreCase(ql)) {
                if (s.enabled) return s;
                if (fallback == null) fallback = s;
            }
        }
        if (fallback != null) return fallback;
        String qslug = SkillItem.slug(ql);
        for (SkillItem s : items.values()) {
            if (SkillItem.slug(s.name).equals(qslug)) return s;
        }
        // Unique prefix match
        SkillItem match = null;
        for (SkillItem s : items.values()) {
            if (SkillItem.slug(s.name).startsWith(qslug) && !qslug.isEmpty()) {
                if (match != null) return null; // ambiguous
                match = s;
            }
        }
        return match;
    }

    /** Returns true if newly added, false if an existing item was updated. */
    public synchronized boolean put(SkillItem item) {
        ensureLoaded();
        if (item.id == null || item.id.isEmpty()) item.id = makeId(item.type, item.pluginName, item.source, item.name);
        SkillItem prev = items.get(item.id);
        if (prev != null) {
            item.createdAt = prev.createdAt;
            item.enabled = prev.enabled; // preserve user's enabled preference across updates
            item.autoTrigger = prev.autoTrigger;
            item.trainedToModel = prev.trainedToModel || item.trainedToModel;
            if (item.mcpServerIds.isEmpty()) item.mcpServerIds = prev.mcpServerIds;
        }
        item.updatedAt = System.currentTimeMillis();
        items.put(item.id, item);
        save();
        return prev == null;
    }

    public static String makeId(String type, String pluginName, String source, String name) {
        String group = (pluginName != null && !pluginName.isEmpty()) ? pluginName : (source == null ? "" : source);
        String base = SkillItem.slug(type + "-" + group + "-" + name);
        if (base.isEmpty()) base = type + "-item";
        // Short hash of full source+group to avoid cross-repo collisions with same slug
        int h = ((group + "/" + type + "/" + name).hashCode() & 0x7fffffff);
        String suffix = Integer.toHexString(h);
        if (suffix.length() > 6) suffix = suffix.substring(0, 6);
        return base + "-" + suffix;
    }

    public synchronized boolean remove(String id) {
        ensureLoaded();
        SkillItem removed = items.remove(id);
        if (removed != null) {
            deleteRecursively(getFilesDirForItem(id));
            save();
            return true;
        }
        return false;
    }

    public File getFilesDirForItem(String itemId) {
        return new File(filesRoot, safeFileName(itemId));
    }

    private static String safeFileName(String s) {
        return s == null ? "unknown" : s.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    public synchronized void writeBundledFiles(String itemId, Map<String, byte[]> files) {
        File dir = getFilesDirForItem(itemId);
        if (dir.exists()) deleteRecursively(dir);
        if (files == null || files.isEmpty()) {
            SkillItem it = items.get(itemId);
            if (it != null) { it.fileCount = 0; save(); }
            return;
        }
        try {
            String canonicalRoot = dir.getCanonicalPath();
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                String rel = e.getKey().replace('\\', '/');
                while (rel.startsWith("/")) rel = rel.substring(1);
                if (rel.isEmpty() || rel.contains("..")) continue;
                File target = new File(dir, rel);
                if (!target.getCanonicalPath().startsWith(canonicalRoot + File.separator)) continue;
                target.getParentFile().mkdirs();
                FileOutputStream fos = new FileOutputStream(target);
                fos.write(e.getValue());
                fos.close();
            }
        } catch (Exception ignored) {}
        SkillItem it = items.get(itemId);
        if (it != null) { it.fileCount = listBundledFiles(itemId).size(); save(); }
    }

    public synchronized List<String> listBundledFiles(String itemId) {
        List<String> out = new ArrayList<String>();
        File dir = getFilesDirForItem(itemId);
        if (dir.exists() && dir.isDirectory()) collectRelativeFiles(dir, dir, out);
        Collections.sort(out);
        return out;
    }

    private static void collectRelativeFiles(File root, File cur, List<String> out) {
        File[] kids = cur.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) collectRelativeFiles(root, f, out);
            else {
                String p = root.toURI().relativize(f.toURI()).getPath();
                out.add(p);
            }
        }
    }

    public synchronized String readBundledFile(String itemId, String relPath, int maxChars) {
        try {
            File dir = getFilesDirForItem(itemId);
            File f = new File(dir, relPath);
            String rootPath = dir.getCanonicalPath();
            if (!f.getCanonicalPath().startsWith(rootPath + File.separator)) return null;
            if (!f.exists() || f.isDirectory() || f.length() > 4 * 1024 * 1024) return null;
            String t = readFileText(f);
            if (maxChars > 0 && t.length() > maxChars) return t.substring(0, maxChars) + "\n… (truncated)";
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    /** Find the best auto-trigger skill for a natural chat message, or null if none crosses threshold. */
    public synchronized SkillItem findAutoTrigger(String userInput) {
        ensureLoaded();
        SkillItem best = null;
        double bestScore = 0.66; // conservative threshold so normal Python chat never triggers random skills
        for (SkillItem s : items.values()) {
            if (!s.enabled || !s.autoTrigger) continue;
            double sc = s.autoTriggerScore(userInput);
            if (sc > bestScore) { bestScore = sc; best = s; }
        }
        return best;
    }

    /** Train the local model on a skill's instructions, sections, and text reference files. Returns trained Q&A count. */
    public synchronized int trainOnSkill(LocalModelEngine engine, SkillItem item, boolean force) {
        if (engine == null || item == null) return 0;
        if (item.trainedToModel && !force) return -1;

        int count = 0;
        String label = (item.name + " " + item.description).trim();
        String overview = (item.description.isEmpty() ? item.name : item.description) + "\n\n" + firstChars(item.body, 1400);
        engine.trainExample(item.name + " skill", overview);
        engine.trainExample(item.name, firstChars(overview, 1400));
        count += 2;

        // Split markdown into heading sections and train each meaningful section under targeted prompts
        Map<String, String> sections = splitSections(item.body);
        Set<String> usedPrompts = new HashSet<String>();
        for (Map.Entry<String, String> en : sections.entrySet()) {
            String head = en.getKey();
            String content = en.getValue();
            if (content.trim().length() < 40) continue;
            String cleanHead = head.replaceAll("[^A-Za-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
            if (cleanHead.isEmpty()) continue;
            String text = firstChars(content.trim(), 2200);
            String p1 = (item.name + " " + cleanHead);
            if (p1.length() > 120) p1 = p1.substring(0, 120);
            if (usedPrompts.add(p1.toLowerCase(Locale.US))) {
                engine.trainExample(p1, text);
                count++;
            }
            String p2 = (cleanHead + " " + item.name);
            if (p2.length() > 120) p2 = p2.substring(0, 120);
            if (!p2.equalsIgnoreCase(p1) && usedPrompts.add(p2.toLowerCase(Locale.US))) {
                engine.trainExample(p2, text);
                count++;
            }
        }

        // Train free text for vocabulary / corpus retrieval
        engine.trainText(label + "\n\n" + firstChars(item.body, 18000));

        // Learn text reference files (REFERENCE.md etc.) as Q&A too
        List<String> files = listBundledFiles(item.id);
        int refBudget = 6;
        for (String f : files) {
            if (refBudget <= 0) break;
            String fl = f.toLowerCase(Locale.US);
            if (!fl.endsWith(".md") && !fl.endsWith(".txt")) continue;
            String base = f.substring(f.lastIndexOf('/') + 1).replaceAll("\\.(md|txt)$", "");
            if (base.equalsIgnoreCase("SKILL")) continue;
            String content = readBundledFile(item.id, f, 6000);
            if (content == null || content.trim().length() < 60) continue;
            engine.trainExample(item.name + " " + base, firstChars(content.trim(), 3000));
            count++;
            refBudget--;
        }

        engine.save();
        item.trainedToModel = true;
        put(item);
        return count;
    }

    private static Map<String, String> splitSections(String body) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (body == null) return out;
        String[] lines = body.split("\n");
        String curHead = "Overview";
        StringBuilder cur = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.matches("^#{1,4}\\s+.+")) {
                if (cur.length() > 0) {
                    String prev = out.get(curHead);
                    out.put(curHead, prev == null ? cur.toString().trim() : prev + "\n" + cur.toString().trim());
                }
                curHead = t.replaceFirst("^#{1,4}\\s+", "").trim();
                cur.setLength(0);
            } else {
                cur.append(line).append('\n');
            }
        }
        if (cur.length() > 0) {
            String prev = out.get(curHead);
            out.put(curHead, prev == null ? cur.toString().trim() : prev + "\n" + cur.toString().trim());
        }
        return out;
    }

    private static String firstChars(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    public static String readFileText(File f) throws IOException {
        InputStream is = new FileInputStream(f);
        try {
            return GitHubClient.readText(is, 30 * 1024 * 1024);
        } finally {
            try { is.close(); } catch (Exception ignored) {}
        }
    }

    public static void writeFileAtomic(File target, String content) throws IOException {
        target.getParentFile().mkdirs();
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(content.getBytes("UTF-8"));
            fos.getFD().sync();
        } finally {
            fos.close();
        }
        if (target.exists() && !target.delete()) { /* continue */ }
        if (!tmp.renameTo(target)) {
            // Fallback copy
            FileInputStream in = new FileInputStream(tmp);
            FileOutputStream out = new FileOutputStream(target);
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) != -1) out.write(b, 0, n);
            in.close();
            out.close();
            tmp.delete();
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(dst);
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) != -1) out.write(b, 0, n);
        in.close();
        out.close();
    }

    public static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        f.delete();
    }
}
