package com.mylocal.ai;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

public class Store {
    public static class Message {
        public String role; // "user" or "ai"
        public String text;
        public String attachmentPath;
        public String attachmentType; // image/video/file/null
        public long time;
        public Message(String role, String text, String attachmentPath, String attachmentType, long time) {
            this.role = role; this.text = text; this.attachmentPath = attachmentPath; this.attachmentType = attachmentType; this.time = time;
        }
    }

    public static class Chat {
        public String id;
        public String title;
        public String modelId;
        public long updated;
        public List<Message> messages = new ArrayList<Message>();
    }

    public static class ModelInfo {
        public String id;
        public String name;
        public ModelInfo(String id, String name) { this.id = id; this.name = name; }
    }

    private final Context ctx;
    public Store(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    private File chatsDir() { File d = new File(ctx.getFilesDir(), "chats"); if (!d.exists()) d.mkdirs(); return d; }
    private File modelsIndex() { return new File(ctx.getFilesDir(), "models_index.json"); }
    private File activeFile() { return new File(ctx.getFilesDir(), "active.json"); }

    public synchronized List<ModelInfo> listModels() {
        List<ModelInfo> out = new ArrayList<ModelInfo>();
        try {
            File f = modelsIndex();
            if (f.exists()) {
                JSONObject root = new JSONObject(readText(f));
                JSONArray arr = root.optJSONArray("models");
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) out.add(new ModelInfo(o.optString("id"), o.optString("name")));
                }
            }
        } catch (Exception ignored) {}
        if (out.isEmpty()) {
            out.add(new ModelInfo("default", "MyModel"));
            saveModels(out);
        }
        return out;
    }

    public synchronized void saveModels(List<ModelInfo> models) {
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (ModelInfo m : models) {
                JSONObject o = new JSONObject();
                o.put("id", m.id); o.put("name", m.name);
                arr.put(o);
            }
            root.put("models", arr);
            writeText(modelsIndex(), root.toString());
        } catch (Exception ignored) {}
    }

    public synchronized ModelInfo ensureModel(String name) {
        List<ModelInfo> models = listModels();
        String id = LocalModelEngine.safeId(name);
        for (ModelInfo m : models) if (m.id.equals(id)) { m.name = name; saveModels(models); return m; }
        ModelInfo mi = new ModelInfo(id, name);
        models.add(0, mi);
        saveModels(models);
        return mi;
    }

    public synchronized void renameModel(String id, String newName) {
        List<ModelInfo> models = listModels();
        for (ModelInfo m : models) if (m.id.equals(id)) { m.name = newName; }
        saveModels(models);
    }

    public synchronized void deleteModel(String id) {
        List<ModelInfo> models = listModels();
        for (int i = models.size() - 1; i >= 0; i--) if (models.get(i).id.equals(id)) models.remove(i);
        if (models.isEmpty()) models.add(new ModelInfo("default", "MyModel"));
        saveModels(models);
        // delete model data
        deleteRecursive(new File(ctx.getFilesDir(), "models/" + id));
    }

    public synchronized String getActiveModelId() {
        try { if (activeFile().exists()) return new JSONObject(readText(activeFile())).optString("modelId", "default"); } catch (Exception ignored) {}
        return "default";
    }
    public synchronized void setActiveModelId(String id) {
        try { JSONObject o = new JSONObject(); o.put("modelId", id); o.put("chatId", getActiveChatId()); writeText(activeFile(), o.toString()); } catch (Exception ignored) {}
    }
    public synchronized String getActiveChatId() {
        try { if (activeFile().exists()) return new JSONObject(readText(activeFile())).optString("chatId", ""); } catch (Exception ignored) {}
        return "";
    }
    public synchronized void setActive(String modelId, String chatId) {
        try { JSONObject o = new JSONObject(); o.put("modelId", modelId); o.put("chatId", chatId); writeText(activeFile(), o.toString()); } catch (Exception ignored) {}
    }

    public synchronized Chat newChat(String modelId) {
        Chat c = new Chat();
        c.id = "chat_" + System.currentTimeMillis() + "_" + Math.abs(new Random().nextInt(10000));
        c.title = "New chat";
        c.modelId = modelId;
        c.updated = System.currentTimeMillis();
        saveChat(c);
        return c;
    }

    public synchronized void saveChat(Chat c) {
        try {
            JSONObject root = new JSONObject();
            root.put("id", c.id);
            root.put("title", c.title);
            root.put("modelId", c.modelId);
            root.put("updated", c.updated);
            JSONArray arr = new JSONArray();
            for (Message m : c.messages) {
                JSONObject o = new JSONObject();
                o.put("role", m.role);
                o.put("text", m.text);
                o.put("attachmentPath", m.attachmentPath == null ? "" : m.attachmentPath);
                o.put("attachmentType", m.attachmentType == null ? "" : m.attachmentType);
                o.put("time", m.time);
                arr.put(o);
            }
            root.put("messages", arr);
            writeText(new File(chatsDir(), c.id + ".json"), root.toString());
        } catch (Exception ignored) {}
    }

    public synchronized Chat loadChat(String id) {
        try {
            File f = new File(chatsDir(), id + ".json");
            if (!f.exists()) return null;
            JSONObject root = new JSONObject(readText(f));
            Chat c = new Chat();
            c.id = root.optString("id", id);
            c.title = root.optString("title", "Chat");
            c.modelId = root.optString("modelId", "default");
            c.updated = root.optLong("updated", 0);
            JSONArray arr = root.optJSONArray("messages");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String ap = o.optString("attachmentPath", "");
                String at = o.optString("attachmentType", "");
                c.messages.add(new Message(o.optString("role"), o.optString("text"), ap.isEmpty()?null:ap, at.isEmpty()?null:at, o.optLong("time")));
            }
            return c;
        } catch (Exception e) { return null; }
    }

    public synchronized List<Chat> listChats(String modelId) {
        List<Chat> out = new ArrayList<Chat>();
        File[] files = chatsDir().listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.getName().endsWith(".json")) continue;
            try {
                JSONObject root = new JSONObject(readText(f));
                String mid = root.optString("modelId", "default");
                if (modelId != null && !modelId.equals(mid)) continue;
                Chat c = new Chat();
                c.id = root.optString("id");
                c.title = root.optString("title", "Chat");
                c.modelId = mid;
                c.updated = root.optLong("updated", 0);
                out.add(c);
            } catch (Exception ignored) {}
        }
        Collections.sort(out, new Comparator<Chat>() { public int compare(Chat a, Chat b) { return Long.compare(b.updated, a.updated); } });
        return out;
    }

    public synchronized void deleteChat(String id) {
        File f = new File(chatsDir(), id + ".json");
        if (f.exists()) f.delete();
    }

    private static String readText(File f) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        FileInputStream fis = new FileInputStream(f);
        byte[] buf = new byte[4096]; int n; while ((n = fis.read(buf)) != -1) baos.write(buf, 0, n); fis.close();
        return new String(baos.toByteArray(), "UTF-8");
    }
    private static void writeText(File f, String s) throws Exception {
        FileOutputStream fos = new FileOutputStream(f); fos.write(s.getBytes("UTF-8")); fos.flush(); fos.close();
    }
    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) { File[] kids = f.listFiles(); if (kids != null) for (File k : kids) deleteRecursive(k); }
        f.delete();
    }
}
