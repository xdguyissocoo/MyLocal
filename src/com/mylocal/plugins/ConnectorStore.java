package com.mylocal.plugins;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.*;

public class ConnectorStore {
    private static ConnectorStore instance;

    private final Context ctx;
    private final SharedPreferences prefs;
    private final File customFile;
    private final List<CustomConnector> custom = new ArrayList<CustomConnector>();
    private boolean customLoaded = false;

    public static synchronized ConnectorStore get(Context ctx) {
        if (instance == null) instance = new ConnectorStore(ctx.getApplicationContext());
        return instance;
    }

    public ConnectorStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = this.ctx.getSharedPreferences("mylocal_connectors", Context.MODE_PRIVATE);
        File dir = new File(this.ctx.getFilesDir(), "connectors");
        dir.mkdirs();
        this.customFile = new File(dir, "custom.json");
        applyTokenToClient();
        if (prefs.getBoolean("seeded_defaults", false) == false) {
            seedDefaultConnectors();
            prefs.edit().putBoolean("seeded_defaults", true).apply();
        }
    }

    public void applyTokenToClient() {
        String t = getGitHubToken();
        GitHubClient.authToken = t;
    }

    public String getGitHubToken() {
        return prefs.getString("github_token", "");
    }

    public void setGitHubToken(String token) {
        String t = token == null ? "" : token.trim();
        prefs.edit().putString("github_token", t).apply();
        GitHubClient.authToken = t;
        if (!t.isEmpty()) setEnvSecret("GITHUB_PERSONAL_ACCESS_TOKEN", t);
        if (!t.isEmpty()) setEnvSecret("GITHUB_TOKEN", t);
    }

    public String getGitHubLogin() { return prefs.getString("github_login", ""); }
    public void setGitHubLogin(String login) { prefs.edit().putString("github_login", login == null ? "" : login).apply(); }

    public String getGitHubDefaultOwner() { return prefs.getString("github_default_owner", ""); }
    public void setGitHubDefaultOwner(String owner) { prefs.edit().putString("github_default_owner", owner == null ? "" : owner.trim()).apply(); }

    public String getEnvSecret(String key) {
        String all = prefs.getString("env_secrets", "{}");
        try { return new JSONObject(all).optString(key, ""); } catch (Exception e) { return ""; }
    }

    public void setEnvSecret(String key, String value) {
        if (key == null || key.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(prefs.getString("env_secrets", "{}"));
            o.put(key, value == null ? "" : value);
            prefs.edit().putString("env_secrets", o.toString()).apply();
            String v = value == null ? "" : value.trim();
            if (!v.isEmpty() && ("GITHUB_TOKEN".equals(key) || "GITHUB_PERSONAL_ACCESS_TOKEN".equals(key))) {
                prefs.edit().putString("github_token", v).apply();
                GitHubClient.authToken = v;
            }
        } catch (Exception ignored) {}
    }

    public Map<String, String> getAllEnvSecrets() {
        Map<String, String> out = new HashMap<String, String>();
        try {
            JSONObject o = new JSONObject(prefs.getString("env_secrets", "{}"));
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                out.put(k, o.optString(k, ""));
            }
        } catch (Exception ignored) {}
        String gh = getGitHubToken();
        if (!gh.isEmpty()) {
            if (!out.containsKey("GITHUB_TOKEN")) out.put("GITHUB_TOKEN", gh);
            if (!out.containsKey("GITHUB_PERSONAL_ACCESS_TOKEN")) out.put("GITHUB_PERSONAL_ACCESS_TOKEN", gh);
        }
        return out;
    }

    private void seedDefaultConnectors() {
        List<CustomConnector> seeds = new ArrayList<CustomConnector>();

        CustomConnector weather = new CustomConnector();
        weather.id = "builtin_weather";
        weather.name = "Weather (Live)";
        weather.description = "Current weather and today's forecast for any city — live from Open-Meteo, no API key needed. Try: weather in London";
        weather.urlTemplate = "https://api.open-meteo.com/v1/forecast";
        weather.method = "GET";
        weather.builtinKind = "weather";
        weather.triggerWords = "weather, temperature, forecast";
        weather.autoEnabled = true;
        seeds.add(weather);

        CustomConnector wiki = new CustomConnector();
        wiki.id = "builtin_wikipedia";
        wiki.name = "Wikipedia";
        wiki.description = "Look up encyclopedia summaries for any topic from Wikipedia. Try: wiki photosynthesis or wikipedia Albert Einstein";
        wiki.urlTemplate = "https://en.wikipedia.org/api/rest_v1/page/summary/{input}";
        wiki.method = "GET";
        wiki.builtinKind = "wikipedia";
        wiki.triggerWords = "wikipedia, wiki";
        wiki.autoEnabled = false;
        seeds.add(wiki);

        custom.clear();
        custom.addAll(seeds);
        saveCustomList();
    }

    private void ensureCustomLoaded() {
        if (customLoaded) return;
        customLoaded = true;
        custom.clear();
        if (!customFile.exists()) {
            seedDefaultConnectors();
            customLoaded = true;
            return;
        }
        try {
            String raw = SkillStore.readFileText(customFile);
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    CustomConnector c = CustomConnector.fromJson(o);
                    if (!c.id.isEmpty()) custom.add(c);
                }
            }
        } catch (Exception ignored) {}
    }

    private void saveCustomList() {
        try {
            JSONArray arr = new JSONArray();
            for (CustomConnector c : custom) arr.put(c.toJson());
            SkillStore.writeFileAtomic(customFile, arr.toString());
        } catch (Exception ignored) {}
    }

    public synchronized List<CustomConnector> listCustom() {
        ensureCustomLoaded();
        List<CustomConnector> copy = new ArrayList<CustomConnector>();
        for (CustomConnector c : custom) copy.add(CustomConnector.fromJson(c.toJson()));
        return copy;
    }

    public synchronized CustomConnector getCustom(String idOrName) {
        ensureCustomLoaded();
        if (idOrName == null) return null;
        String q = idOrName.trim();
        for (CustomConnector c : custom) if (c.id.equals(q)) return CustomConnector.fromJson(c.toJson());
        for (CustomConnector c : custom) if (c.name.equalsIgnoreCase(q)) return CustomConnector.fromJson(c.toJson());
        return null;
    }

    public synchronized boolean saveCustom(CustomConnector c) {
        ensureCustomLoaded();
        if (c.id == null || c.id.isEmpty()) c.id = "conn_" + System.currentTimeMillis();
        boolean isNew = true;
        for (int i = 0; i < custom.size(); i++) {
            if (custom.get(i).id.equals(c.id)) {
                custom.set(i, CustomConnector.fromJson(c.toJson()));
                isNew = false;
                break;
            }
        }
        if (isNew) custom.add(CustomConnector.fromJson(c.toJson()));
        saveCustomList();
        return isNew;
    }

    public synchronized boolean deleteCustom(String id) {
        ensureCustomLoaded();
        for (int i = 0; i < custom.size(); i++) {
            if (custom.get(i).id.equals(id)) {
                custom.remove(i);
                saveCustomList();
                return true;
            }
        }
        return false;
    }
}
