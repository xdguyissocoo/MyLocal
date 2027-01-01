package com.mylocal.plugins;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.mylocal.ai.LocalModelEngine;
import com.mylocal.ai.MainActivity;
import com.mylocal.ai.R;
import com.mylocal.ai.Store;
import com.mylocal.mcp.McpActivity;
import com.mylocal.mcp.McpManager;
import com.mylocal.mcp.McpModels;
import com.mylocal.mcp.McpServerConfig;
import com.mylocal.ui.Ui;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PluginsActivity extends Activity {
    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int CARD = Color.parseColor("#1B2523");
    private final int GREEN = Color.parseColor("#3DDC97");
    private final int MUTED = Color.parseColor("#8AA39B");
    private final int BORDER = Color.parseColor("#24302E");
    private final int GOLD = Color.parseColor("#FFD166");
    private final int BLUE = Color.parseColor("#6EC6FF");
    private final int LIGHT = Color.parseColor("#E8F2EE");
    private final int DARK_BTN = Color.parseColor("#24302E");
    private final int RED = Color.parseColor("#FF8A80");

    private static final int REQ_PICK_ZIP = 301;
    private static final int REQ_PICK_MD = 302;

    private SkillStore skillStore;
    private ConnectorStore connStore;
    private ConnectorRunner connRunner;
    private McpBridge mcpBridge;
    private McpManager mcpManager;
    private LocalModelEngine engine;
    private final ClaudePackageInstaller installer = new ClaudePackageInstaller();
    private final GitHubClient gh = new GitHubClient();
    private SkillRunner skillRunner;

    private final ExecutorService bgPool = Executors.newFixedThreadPool(4);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private LinearLayout bodyContainer, skillsListContainer, marketListContainer;
    private TextView statusBanner, progressText;
    private TextView tabSkillsBtn, tabConnBtn, tabMarketBtn;
    private EditText urlInput, searchInput, marketUrlInput, marketSearchInput;

    private int currentTab = 0; // 0 skills/plugins, 1 connectors, 2 marketplace
    private String skillsFilter = "all"; // all, skill, command, agent
    private String searchQuery = "";
    private String marketSearch = "";
    private String detailItemId = null;
    private String editConnectorId = null;
    private boolean showConnectorForm = false;
    private boolean autoSkillsGlobal = true;

    // Marketplace browser state
    private final List<ClaudePackageInstaller.MarketplaceEntry> marketEntries = new ArrayList<ClaudePackageInstaller.MarketplaceEntry>();
    private String marketName = "", marketLabel = "", marketSourceUrl = "";
    private final Set<String> installingMarketNames = Collections.synchronizedSet(new HashSet<String>());

    // Progress banner state
    private int activeTasks = 0;
    private String progressMsg = "";

    private interface TextSubmit { void onSubmit(String text); }
    private interface TwoTextSubmit { void onSubmit(String a, String b); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);

        skillStore = SkillStore.get(this);
        connStore = ConnectorStore.get(this);
        connStore.applyTokenToClient();
        connRunner = new ConnectorRunner(connStore);
        mcpManager = McpManager.get(this);
        mcpBridge = new McpManagerBridge(this);
        String modelId = getIntent().getStringExtra("modelId");
        if (modelId == null || modelId.isEmpty()) modelId = new Store(this).getActiveModelId();
        engine = new LocalModelEngine(this, modelId);
        skillRunner = new SkillRunner(this, skillStore, mcpBridge, connStore);

        autoSkillsGlobal = getSharedPreferences("mylocal_plugins_prefs", MODE_PRIVATE).getBoolean("auto_skills_global", true);
        loadMarketplaceCache();

        buildChrome();

        String tab = getIntent().getStringExtra("tab");
        String installUrl = getIntent().getStringExtra("install_url");
        String openMarket = getIntent().getStringExtra("open_marketplace");

        if (installUrl != null && !installUrl.trim().isEmpty()) {
            currentTab = 0;
            renderCurrent();
            if (urlInput != null) urlInput.setText(installUrl.trim());
            startGitHubInstall(installUrl.trim());
        } else if (openMarket != null && !openMarket.trim().isEmpty()) {
            currentTab = 2;
            renderCurrent();
            if (marketUrlInput != null) marketUrlInput.setText(openMarket.trim());
            loadMarketplaceFromInput(openMarket.trim());
        } else if ("connectors".equals(tab)) {
            currentTab = 1;
            renderCurrent();
        } else if ("marketplace".equals(tab)) {
            currentTab = 2;
            renderCurrent();
        } else {
            renderCurrent();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (engine != null) engine.load();
        if (statusBanner != null) refreshStatusBanner();
    }

    @Override
    public void onBackPressed() {
        if (detailItemId != null) {
            detailItemId = null;
            renderCurrent();
        } else if (showConnectorForm) {
            showConnectorForm = false;
            editConnectorId = null;
            renderCurrent();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        bgPool.shutdown();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    // ==================== Chrome (top bar, tabs, progress banner, content scroll) ====================

    private void buildChrome() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // Top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(10), dp(12), dp(10));
        top.setBackgroundColor(PANEL);

        TextView back = btn("←", PANEL, GREEN, -1);
        back.setTextSize(20);
        back.setPadding(dp(10), dp(6), dp(10), dp(6));
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onBackPressed(); } });
        top.addView(back);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tclp.setMargins(dp(8), 0, dp(4), 0);
        titleCol.setLayoutParams(tclp);
        TextView title = label("Plugins & Connectors", Color.WHITE, 18);
        title.setTypeface(null, Typeface.BOLD);
        titleCol.addView(title);
        statusBanner = label("", MUTED, 11);
        statusBanner.setMaxLines(2);
        titleCol.addView(statusBanner);
        top.addView(titleCol);

        TextView mcpBtn = btn("MCP", DARK_BTN, GREEN, -1);
        mcpBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openMcpScreen(null); } });
        top.addView(mcpBtn);

        TextView chatBtn = btn("Chat", GREEN, Color.BLACK, -1);
        chatBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); } });
        top.addView(chatBtn);
        root.addView(top);

        // Tabs
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(8), dp(8), dp(8), dp(2));
        tabs.setBackgroundColor(PANEL);
        tabSkillsBtn = btn("🧩 Skills", CARD, LIGHT, 1);
        tabConnBtn = btn("🔌 Connectors", CARD, LIGHT, 1);
        tabMarketBtn = btn("🛒 Marketplace", CARD, LIGHT, 1);
        tabSkillsBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { switchTab(0); } });
        tabConnBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { switchTab(1); } });
        tabMarketBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { switchTab(2); } });
        tabs.addView(tabSkillsBtn);
        tabs.addView(tabConnBtn);
        tabs.addView(tabMarketBtn);
        root.addView(tabs);

        // Progress banner
        progressText = label("", Color.BLACK, 12);
        progressText.setBackgroundColor(GOLD);
        progressText.setPadding(dp(12), dp(7), dp(12), dp(7));
        progressText.setVisibility(View.GONE);
        root.addView(progressText);

        ScrollView scroll = new ScrollView(this);
        bodyContainer = new LinearLayout(this);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.setPadding(dp(10), dp(4), dp(10), dp(28));
        scroll.addView(bodyContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
    }

    private void switchTab(int t) {
        currentTab = t;
        detailItemId = null;
        if (t != 1) { showConnectorForm = false; editConnectorId = null; }
        renderCurrent();
    }

    private void renderCurrent() {
        refreshStatusBanner();
        styleTabs();
        updateProgressUi();
        bodyContainer.removeAllViews();
        if (currentTab == 0) {
            if (detailItemId != null) renderSkillDetail(detailItemId);
            else renderSkillsTab();
        } else if (currentTab == 1) {
            renderConnectorsTab();
        } else {
            renderMarketplaceTab();
        }
    }

    private void refreshStatusBanner() {
        if (statusBanner == null) return;
        int s = skillStore.countByType("skill");
        int c = skillStore.countByType("command");
        int a = skillStore.countByType("agent");
        statusBanner.setText("Skills " + s + " · Commands " + c + " · Agents " + a + " · GitHub: "
                + (connStore.getGitHubToken().isEmpty() ? "public only" : ("@" + orPlaceholder(connStore.getGitHubLogin(), "token saved"))));
    }

    private void styleTabs() {
        styleTabButton(tabSkillsBtn, currentTab == 0, String.format(Locale.US, "🧩 Skills & Plugins (%d)", skillStore.listAll().size()));
        styleTabButton(tabConnBtn, currentTab == 1, "🔌 Connectors");
        styleTabButton(tabMarketBtn, currentTab == 2, "🛒 Marketplace");
    }

    private void styleTabButton(TextView t, boolean active, String text) {
        if (t == null) return;
        t.setText(text);
        t.setTextSize(12);
        t.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        t.setSingleLine(true);
        t.setBackground(Ui.roundBg(active ? GREEN : CARD, 14, this));
        t.setTextColor(active ? Color.BLACK : LIGHT);
    }

    private void updateProgressUi() {
        if (progressText == null) return;
        String msg;
        synchronized (this) {
            msg = activeTasks > 0 ? (progressMsg.isEmpty() ? ("Working… (" + activeTasks + " task(s))") : progressMsg) : "";
        }
        if (msg.isEmpty()) progressText.setVisibility(View.GONE);
        else { progressText.setVisibility(View.VISIBLE); progressText.setText("⏳ " + msg); }
    }

    private void setProgressText(String msg) {
        synchronized (this) {
            progressMsg = msg == null ? "" : msg;
        }
        runOnUiThreadSafe(new Runnable() { public void run() { updateProgressUi(); } });
    }

    private void runBg(final String label, final Runnable work) {
        synchronized (this) {
            activeTasks++;
            if (label != null && !label.isEmpty()) progressMsg = label;
        }
        mainHandler.post(new Runnable() { public void run() { updateProgressUi(); } });
        bgPool.execute(new Runnable() {
            @Override public void run() {
                try {
                    work.run();
                } catch (final Exception e) {
                    runOnUiThreadSafe(new Runnable() {
                        public void run() {
                            toast("Error: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                        }
                    });
                } finally {
                    synchronized (PluginsActivity.this) {
                        activeTasks = Math.max(0, activeTasks - 1);
                        if (activeTasks == 0) progressMsg = "";
                    }
                    runOnUiThreadSafe(new Runnable() { public void run() { updateProgressUi(); } });
                }
            }
        });
    }

    private void runOnUiThreadSafe(Runnable r) {
        if (r == null) return;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (isFinishing()) return;
                    r.run();
                } catch (Exception ignored) {}
            }
        });
    }

    // ==================== UI primitives ====================

    private TextView label(String text, int color, int sp) {
        TextView t = new TextView(this);
        t.setText(text == null ? "" : text);
        t.setTextColor(color);
        t.setTextSize(sp);
        return t;
    }

    private LinearLayout cardBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.setBackground(Ui.roundBg(CARD, 12, this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(8));
        box.setLayoutParams(lp);
        return box;
    }

    private EditText makeInput(String hint, boolean multiLine) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Color.parseColor("#6E8780"));
        e.setTextColor(Color.WHITE);
        e.setTextSize(14);
        e.setBackgroundResource(R.drawable.bg_input);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | (multiLine ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        if (multiLine) {
            e.setMinLines(2);
            e.setMaxLines(6);
            e.setGravity(Gravity.TOP);
        } else {
            e.setSingleLine(true);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        e.setLayoutParams(lp);
        return e;
    }

    private TextView btn(String text, int bg, int fg, int weightWidth) {
        TextView t = Ui.button(this, text, bg, fg);
        LinearLayout.LayoutParams lp = weightWidth >= 0
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weightWidth)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        t.setLayoutParams(lp);
        t.setTextSize(13);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    private TextView smallAction(String text, int bg, int fg, View.OnClickListener l) {
        TextView b = btn(text, bg, fg, -1);
        b.setTextSize(12);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private LinearLayout actionRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, 0);
        row.setLayoutParams(lp);
        return row;
    }

    private void addWrappedButtons(LinearLayout parent, List<TextView> buttons) {
        // Horizontal scroll row so buttons never wrap or overflow off-screen
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (TextView b : buttons) {
            if (b.getLayoutParams() != null) {
                b.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
                b.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            }
            row.addView(b);
        }
        hsv.addView(row);
        parent.addView(hsv);
    }

    private TextView sectionTitle(String s) {
        TextView t = label(s, GREEN, 15);
        t.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(10), 0, dp(4));
        t.setLayoutParams(lp);
        return t;
    }

    private TextView emptyNote(String s) {
        TextView t = label(s, MUTED, 13);
        t.setPadding(dp(8), dp(14), dp(8), dp(14));
        return t;
    }

    private String orPlaceholder(String s, String def) {
        return (s == null || s.isEmpty()) ? def : s;
    }

    private void toast(String s) {
        Toast.makeText(this, s == null ? "" : s, Toast.LENGTH_LONG).show();
    }

    private void copyToClipboard(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
                toast("Copied to clipboard");
            }
        } catch (Exception e) {
            toast("Copy failed: " + e.getMessage());
        }
    }

    private void openMcpScreen(String addUrl) {
        Intent i = new Intent(this, McpActivity.class);
        if (addUrl != null && !addUrl.isEmpty()) i.putExtra("add_url", addUrl);
        startActivity(i);
    }

    // ==================== TAB 0: SKILLS & PLUGINS ====================

    private void renderSkillsTab() {
        // Install card
        LinearLayout installCard = cardBox();
        TextView h = label("Install Claude Skills, Plugins & MCP Servers", GOLD, 16);
        h.setTypeface(null, Typeface.BOLD);
        installCard.addView(h);
        TextView desc = label("Install from a GitHub repo or folder link, owner/repo, raw SKILL.md link, or a Claude marketplace. Also supports slash commands (commands/*.md), agents (agents/*.md), plugin.json, and .mcp.json servers.", MUTED, 12);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(4), 0, dp(6));
        desc.setLayoutParams(dlp);
        installCard.addView(desc);

        urlInput = makeInput("anthropics/skills  or  https://github.com/.../tree/main/skills/pdf", false);
        installCard.addView(urlInput);

        List<TextView> installBtns = new ArrayList<TextView>();
        TextView fromUrl = btn("⬇ Install from URL", GREEN, Color.BLACK, -1);
        fromUrl.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String u = urlInput.getText().toString().trim();
            if (u.isEmpty()) { toast("Paste a GitHub URL or owner/repo first"); return; }
            startGitHubInstall(u);
        } });
        installBtns.add(fromUrl);

        TextView zipBtn = btn("📦 Import .zip / .skill", DARK_BTN, LIGHT, -1);
        zipBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { pickArchive(); } });
        installBtns.add(zipBtn);

        TextView mdBtn = btn("📄 Import .md", DARK_BTN, LIGHT, -1);
        mdBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { pickMarkdown(); } });
        installBtns.add(mdBtn);

        TextView pasteBtn = btn("✏️ Paste markdown", DARK_BTN, LIGHT, -1);
        pasteBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showPasteMarkdownDialog(); } });
        installBtns.add(pasteBtn);
        addWrappedButtons(installCard, installBtns);

        TextView quickLabel = label("Quick official sources (tap to install / browse):", MUTED, 11);
        installCard.addView(quickLabel);
        List<TextView> quickBtns = new ArrayList<TextView>();
        quickBtns.add(smallAction("anthropics/skills (20 official skills)", DARK_BTN, GOLD, new View.OnClickListener() {
            public void onClick(View v) { startGitHubInstall("https://github.com/anthropics/skills"); }
        }));
        quickBtns.add(smallAction("Official Claude Plugins Marketplace", DARK_BTN, GOLD, new View.OnClickListener() {
            public void onClick(View v) {
                currentTab = 2;
                renderCurrent();
                loadMarketplaceFromInput("anthropics/claude-plugins-official");
            }
        }));
        quickBtns.add(smallAction("anthropics/claude-code plugins", DARK_BTN, GOLD, new View.OnClickListener() {
            public void onClick(View v) {
                currentTab = 2;
                renderCurrent();
                loadMarketplaceFromInput("anthropics/claude-code");
            }
        }));
        addWrappedButtons(installCard, quickBtns);
        bodyContainer.addView(installCard);

        // Filter + auto toggle card
        LinearLayout filterCard = cardBox();
        LinearLayout filterRow1 = actionRow();
        filterRow1.addView(smallAction(skillsFilter.equals("all") ? "● All" : "All", skillsFilter.equals("all") ? GREEN : DARK_BTN, skillsFilter.equals("all") ? Color.BLACK : LIGHT, new View.OnClickListener() {
            public void onClick(View v) { skillsFilter = "all"; renderSkillsTabRefreshList(filterCard); }
        }));
        filterRow1.addView(smallAction("Skills (" + skillStore.countByType("skill") + ")", skillsFilter.equals("skill") ? GREEN : DARK_BTN, skillsFilter.equals("skill") ? Color.BLACK : LIGHT, new View.OnClickListener() {
            public void onClick(View v) { skillsFilter = "skill"; renderSkillsTabRefreshList(filterCard); }
        }));
        filterRow1.addView(smallAction("Commands (" + skillStore.countByType("command") + ")", skillsFilter.equals("command") ? GOLD : DARK_BTN, skillsFilter.equals("command") ? Color.BLACK : LIGHT, new View.OnClickListener() {
            public void onClick(View v) { skillsFilter = "command"; renderSkillsTabRefreshList(filterCard); }
        }));
        filterRow1.addView(smallAction("Agents (" + skillStore.countByType("agent") + ")", skillsFilter.equals("agent") ? BLUE : DARK_BTN, skillsFilter.equals("agent") ? Color.BLACK : LIGHT, new View.OnClickListener() {
            public void onClick(View v) { skillsFilter = "agent"; renderSkillsTabRefreshList(filterCard); }
        }));
        filterCard.addView(filterRow1);

        searchInput = makeInput("Search installed skills, commands, plugins…", false);
        searchInput.setText(searchQuery);
        searchInput.setSelection(searchInput.getText().length());
        searchInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s.toString();
                renderSkillsListOnly();
            }
            public void afterTextChanged(Editable s) {}
        });
        filterCard.addView(searchInput);

        LinearLayout autoRow = actionRow();
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView autoInfo = label("Auto-apply skills in chat:", LIGHT, 13);
        LinearLayout.LayoutParams ailp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        autoInfo.setLayoutParams(ailp);
        autoRow.addView(autoInfo);
        autoRow.addView(smallAction(autoSkillsGlobal ? "ON (tap to disable)" : "OFF (tap to enable)", autoSkillsGlobal ? DARK_BTN : CARD, autoSkillsGlobal ? GREEN : MUTED, new View.OnClickListener() {
            public void onClick(View v) {
                autoSkillsGlobal = !autoSkillsGlobal;
                getSharedPreferences("mylocal_plugins_prefs", MODE_PRIVATE).edit().putBoolean("auto_skills_global", autoSkillsGlobal).apply();
                renderCurrent();
            }
        }));
        filterCard.addView(autoRow);

        bodyContainer.addView(filterCard);

        skillsListContainer = new LinearLayout(this);
        skillsListContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.addView(skillsListContainer);
        renderSkillsListOnly();
    }

    private void renderSkillsTabRefreshList(LinearLayout filterCard) {
        // Rebuild just filter chips + list without destroying search input focus (chips clicked, keyboard already closed)
        renderCurrent();
    }

    private void renderSkillsListOnly() {
        if (skillsListContainer == null) return;
        skillsListContainer.removeAllViews();
        List<SkillItem> list = skillStore.listFiltered(skillsFilter, searchQuery);
        if (list.isEmpty()) {
            boolean anyInstalled = !skillStore.listAll().isEmpty();
            skillsListContainer.addView(emptyNote(anyInstalled
                    ? "No installed items match this filter/search."
                    : "No skills or plugins installed yet.\n\nInstall from anthropics/skills above, browse the Marketplace tab for one-tap plugins, or import a .zip/.skill archive."));
            return;
        }
        for (final SkillItem item : list) {
            skillsListContainer.addView(buildSkillCard(item));
        }
    }

    private LinearLayout buildSkillCard(final SkillItem item) {
        LinearLayout card = cardBox();
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        String badgeText = "skill".equals(item.type) ? "SKILL" : ("command".equals(item.type) ? "CMD" : "AGENT");
        int badgeColor = "skill".equals(item.type) ? GREEN : ("command".equals(item.type) ? GOLD : BLUE);
        TextView badge = label(badgeText, Color.BLACK, 10);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setBackground(Ui.roundBg(badgeColor, 6, this));
        badge.setPadding(dp(6), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, 0, dp(8), 0);
        badge.setLayoutParams(blp);
        head.addView(badge);

        TextView name = label(item.name, item.enabled ? Color.WHITE : MUTED, 16);
        name.setTypeface(null, Typeface.BOLD);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(name);

        if (item.trainedToModel) {
            TextView learned = label("🧠 learned", GREEN, 10);
            head.addView(learned);
        }
        card.addView(head);

        String sub = (item.pluginName != null && !item.pluginName.isEmpty() ? "Plugin: " + item.pluginName + " · " : "") + item.source;
        TextView src = label(sub, MUTED, 11);
        src.setSingleLine(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(3), 0, 0);
        src.setLayoutParams(slp);
        card.addView(src);

        if (item.description != null && !item.description.isEmpty()) {
            TextView d = label(item.description, LIGHT, 13);
            d.setMaxLines(4);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.setMargins(0, dp(6), 0, 0);
            d.setLayoutParams(dlp);
            card.addView(d);
        }
        if (item.argumentHint != null && !item.argumentHint.isEmpty()) {
            TextView ah = label("Args: " + item.argumentHint, MUTED, 11);
            ah.setTypeface(Typeface.MONOSPACE);
            card.addView(ah);
        }

        LinearLayout row1 = actionRow();
        TextView openB = smallAction("Open / Details", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) { detailItemId = item.id; renderCurrent(); }
        });
        row1.addView(openB);
        TextView runB = smallAction("▶ Run…", GREEN, Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) { showRunSkillDialog(item, false); }
        });
        row1.addView(runB);
        TextView chatB = smallAction("Run in Chat", DARK_BTN, GREEN, new View.OnClickListener() {
            public void onClick(View v) { showRunSkillDialog(item, true); }
        });
        row1.addView(chatB);
        card.addView(row1);

        LinearLayout row2 = actionRow();
        row2.addView(smallAction(item.enabled ? "Enabled ✓" : "Disabled ✕", item.enabled ? DARK_BTN : CARD, item.enabled ? GREEN : MUTED, new View.OnClickListener() {
            public void onClick(View v) {
                item.enabled = !item.enabled;
                skillStore.put(item);
                renderSkillsListOnly();
            }
        }));
        if ("skill".equals(item.type)) {
            row2.addView(smallAction(item.autoTrigger ? "Auto-apply: ON" : "Auto-apply: off", DARK_BTN, item.autoTrigger ? GOLD : MUTED, new View.OnClickListener() {
                public void onClick(View v) {
                    item.autoTrigger = !item.autoTrigger;
                    skillStore.put(item);
                    renderSkillsListOnly();
                }
            }));
        }
        row2.addView(smallAction(item.trainedToModel ? "Retrain model" : "Train model", DARK_BTN, item.trainedToModel ? GREEN : BLUE, new View.OnClickListener() {
            public void onClick(View v) { trainSkillAsync(item, item.trainedToModel); }
        }));
        card.addView(row2);
        return card;
    }

    // ==================== SKILL DETAIL VIEW ====================

    private void renderSkillDetail(String id) {
        final SkillItem item = skillStore.getById(id);
        if (item == null) { detailItemId = null; renderSkillsTab(); return; }

        TextView backBtn = btn("← Back to Skills & Plugins", PANEL, GOLD, -1);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, dp(6), 0, dp(4));
        backBtn.setLayoutParams(blp);
        backBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { detailItemId = null; renderCurrent(); } });
        bodyContainer.addView(backBtn);

        LinearLayout card = cardBox();
        TextView title = label(item.typeLabel().toUpperCase(Locale.US) + " · " + item.name, Color.WHITE, 19);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);
        card.addView(label("Source: " + item.source, MUTED, 12));
        if (!item.sourceUrl.isEmpty() && item.sourceUrl.startsWith("http")) {
            TextView u = label(item.sourceUrl, BLUE, 11);
            card.addView(u);
        }
        if (item.description != null && !item.description.isEmpty()) {
            card.addView(label(item.description, LIGHT, 14));
        }
        if (item.argumentHint != null && !item.argumentHint.isEmpty()) {
            TextView ah = label("Argument hint: " + item.argumentHint, GOLD, 12);
            ah.setTypeface(Typeface.MONOSPACE);
            card.addView(ah);
        }
        if (item.namedArgs != null && !item.namedArgs.isEmpty()) {
            card.addView(label("Named arguments ($" + android.text.TextUtils.join(", $", item.namedArgs) + ")", MUTED, 12));
        }

        List<TextView> actions = new ArrayList<TextView>();
        actions.add(smallAction("▶ Run with args", GREEN, Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) { showRunSkillDialog(item, false); }
        }));
        actions.add(smallAction("Run in Chat", DARK_BTN, GREEN, new View.OnClickListener() {
            public void onClick(View v) { showRunSkillDialog(item, true); }
        }));
        actions.add(smallAction(item.trainedToModel ? "Train model again" : "Train model on skill", DARK_BTN, BLUE, new View.OnClickListener() {
            public void onClick(View v) { trainSkillAsync(item, item.trainedToModel); }
        }));
        addWrappedButtons(card, actions);

        List<TextView> actions2 = new ArrayList<TextView>();
        actions2.add(smallAction("📋 Copy full prompt for external AI", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) {
                copyToClipboard(item.name, skillRunner.buildExternalPrompt(item, ""));
            }
        }));
        actions2.add(smallAction(item.enabled ? "Enabled ✓" : "Enable skill", DARK_BTN, item.enabled ? GREEN : MUTED, new View.OnClickListener() {
            public void onClick(View v) {
                item.enabled = !item.enabled;
                skillStore.put(item);
                renderCurrent();
            }
        }));
        if ("skill".equals(item.type)) {
            actions2.add(smallAction(item.autoTrigger ? "Auto-apply: ON" : "Auto-apply: off", DARK_BTN, item.autoTrigger ? GOLD : MUTED, new View.OnClickListener() {
                public void onClick(View v) {
                    item.autoTrigger = !item.autoTrigger;
                    skillStore.put(item);
                    renderCurrent();
                }
            }));
        }
        addWrappedButtons(card, actions2);

        TextView howTo = label("Chat shortcut: /skill " + item.name + " <args>" + ("command".equals(item.type) ? "   or   /" + item.name + " <args>" : ""), GOLD, 12);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(8), 0, 0);
        howTo.setLayoutParams(hlp);
        card.addView(howTo);
        bodyContainer.addView(card);

        // Linked MCP servers
        LinearLayout mcpCard = cardBox();
        mcpCard.addView(sectionTitle("Linked MCP servers (" + item.mcpServerIds.size() + ")"));
        if (item.mcpServerIds.isEmpty()) {
            mcpCard.addView(label("This skill/plugin did not bundle an HTTP MCP server (or only used local stdio commands which were skipped). You can still connect MCP tools in the MCP screen and run them with /tool or @tool.", MUTED, 12));
        } else {
            for (String sid : item.mcpServerIds) {
                McpServerConfig cfg = null;
                for (McpServerConfig c : mcpManager.listServers()) if (c.id.equals(sid)) { cfg = c; break; }
                if (cfg == null) {
                    mcpCard.addView(label("• Server " + sid + " (removed from MCP settings)", MUTED, 12));
                    continue;
                }
                LinearLayout row = actionRow();
                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                col.setLayoutParams(clp);
                col.addView(label(cfg.name, LIGHT, 14));
                col.addView(label(cfg.url, MUTED, 11));
                col.addView(label(cfg.customHeaders != null && cfg.customHeaders.contains("Bearer") ? "Auth: header configured (or token needed)" : (cfg.authToken != null && !cfg.authToken.isEmpty() ? "Auth: bearer token saved" : "Auth: none configured"), cfg.authToken != null && !cfg.authToken.isEmpty() || cfg.customHeaders != null && cfg.customHeaders.contains("Bearer ") && !cfg.customHeaders.endsWith("Bearer: ") ? GREEN : MUTED, 10));
                row.addView(col);
                row.addView(smallAction("Connect", DARK_BTN, GREEN, new View.OnClickListener() {
                    public void onClick(View v) { connectServerByIdAsync(sid); }
                }));
                mcpCard.addView(row);
            }
            mcpCard.addView(smallAction("Open MCP screen", PANEL, GREEN, new View.OnClickListener() {
                public void onClick(View v) { openMcpScreen(null); }
            }));
        }
        bodyContainer.addView(mcpCard);

        // Bundled files
        final List<String> files = skillStore.listBundledFiles(item.id);
        LinearLayout filesCard = cardBox();
        filesCard.addView(sectionTitle("Bundled files (" + files.size() + ")"));
        if (files.isEmpty()) {
            filesCard.addView(label("No extra reference scripts/templates saved (SKILL.md is shown below).", MUTED, 12));
        } else {
            filesCard.addView(label("Tap a file to view its contents (saved locally on your device).", MUTED, 11));
            for (final String f : files) {
                TextView fb = btn("📄 " + f, PANEL, LIGHT, -1);
                fb.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
                fb.setSingleLine(true);
                LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                flp.setMargins(0, dp(3), 0, dp(3));
                fb.setLayoutParams(flp);
                fb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    String content = skillStore.readBundledFile(item.id, f, 120000);
                    showResultDialog(f, content == null ? "(file not found)" : content, null);
                } });
                filesCard.addView(fb);
            }
        }
        bodyContainer.addView(filesCard);

        // Full instructions
        LinearLayout instrCard = cardBox();
        instrCard.addView(sectionTitle("Instructions (SKILL.md / body)"));
        TextView bodyView = label(item.body, LIGHT, 13);
        bodyView.setTextIsSelectable(true);
        bodyView.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams ivlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ivlp.setMargins(0, dp(6), 0, dp(6));
        bodyView.setLayoutParams(ivlp);
        instrCard.addView(bodyView);
        List<TextView> instrBtns = new ArrayList<TextView>();
        instrBtns.add(smallAction("Copy instructions", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) { copyToClipboard(item.name + " instructions", item.body); }
        }));
        instrBtns.add(smallAction("Copy expanded prompt", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) { copyToClipboard(item.name + " prompt", skillRunner.buildExternalPrompt(item, "")); }
        }));
        addWrappedButtons(instrCard, instrBtns);
        bodyContainer.addView(instrCard);

        // Danger zone
        LinearLayout danger = cardBox();
        List<TextView> dBtns = new ArrayList<TextView>();
        if (item.sourceUrl != null && (item.sourceUrl.startsWith("http://") || item.sourceUrl.startsWith("https://"))) {
            dBtns.add(smallAction("↻ Reinstall / update from source", DARK_BTN, GOLD, new View.OnClickListener() {
                public void onClick(View v) { startGitHubInstall(item.sourceUrl); }
            }));
        }
        dBtns.add(smallAction("🗑 Uninstall", Color.parseColor("#3A1F22"), RED, new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(PluginsActivity.this)
                        .setTitle("Uninstall " + item.name + "?")
                        .setMessage("Removes this skill/command/agent and its downloaded reference files from MyLocal. Memories your local model already learned are kept (use /forget if you want to forget them too).")
                        .setPositiveButton("Uninstall", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                skillStore.remove(item.id);
                                detailItemId = null;
                                renderCurrent();
                                toast("Uninstalled " + item.name);
                            }
                        })
                        .setNegativeButton("Cancel", null).show();
            }
        }));
        addWrappedButtons(danger, dBtns);
        bodyContainer.addView(danger);
    }

    private void connectServerByIdAsync(final String sid) {
        runBg("Connecting MCP server…", new Runnable() {
            public void run() {
                final McpManager.ServerState st = mcpManager.connectNamedStateForId(sid);
                runOnUiThreadSafe(new Runnable() {
                    public void run() {
                        toast(st.connected ? ("✓ Connected to " + st.serverName + " — " + st.statusMessage) : ("MCP connection failed: " + st.statusMessage));
                    }
                });
            }
        });
    }

    private void trainSkillAsync(final SkillItem item, final boolean force) {
        runBg("Training " + engine.getModelName() + " on " + item.name + "…", new Runnable() {
            public void run() {
                final int n = skillStore.trainOnSkill(engine, item, force);
                runOnUiThreadSafe(new Runnable() {
                    public void run() {
                        engine.load();
                        if (n == -1) toast("Already trained on " + item.name + ". Tap 'Train model again' to retrain from latest text.");
                        else {
                            toast("🧠 Trained " + engine.getModelName() + " with " + n + " skill Q&A pairs + corpus text! Ask it about " + item.name + " in chat.");
                            renderCurrent();
                        }
                    }
                });
            }
        });
    }

    // ==================== Run skill dialogs ====================

    private void showRunSkillDialog(final SkillItem item, final boolean inChat) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(18), dp(8), dp(18), dp(4));

        TextView info = label(item.typeLabel() + ": " + item.name + (item.description.isEmpty() ? "" : "\n" + item.description), LIGHT, 12);
        info.setMaxLines(5);
        wrap.addView(info);

        final EditText argsEt = new EditText(this);
        argsEt.setHint(item.argumentHint != null && !item.argumentHint.isEmpty() ? item.argumentHint : "Arguments / request (optional)");
        argsEt.setMinLines(2);
        argsEt.setGravity(Gravity.TOP);
        wrap.addView(argsEt);

        new AlertDialog.Builder(this)
                .setTitle((inChat ? "Run in chat: " : "Run: ") + item.name)
                .setView(wrap)
                .setPositiveButton(inChat ? "Run in Chat" : "Run now", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String args = argsEt.getText().toString().trim();
                        if (inChat) {
                            runSkillInMainChat(item, args);
                        } else {
                            runSkillHereAsync(item, args);
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void runSkillInMainChat(SkillItem item, String args) {
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("runSkillId", item.id);
        i.putExtra("runSkillArgs", args == null ? "" : args);
        i.putExtra("modelId", engine.getModelId());
        startActivity(i);
    }

    private void runSkillHereAsync(final SkillItem item, final String args) {
        // Show non-blocking progress banner while executing
        runBg("Running " + item.name + "…", new Runnable() {
            public void run() {
                final String out = skillRunner.runSync(item, args, engine, true);
                final String extPrompt = skillRunner.buildExternalPrompt(item, args);
                runOnUiThreadSafe(new Runnable() {
                    public void run() {
                        showResultDialog(item.name + " — result", out, extPrompt);
                    }
                });
            }
        });
    }

    private void showResultDialog(String title, final String text, String externalPrompt) {
        final String bodyText = text == null ? "" : text;
        final String promptText = externalPrompt;
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(10), dp(16), dp(8));
        TextView tv = label(bodyText, LIGHT, 13);
        tv.setTextIsSelectable(true);
        col.addView(tv);
        sv.addView(col);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("Close", null);
        if (promptText != null) {
            b.setNeutralButton("Copy result", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { copyToClipboard("MyLocal result", bodyText); }
            });
            b.setNegativeButton("Copy prompt", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { copyToClipboard("Skill prompt", promptText); }
            });
        } else {
            b.setNeutralButton("Copy", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { copyToClipboard("MyLocal result", bodyText); }
            });
        }
        b.show();
    }

    // ==================== Install flows ====================

    private void pickArchive() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(Intent.createChooser(i, "Select Claude skill/plugin .zip or .skill archive"), REQ_PICK_ZIP); }
        catch (Exception e) { toast("No file picker available: " + e.getMessage()); }
    }

    private void pickMarkdown() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(Intent.createChooser(i, "Select SKILL.md or command/agent .md file"), REQ_PICK_MD); }
        catch (Exception e) { toast("No file picker available: " + e.getMessage()); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        final String displayName = queryDisplayName(uri);
        if (requestCode == REQ_PICK_ZIP) {
            runBg("Reading " + displayName + "…", new Runnable() {
                public void run() {
                    try {
                        InputStream is = getContentResolver().openInputStream(uri);
                        if (is == null) throw new RuntimeException("Could not open selected file.");
                        final ClaudePackageInstaller.InstallReport rep;
                        try {
                            rep = installer.inspectZip(is, displayName, getCacheDir(), progressCb());
                        } finally {
                            try { is.close(); } catch (Exception ignored) {}
                        }
                        runOnUiThreadSafe(new Runnable() {
                            public void run() { handleInspectedReport(rep, false); }
                        });
                    } catch (final Exception e) {
                        runOnUiThreadSafe(new Runnable() {
                            public void run() { showResultDialog("Import failed", "Could not import " + displayName + ":\n\n" + (e.getMessage() == null ? e.toString() : e.getMessage()), null); }
                        });
                    }
                }
            });
        } else if (requestCode == REQ_PICK_MD) {
            runBg("Importing " + displayName + "…", new Runnable() {
                public void run() {
                    try {
                        InputStream is = getContentResolver().openInputStream(uri);
                        String text = is == null ? "" : GitHubClient.readText(is, 4 * 1024 * 1024);
                        String base = displayName.replaceAll("\\.(md|txt)$", "");
                        if (base.equalsIgnoreCase("SKILL")) base = "imported-skill";
                        String low = displayName.toLowerCase(Locale.US);
                        String type = low.contains("agent") ? "agent" : "skill";
                        SkillItem item = installer.installPastedMarkdown(text, base, type, displayName + " (file import)");
                        final ClaudePackageInstaller.InstallReport rep = new ClaudePackageInstaller.InstallReport();
                        rep.sourceLabel = displayName;
                        rep.sourceUrl = item.sourceUrl;
                        if (item != null) rep.items.add(item);
                        runOnUiThreadSafe(new Runnable() {
                            public void run() { handleInspectedReport(rep, false); }
                        });
                    } catch (final Exception e) {
                        runOnUiThreadSafe(new Runnable() {
                            public void run() { toast("Import failed: " + e.getMessage()); }
                        });
                    }
                }
            });
        }
    }

    private String queryDisplayName(Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {} finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        if (name == null || name.isEmpty()) {
            String seg = uri.getLastPathSegment();
            name = seg != null ? seg : "import.zip";
        }
        return name;
    }

    private ClaudePackageInstaller.ProgressCb progressCb() {
        return new ClaudePackageInstaller.ProgressCb() {
            public void onProgress(String message, int done, int total) {
                setProgressText(message);
            }
        };
    }

    private void startGitHubInstall(final String urlOrRepo) {
        connStore.applyTokenToClient();
        runBg("Inspecting " + urlOrRepo + "…", new Runnable() {
            public void run() {
                try {
                    final ClaudePackageInstaller.InstallReport rep = installer.inspectGitHub(gh, urlOrRepo, progressCb());
                    runOnUiThreadSafe(new Runnable() {
                        public void run() { handleInspectedReport(rep, false); }
                    });
                } catch (final Exception e) {
                    runOnUiThreadSafe(new Runnable() {
                        public void run() {
                            showResultDialog("Install failed", "Could not install from:\n" + urlOrRepo + "\n\nReason:\n" + (e.getMessage() == null ? e.toString() : e.getMessage())
                                    + "\n\nTip: You can paste a specific skill folder link like:\nhttps://github.com/anthropics/skills/tree/main/skills/pdf", null);
                        }
                    });
                }
            }
        });
    }

    private void handleInspectedReport(final ClaudePackageInstaller.InstallReport report, final boolean quiet) {
        if (report == null) return;
        if (report.isMarketplace) {
            marketEntries.clear();
            marketEntries.addAll(report.marketplaceEntries);
            marketName = report.marketplaceName;
            marketLabel = report.marketplaceRepoLabel;
            marketSourceUrl = report.sourceUrl;
            currentTab = 2;
            detailItemId = null;
            saveMarketplaceCache();
            renderCurrent();
            toast("📚 Loaded \"" + marketName + "\" — " + marketEntries.size() + " plugins in Marketplace tab");
            return;
        }
        if (report.items.isEmpty() && report.pendingMcp.isEmpty()) {
            showResultDialog("Nothing found to install",
                    "No SKILL.md skills, commands/*.md, agents/*.md, or HTTP MCP servers were found in " + report.sourceLabel + ".\n\n"
                            + (report.skippedStdio.isEmpty() ? "" : ("Skipped " + report.skippedStdio.size() + " local stdio MCP servers (these run shell commands like npx rather than HTTP URLs):\n• " + android.text.TextUtils.join("\n• ", report.skippedStdio))),
                    null);
            return;
        }
        Set<String> remaining = unresolvedAfterSaved(report);
        if (remaining.isEmpty()) {
            finalizeReportAsync(report, new HashMap<String, String>(), quiet);
        } else {
            showEnvVarsDialog(report, remaining, quiet);
        }
    }

    private Set<String> unresolvedAfterSaved(ClaudePackageInstaller.InstallReport report) {
        Map<String, String> saved = connStore.getAllEnvSecrets();
        Set<String> rem = new TreeSet<String>(report.unresolvedVars);
        Set<String> toRemove = new HashSet<String>();
        for (String k : rem) {
            String v = saved.get(k);
            if (v != null && !v.trim().isEmpty()) toRemove.add(k);
        }
        rem.removeAll(toRemove);
        return rem;
    }

    private void showEnvVarsDialog(final ClaudePackageInstaller.InstallReport report, Set<String> vars, final boolean quiet) {
        final List<String> names = new ArrayList<String>(vars);
        final Map<String, EditText> fields = new LinkedHashMap<String, EditText>();

        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(8), dp(18), dp(4));
        TextView info = label("This plugin's .mcp.json uses environment variables for API tokens.\n\nEnter values to substitute into the saved MCP server config (or leave blank to fill in later).", LIGHT, 13);
        col.addView(info);
        for (String var : names) {
            TextView l = label(var, GOLD, 12);
            l.setTypeface(Typeface.MONOSPACE);
            col.addView(l);
            EditText et = new EditText(this);
            et.setSingleLine(true);
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            et.setTextColor(Color.WHITE);
            et.setHintTextColor(MUTED);
            String pre = connStore.getEnvSecret(var);
            if (pre.isEmpty() && var.toUpperCase(Locale.US).contains("GITHUB")) pre = connStore.getGitHubToken();
            if (!pre.isEmpty()) et.setText(pre);
            et.setHint("Paste " + var + " value…");
            col.addView(et);
            fields.put(var, et);
        }
        final CheckBox remember = new CheckBox(this);
        remember.setText("Remember tokens for other plugin installs");
        remember.setTextColor(LIGHT);
        remember.setChecked(true);
        col.addView(remember);
        sv.addView(col);

        new AlertDialog.Builder(this)
                .setTitle("API tokens needed (" + names.size() + ")")
                .setView(sv)
                .setPositiveButton("Install", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        Map<String, String> vals = new HashMap<String, String>();
                        for (Map.Entry<String, EditText> en : fields.entrySet()) {
                            String v = en.getValue().getText().toString().trim();
                            if (!v.isEmpty()) {
                                vals.put(en.getKey(), v);
                                if (remember.isChecked()) connStore.setEnvSecret(en.getKey(), v);
                            }
                        }
                        finalizeReportAsync(report, vals, quiet);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void finalizeReportAsync(final ClaudePackageInstaller.InstallReport report, final Map<String, String> vals, final boolean quiet) {
        final Map<String, String> savedSecrets = connStore.getAllEnvSecrets();
        runBg("Installing " + (report.sourceLabel.isEmpty() ? "plugin items" : report.sourceLabel) + "…", new Runnable() {
            public void run() {
                installer.finalizeInstall(report, vals, savedSecrets, skillStore, mcpBridge);
                final String summary = report.summaryText();
                runOnUiThreadSafe(new Runnable() {
                    public void run() {
                        renderCurrent();
                        if (quiet) toast("✅ " + report.skillsAdded + " new skills, " + report.skillsUpdated + " updated · " + report.commandsAdded + " cmds · " + report.agentsAdded + " agents · " + (report.mcpAdded + report.mcpUpdated) + " MCP servers");
                        else showResultDialog("Installed " + report.sourceLabel, summary, null);
                    }
                });
            }
        });
    }

    private void showPasteMarkdownDialog() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(8), dp(18), dp(4));

        final EditText nameEt = new EditText(this);
        nameEt.setHint("Skill or command name (used if frontmatter has no name)");
        nameEt.setTextColor(Color.WHITE);
        nameEt.setHintTextColor(MUTED);
        col.addView(nameEt);

        LinearLayout typeRow = new LinearLayout(this);
        typeRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] types = new String[]{"skill", "command", "agent"};
        final int[] sel = new int[]{0};
        final TextView[] chips = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            chips[i] = btn(types[i].toUpperCase(Locale.US), i == 0 ? GREEN : DARK_BTN, i == 0 ? Color.BLACK : LIGHT, -1);
            chips[i].setTextSize(11);
            chips[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    sel[0] = idx;
                    for (int j = 0; j < 3; j++) {
                        chips[j].setBackground(Ui.roundBg(j == sel[0] ? GREEN : DARK_BTN, 16, PluginsActivity.this));
                        chips[j].setTextColor(j == sel[0] ? Color.BLACK : LIGHT);
                    }
                }
            });
            typeRow.addView(chips[i]);
        }
        col.addView(typeRow);

        final EditText mdEt = new EditText(this);
        mdEt.setHint("Paste SKILL.md or command markdown here (YAML --- frontmatter optional)…");
        mdEt.setMinLines(6);
        mdEt.setGravity(Gravity.TOP);
        mdEt.setTextColor(Color.WHITE);
        mdEt.setHintTextColor(MUTED);
        mdEt.setTextSize(12);
        col.addView(mdEt);

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        new AlertDialog.Builder(this)
                .setTitle("Paste skill / command markdown")
                .setView(sv)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final String text = mdEt.getText().toString();
                        if (text.trim().isEmpty()) { toast("Paste markdown first"); return; }
                        final String name = nameEt.getText().toString().trim();
                        final String type = types[sel[0]];
                        runBg("Saving pasted markdown…", new Runnable() {
                            public void run() {
                                SkillItem item = installer.installPastedMarkdown(text, name, type, "Pasted by you");
                                final ClaudePackageInstaller.InstallReport rep = new ClaudePackageInstaller.InstallReport();
                                rep.sourceLabel = item.name;
                                rep.sourceUrl = item.sourceUrl;
                                rep.items.add(item);
                                installer.finalizeInstall(rep, new HashMap<String, String>(), connStore.getAllEnvSecrets(), skillStore, mcpBridge);
                                runOnUiThreadSafe(new Runnable() {
                                    public void run() {
                                        renderCurrent();
                                        toast("✅ Saved " + item.typeLabel() + " \"" + item.name + "\". Run with /skill " + item.name);
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ==================== TAB 1: CONNECTORS ====================

    private void renderConnectorsTab() {
        // GitHub card
        LinearLayout ghCard = cardBox();
        TextView ghTitle = label("🐙 GitHub Connector", GOLD, 17);
        ghTitle.setTypeface(null, Typeface.BOLD);
        ghCard.addView(ghTitle);

        String savedToken = connStore.getGitHubToken();
        String masked = savedToken.isEmpty() ? "Not saved — public read access only" : ("Saved token: ••••" + (savedToken.length() >= 4 ? savedToken.substring(savedToken.length() - 4) : ""));
        TextView st = label(masked + (connStore.getGitHubLogin().isEmpty() ? "" : "  (@ " + connStore.getGitHubLogin() + ")"), savedToken.isEmpty() ? MUTED : GREEN, 12);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.setMargins(0, dp(4), 0, dp(4));
        st.setLayoutParams(stlp);
        ghCard.addView(st);

        final EditText tokenEt = makeInput("Paste GitHub Personal Access Token (ghp_… or github_pat_…)", false);
        tokenEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ghCard.addView(tokenEt);

        List<TextView> tBtns = new ArrayList<TextView>();
        TextView saveTok = btn("Save & Test", GREEN, Color.BLACK, -1);
        saveTok.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            final String tok = tokenEt.getText().toString().trim();
            if (tok.isEmpty()) { toast("Paste a token first"); return; }
            connStore.setGitHubToken(tok);
            tokenEt.setText("");
            runBg("Testing GitHub token…", new Runnable() {
                public void run() {
                    final String out = connRunner.runGitHub("whoami");
                    runOnUiThreadSafe(new Runnable() {
                        public void run() {
                            refreshStatusBanner();
                            showResultDialog("GitHub connection test", out, null);
                            renderConnectorsTabRefreshBodyOnly();
                        }
                    });
                }
            });
        } });
        tBtns.add(saveTok);

        if (!savedToken.isEmpty()) {
            TextView clearTok = btn("Clear Token", DARK_BTN, RED, -1);
            clearTok.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                connStore.setGitHubToken("");
                connStore.applyTokenToClient();
                toast("GitHub token cleared");
                renderCurrent();
            } });
            tBtns.add(clearTok);
        }

        TextView ghMcpBtn = btn("Connect official GitHub MCP", DARK_BTN, GOLD, -1);
        ghMcpBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            addMcpPresetAsync("https://api.githubcopilot.com/mcp/", "GitHub Official MCP", "http", true);
        } });
        tBtns.add(ghMcpBtn);
        addWrappedButtons(ghCard, tBtns);

        TextView ghHint = label("Token guide: create a free token at github.com/settings/tokens (check 'repo' for private repos & write access). Your token is stored privately on this device and sent ONLY to github.com.", MUTED, 11);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(4), 0, dp(4));
        ghHint.setLayoutParams(hlp);
        ghCard.addView(ghHint);

        List<TextView> ghOps = new ArrayList<TextView>();
        ghOps.add(smallAction("My repos", DARK_BTN, LIGHT, new View.OnClickListener() { public void onClick(View v) { runGithubOpDialog("repos"); } }));
        ghOps.add(smallAction("Repo info", DARK_BTN, LIGHT, new View.OnClickListener() { public void onClick(View v) { showTextInput("Repo (owner/repo)", "e.g. anthropics/skills", new TextSubmit() { public void onSubmit(String t) { runGithubOpDialog("repo " + t); } }); } }));
        ghOps.add(smallAction("Issues", DARK_BTN, LIGHT, new View.OnClickListener() { public void onClick(View v) { showTextInput("List issues (owner/repo)", "e.g. xdguyissocoo/MyLocal", new TextSubmit() { public void onSubmit(String t) { runGithubOpDialog("issues " + t); } }); } }));
        ghOps.add(smallAction("Create issue", DARK_BTN, GOLD, new View.OnClickListener() { public void onClick(View v) { showCreateIssueDialog(); } }));
        ghOps.add(smallAction("Read file", DARK_BTN, LIGHT, new View.OnClickListener() { public void onClick(View v) { showTextInput("Read file — owner/repo path", "e.g. anthropics/skills skills/pdf/SKILL.md", new TextSubmit() { public void onSubmit(String t) { String[] parts = t.trim().split("\\s+"); if (parts.length < 2) { toast("Enter owner/repo and file path"); return; } runGithubOpDialog("read " + parts[0] + " " + t.trim().substring(parts[0].length()).trim()); } }); } }));
        ghOps.add(smallAction("PRs", DARK_BTN, LIGHT, new View.OnClickListener() { public void onClick(View v) { showTextInput("Pull requests (owner/repo)", "owner/repo", new TextSubmit() { public void onSubmit(String t) { runGithubOpDialog("prs " + t); } }); } }));
        ghOps.add(smallAction("Search repos", DARK_BTN, LIGHT, new View.OnClickListener() { public void onClick(View v) { showTextInput("Search GitHub repos", "e.g. android llm", new TextSubmit() { public void onSubmit(String t) { runGithubOpDialog("search_repos " + t); } }); } }));
        ghOps.add(smallAction("Command…", GREEN, Color.BLACK, new View.OnClickListener() { public void onClick(View v) { showTextInput("GitHub command (see /github help)", "e.g. repos octocat", new TextSubmit() { public void onSubmit(String t) { runGithubOpDialog(t); } }); } }));
        addWrappedButtons(ghCard, ghOps);
        bodyContainer.addView(ghCard);

        // Built-in connectors
        bodyContainer.addView(sectionTitle("Built-in Connectors (live data, no API key)"));
        for (CustomConnector c : connStore.listCustom()) {
            bodyContainer.addView(buildCustomConnectorCard(c, c.builtinKind != null && !c.builtinKind.isEmpty()));
        }

        // One-tap MCP presets
        LinearLayout mcpCard = cardBox();
        mcpCard.addView(sectionTitle("One-tap MCP Server Presets (by URL)"));
        mcpCard.addView(label("Add these real MCP servers to MyLocal's MCP connection in one tap. DeepWiki & Context7 work without an API key.", MUTED, 12));
        addMcpPresetRow(mcpCard, "DeepWiki (GitHub repo Q&A)", "https://mcp.deepwiki.com/mcp", false);
        addMcpPresetRow(mcpCard, "Context7 (latest library docs)", "https://mcp.context7.com/mcp", false);
        addMcpPresetRow(mcpCard, "GitHub Official MCP (repos/issues/code)", "https://api.githubcopilot.com/mcp/", true);
        addMcpPresetRow(mcpCard, "Hugging Face (models & Spaces)", "https://huggingface.co/mcp", false);
        bodyContainer.addView(mcpCard);

        // Custom REST connectors
        LinearLayout customHeader = cardBox();
        LinearLayout chRow = new LinearLayout(this);
        chRow.setOrientation(LinearLayout.HORIZONTAL);
        chRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView cht = label("Custom REST API Connectors", GREEN, 15);
        cht.setTypeface(null, Typeface.BOLD);
        cht.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        chRow.addView(cht);
        chRow.addView(smallAction(showConnectorForm ? "Close form" : "+ New Connector", showConnectorForm ? DARK_BTN : GREEN, showConnectorForm ? LIGHT : Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) {
                if (showConnectorForm && editConnectorId == null) showConnectorForm = false;
                else { showConnectorForm = true; editConnectorId = null; }
                renderCurrent();
            }
        }));
        customHeader.addView(chRow);
        customHeader.addView(label("Connect any REST API: put {input} where the query/input goes in the URL, headers, or JSON body. Try it from the card or /connector in chat.", MUTED, 12));
        customHeader.addView(smallAction("Restore default weather/wiki connectors", PANEL, MUTED, new View.OnClickListener() {
            public void onClick(View v) {
                ensureSeedPresent("builtin_weather");
                ensureSeedPresent("builtin_wikipedia");
                renderCurrent();
                toast("Default connectors restored");
            }
        }));
        bodyContainer.addView(customHeader);

        if (showConnectorForm) {
            bodyContainer.addView(buildConnectorFormCard(editConnectorId != null ? connStore.getCustom(editConnectorId) : null));
        }

        for (CustomConnector c : connStore.listCustom()) {
            if (c.builtinKind != null && !c.builtinKind.isEmpty()) continue; // built-ins already shown above
            bodyContainer.addView(buildCustomConnectorCard(c, false));
        }

        // Secrets / env vars store for plugins
        LinearLayout secCard = cardBox();
        secCard.addView(sectionTitle("Plugin API Tokens / Environment Secrets"));
        Map<String, String> secrets = connStore.getAllEnvSecrets();
        List<String> keys = new ArrayList<String>(new TreeSet<String>(secrets.keySet()));
        if (keys.isEmpty()) {
            secCard.addView(label("No extra secrets saved. When you install a plugin whose MCP server needs an API token (like GITHUB_PERSONAL_ACCESS_TOKEN or OPENAI_API_KEY), MyLocal asks once and can remember it here.", MUTED, 12));
        } else {
            for (final String k : keys) {
                String v = secrets.get(k);
                LinearLayout row = actionRow();
                TextView kv = label(k + "  =  " + (v == null || v.isEmpty() ? "(empty)" : ("••••" + (v.length() > 4 ? v.substring(v.length() - 4) : "…"))), LIGHT, 12);
                kv.setTypeface(Typeface.MONOSPACE);
                kv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                row.addView(kv);
                row.addView(smallAction("Edit", DARK_BTN, LIGHT, new View.OnClickListener() {
                    public void onClick(View v) { showSecretEditDialog(k); }
                }));
                row.addView(smallAction("✕", DARK_BTN, RED, new View.OnClickListener() {
                    public void onClick(View v) { connStore.setEnvSecret(k, ""); renderCurrent(); }
                }));
                secCard.addView(row);
            }
            secCard.addView(label("Note: after updating a token here, tap Reinstall on a plugin (or re-run its install) to write the new token into its MCP server headers.", MUTED, 11));
        }
        secCard.addView(smallAction("+ Add / Update Secret", DARK_BTN, GOLD, new View.OnClickListener() {
            public void onClick(View v) { showSecretEditDialog(""); }
        }));
        bodyContainer.addView(secCard);
    }

    private void renderConnectorsTabRefreshBodyOnly() {
        if (currentTab == 1 && !showConnectorForm) {
            bodyContainer.removeAllViews();
            renderConnectorsTab();
        }
    }

    private void ensureSeedPresent(String id) {
        if (connStore.getCustom(id) != null) return;
        CustomConnector c = new CustomConnector();
        if ("builtin_weather".equals(id)) {
            c.id = id; c.name = "Weather (Live)"; c.builtinKind = "weather";
            c.description = "Live weather from Open-Meteo — no key needed";
            c.urlTemplate = "https://api.open-meteo.com/v1/forecast"; c.method = "GET";
            c.triggerWords = "weather, temperature, forecast"; c.autoEnabled = true;
        } else {
            c.id = id; c.name = "Wikipedia"; c.builtinKind = "wikipedia";
            c.description = "Encyclopedia summaries from Wikipedia";
            c.urlTemplate = "https://en.wikipedia.org/api/rest_v1/page/summary/{input}"; c.method = "GET";
            c.triggerWords = "wikipedia, wiki"; c.autoEnabled = false;
        }
        connStore.saveCustom(c);
    }

    private void addMcpPresetRow(LinearLayout parent, String title, final String url, final boolean githubMcp) {
        LinearLayout row = actionRow();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        col.setLayoutParams(clp);
        col.addView(label(title, LIGHT, 13));
        col.addView(label(url, MUTED, 10));
        row.addView(col);

        boolean exists = false;
        for (McpServerConfig c : mcpManager.listServers()) if (c.url.equalsIgnoreCase(url)) exists = true;
        final boolean existsF = exists;
        row.addView(smallAction(exists ? "Connect" : "+ Add", exists ? DARK_BTN : GREEN, exists ? GREEN : Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) { addMcpPresetAsync(url, title, "auto", githubMcp); }
        }));
        parent.addView(row);
    }

    private void addMcpPresetAsync(final String url, final String name, final String transport, final boolean useGitHubToken) {
        String ghTok = useGitHubToken ? connStore.getGitHubToken() : "";
        if (useGitHubToken && ghTok.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("GitHub token recommended")
                    .setMessage("GitHub's official MCP server requires a GitHub token to authenticate.\n\nYou can still add it now and add a token later in Connectors, or cancel and paste your GitHub token above first.")
                    .setPositiveButton("Add anyway", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { doAddMcpPreset(url, name, transport, ""); }
                    })
                    .setNegativeButton("Cancel", null).show();
        } else {
            doAddMcpPreset(url, name, transport, ghTok);
        }
    }

    private void doAddMcpPreset(final String url, final String name, final String transport, final String token) {
        runBg("Connecting " + name + "…", new Runnable() {
            public void run() {
                McpServerConfig target = null;
                for (McpServerConfig c : mcpManager.listServers()) {
                    if (c.url.equalsIgnoreCase(url)) { target = c; break; }
                }
                McpServerConfig cfg = target != null ? target : new McpServerConfig();
                cfg.url = url;
                cfg.name = target != null ? target.name : name;
                cfg.transport = transport != null ? transport : "auto";
                cfg.enabled = true;
                if (!token.isEmpty()) cfg.authToken = token;
                final McpServerConfig saved = mcpManager.saveServer(cfg);
                final McpManager.ServerState st = mcpManager.connectNamedStateForId(saved.id);
                runOnUiThreadSafe(new Runnable() {
                    public void run() {
                        int toolCount = 0;
                        for (McpModels.ToolInfo t : mcpManager.getAllConnectedTools()) if (saved.id.equals(t.serverId)) toolCount++;
                        if (st.connected) {
                            showResultDialog("✅ Connected: " + name,
                                    "Server: " + st.serverName + "\nStatus: " + st.statusMessage + "\nTools available now: " + toolCount + "\n\nTry /mcp tools in chat, or @toolname, or run a plugin skill that uses it.", null);
                        } else {
                            showResultDialog("Saved — connection status: " + name,
                                    "Saved to MCP servers, but connecting right now returned:\n" + st.statusMessage + "\n\nOpen MCP settings for details or tap Connect again.", null);
                        }
                        if (currentTab == 1) renderCurrent();
                    }
                });
            }
        });
    }

    private LinearLayout buildCustomConnectorCard(final CustomConnector c, boolean isBuiltin) {
        LinearLayout card = cardBox();
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = label(c.name, Color.WHITE, 16);
        name.setTypeface(null, Typeface.BOLD);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(name);
        TextView st = label(c.enabled ? "Enabled" : "Disabled", c.enabled ? GREEN : MUTED, 12);
        head.addView(st);
        card.addView(head);

        card.addView(label(c.description, LIGHT, 12));
        TextView urlL = label(c.method + " " + c.urlTemplate, MUTED, 11);
        urlL.setTypeface(Typeface.MONOSPACE);
        urlL.setMaxLines(2);
        card.addView(urlL);

        LinearLayout r1 = actionRow();
        r1.addView(smallAction("▶ Run / Test", GREEN, Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) {
                String hint = "weather".equals(c.builtinKind) ? "e.g. London" : ("wikipedia".equals(c.builtinKind) ? "e.g. Photosynthesis" : "Input text for {input}");
                showTextInput("Run " + c.name, hint, new TextSubmit() {
                    public void onSubmit(final String text) {
                        runBg("Calling " + c.name + "…", new Runnable() {
                            public void run() {
                                final String out = connRunner.runCustom(c, text);
                                runOnUiThreadSafe(new Runnable() {
                                    public void run() { showResultDialog(c.name, out, null); }
                                });
                            }
                        });
                    }
                });
            }
        }));
        r1.addView(smallAction(c.enabled ? "Disable" : "Enable", DARK_BTN, c.enabled ? MUTED : GREEN, new View.OnClickListener() {
            public void onClick(View v) { c.enabled = !c.enabled; connStore.saveCustom(c); renderCurrent(); }
        }));
        if (isBuiltin) {
            r1.addView(smallAction(c.autoEnabled ? "Auto in chat: ON" : "Auto in chat: off", DARK_BTN, c.autoEnabled ? GOLD : MUTED, new View.OnClickListener() {
                public void onClick(View v) { c.autoEnabled = !c.autoEnabled; connStore.saveCustom(c); renderCurrent(); }
            }));
        } else {
            r1.addView(smallAction("Edit", DARK_BTN, LIGHT, new View.OnClickListener() {
                public void onClick(View v) { editConnectorId = c.id; showConnectorForm = true; renderCurrent(); }
            }));
            r1.addView(smallAction("Delete", DARK_BTN, RED, new View.OnClickListener() {
                public void onClick(View v) { connStore.deleteCustom(c.id); renderCurrent(); toast("Deleted connector"); }
            }));
        }
        card.addView(r1);
        return card;
    }

    private LinearLayout buildConnectorFormCard(CustomConnector existing) {
        LinearLayout card = cardBox();
        card.setBackground(Ui.roundBg(Color.parseColor("#1F2B28"), 12, this));
        TextView t = label(existing == null ? "New Custom REST Connector" : "Edit Connector: " + existing.name, GOLD, 15);
        t.setTypeface(null, Typeface.BOLD);
        card.addView(t);

        final EditText nameEt = makeInput("Name (e.g. My Search API)", false);
        if (existing != null) nameEt.setText(existing.name);
        card.addView(nameEt);

        final EditText descEt = makeInput("Description (what it does)", false);
        if (existing != null) descEt.setText(existing.description);
        card.addView(descEt);

        final EditText urlEt = makeInput("URL template — use {input}, e.g. https://api.example.com/search?q={input}", false);
        if (existing != null) urlEt.setText(existing.urlTemplate);
        card.addView(urlEt);

        final String[] methods = new String[]{"GET", "POST", "PUT", "PATCH"};
        final int[] mIdx = new int[]{0};
        if (existing != null) {
            for (int i = 0; i < methods.length; i++) if (methods[i].equalsIgnoreCase(existing.method)) mIdx[0] = i;
        }
        final LinearLayout mRow = actionRow();
        final TextView[] mBtns = new TextView[methods.length];
        for (int i = 0; i < methods.length; i++) {
            final int idx = i;
            mBtns[i] = smallAction(methods[i], i == mIdx[0] ? GREEN : DARK_BTN, i == mIdx[0] ? Color.BLACK : LIGHT, new View.OnClickListener() {
                public void onClick(View v) {
                    mIdx[0] = idx;
                    for (int j = 0; j < methods.length; j++) {
                        mBtns[j].setBackground(Ui.roundBg(j == mIdx[0] ? GREEN : DARK_BTN, 14, PluginsActivity.this));
                        mBtns[j].setTextColor(j == mIdx[0] ? Color.BLACK : LIGHT);
                    }
                }
            });
            mRow.addView(mBtns[i]);
        }
        card.addView(mRow);

        final EditText hdrEt = makeInput("Headers (one per line: Authorization: Bearer xyz)", true);
        if (existing != null) hdrEt.setText(existing.headers);
        card.addView(hdrEt);

        final EditText bodyEt = makeInput("Body template for POST/PUT (e.g. {\"query\": \"{input}\"}) — {input} is JSON-escaped", true);
        if (existing != null) bodyEt.setText(existing.bodyTemplate);
        card.addView(bodyEt);

        final EditText trigEt = makeInput("Trigger keywords for auto-run in chat (comma separated, optional)", false);
        if (existing != null) trigEt.setText(existing.triggerWords);
        card.addView(trigEt);

        final CheckBox autoBox = new CheckBox(this);
        autoBox.setText("Auto-trigger in chat when trigger keywords match");
        autoBox.setTextColor(LIGHT);
        autoBox.setChecked(existing != null && existing.autoEnabled);
        card.addView(autoBox);

        card.addView(smallAction("💾 Save Connector", GREEN, Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) {
                CustomConnector c = editConnectorId != null ? connStore.getCustom(editConnectorId) : new CustomConnector();
                if (c == null) c = new CustomConnector();
                c.name = nameEt.getText().toString().trim();
                c.description = descEt.getText().toString().trim();
                c.urlTemplate = urlEt.getText().toString().trim();
                c.method = methods[mIdx[0]];
                c.headers = hdrEt.getText().toString().trim();
                c.bodyTemplate = bodyEt.getText().toString();
                c.triggerWords = trigEt.getText().toString().trim();
                c.autoEnabled = autoBox.isChecked();
                c.enabled = true;
                if (c.name.isEmpty() || c.urlTemplate.isEmpty()) { toast("Name and URL template are required"); return; }
                connStore.saveCustom(c);
                showConnectorForm = false;
                editConnectorId = null;
                renderCurrent();
                toast("Saved connector: " + c.name);
            }
        }));
        return card;
    }

    private void showSecretEditDialog(final String initialKey) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(8), dp(18), dp(4));
        final EditText k = new EditText(this);
        k.setHint("Variable name (e.g. OPENAI_API_KEY)");
        k.setText(initialKey);
        k.setTextColor(Color.WHITE);
        k.setHintTextColor(MUTED);
        col.addView(k);
        final EditText v = new EditText(this);
        v.setHint("Secret / token value");
        v.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        v.setTextColor(Color.WHITE);
        v.setHintTextColor(MUTED);
        col.addView(v);
        new AlertDialog.Builder(this).setTitle("Save plugin secret")
                .setView(col)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String key = k.getText().toString().trim().toUpperCase(Locale.US).replaceAll("[^A-Z0-9_]", "_");
                        String val = v.getText().toString().trim();
                        if (key.isEmpty() || val.isEmpty()) { toast("Both name and value required"); return; }
                        connStore.setEnvSecret(key, val);
                        if (key.contains("GITHUB")) connStore.setGitHubToken(val);
                        renderCurrent();
                        toast("Saved secret " + key);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void showCreateIssueDialog() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(6), dp(18), dp(4));
        final EditText repo = new EditText(this);
        repo.setHint("owner/repo (e.g. octocat/Hello-World)");
        repo.setTextColor(Color.WHITE);
        col.addView(repo);
        final EditText title = new EditText(this);
        title.setHint("Issue title");
        title.setTextColor(Color.WHITE);
        col.addView(title);
        final EditText body = new EditText(this);
        body.setHint("Description (optional)");
        body.setMinLines(3);
        body.setGravity(Gravity.TOP);
        body.setTextColor(Color.WHITE);
        col.addView(body);
        new AlertDialog.Builder(this).setTitle("Create GitHub Issue")
                .setView(col)
                .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final String r = repo.getText().toString().trim();
                        final String t = title.getText().toString().trim().replace("\"", "");
                        final String b = body.getText().toString().trim().replace("\"", "'");
                        if (r.isEmpty() || t.isEmpty()) { toast("Repo and title required"); return; }
                        runGithubOpDialog("create_issue " + r + " " + t + " | " + b);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void runGithubOpDialog(String op) {
        final String cmd = op == null ? "" : op.trim();
        runBg("GitHub: " + (cmd.length() > 40 ? cmd.substring(0, 40) + "…" : cmd), new Runnable() {
            public void run() {
                final String out = connRunner.runGitHub(cmd);
                runOnUiThreadSafe(new Runnable() {
                    public void run() { showResultDialog("GitHub", out, null); }
                });
            }
        });
    }

    private void showTextInput(String title, String hint, final TextSubmit cb) {
        final EditText et = new EditText(this);
        et.setHint(hint);
        et.setSingleLine(true);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(MUTED);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(18), dp(10), dp(18), dp(4));
        wrap.addView(et);
        new AlertDialog.Builder(this).setTitle(title).setView(wrap)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { cb.onSubmit(et.getText().toString().trim()); }
                }).setNegativeButton("Cancel", null).show();
    }

    // ==================== TAB 2: MARKETPLACE ====================

    private void renderMarketplaceTab() {
        LinearLayout loadCard = cardBox();
        TextView h = label("🛒 Claude Plugin Marketplaces", GOLD, 17);
        h.setTypeface(null, Typeface.BOLD);
        loadCard.addView(h);
        loadCard.addView(label("Browse Claude Code marketplaces (.claude-plugin/marketplace.json) with per-plugin one-tap install of skills, slash commands, agents, and HTTP MCP servers. You can also load skill collections directly.", MUTED, 12));

        marketUrlInput = makeInput("owner/repo  or  https://github.com/owner/marketplace", false);
        loadCard.addView(marketUrlInput);

        List<TextView> presetBtns = new ArrayList<TextView>();
        presetBtns.add(smallAction("📚 Official Anthropic (300+)", GREEN, Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) { marketUrlInput.setText("anthropics/claude-plugins-official"); loadMarketplaceFromInput("anthropics/claude-plugins-official"); }
        }));
        presetBtns.add(smallAction("⚡ Claude Code plugins", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) { loadMarketplaceFromInput("anthropics/claude-code"); }
        }));
        presetBtns.add(smallAction("🧠 wshobson/agents (90+)", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) { loadMarketplaceFromInput("wshobson/agents"); }
        }));
        presetBtns.add(smallAction("🦸 Superpowers", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) { loadMarketplaceFromInput("obra/superpowers"); }
        }));
        presetBtns.add(smallAction("🧩 Anthropic Skills (20)", DARK_BTN, GOLD, new View.OnClickListener() {
            public void onClick(View v) { loadMarketplaceFromInput("anthropics/skills"); }
        }));
        addWrappedButtons(loadCard, presetBtns);

        TextView loadBtn = btn("🔍 Load Marketplace / Repo", GREEN, Color.BLACK, -1);
        loadBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            loadMarketplaceFromInput(marketUrlInput.getText().toString());
        } });
        loadCard.addView(loadBtn);

        TextView rateTip = label("Tip: Saving a GitHub token in the Connectors tab raises GitHub's API limit from 60 to 5,000 requests/hour, making big batch installs much more reliable.", MUTED, 11);
        loadCard.addView(rateTip);
        bodyContainer.addView(loadCard);

        if (marketEntries.isEmpty()) {
            bodyContainer.addView(emptyNote("No marketplace loaded yet.\n\nTap 'Official Anthropic' above to browse Anthropic's official plugin directory — github, pdf, playwright, context7, security plugins and hundreds more."));
            return;
        }

        LinearLayout catHeader = cardBox();
        TextView catTitle = label(marketName + "  (" + marketEntries.size() + " plugins)", Color.WHITE, 16);
        catTitle.setTypeface(null, Typeface.BOLD);
        catHeader.addView(catTitle);
        catHeader.addView(label("Source: " + marketLabel + (marketSourceUrl.isEmpty() ? "" : "\n" + marketSourceUrl), MUTED, 11));

        LinearLayout catActions = actionRow();
        catActions.addView(smallAction("↻ Refresh catalog", DARK_BTN, LIGHT, new View.OnClickListener() {
            public void onClick(View v) {
                if (marketSourceUrl != null && !marketSourceUrl.isEmpty()) loadMarketplaceFromInput(marketSourceUrl);
                else if (marketLabel != null && !marketLabel.isEmpty()) loadMarketplaceFromInput(marketLabel);
            }
        }));
        catActions.addView(smallAction("Install All Visible", GOLD, Color.BLACK, new View.OnClickListener() {
            public void onClick(View v) { confirmBatchInstall(filteredMarketEntries()); }
        }));
        catHeader.addView(catActions);

        marketSearchInput = makeInput("Filter plugins by name, description, or category…", false);
        marketSearchInput.setText(marketSearch);
        marketSearchInput.setSelection(marketSearchInput.getText().length());
        marketSearchInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                marketSearch = s.toString();
                renderMarketListOnly();
            }
            public void afterTextChanged(Editable s) {}
        });
        catHeader.addView(marketSearchInput);
        bodyContainer.addView(catHeader);

        marketListContainer = new LinearLayout(this);
        marketListContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.addView(marketListContainer);
        renderMarketListOnly();
    }

    private List<ClaudePackageInstaller.MarketplaceEntry> filteredMarketEntries() {
        List<ClaudePackageInstaller.MarketplaceEntry> out = new ArrayList<ClaudePackageInstaller.MarketplaceEntry>();
        String q = marketSearch == null ? "" : marketSearch.trim().toLowerCase(Locale.US);
        for (ClaudePackageInstaller.MarketplaceEntry e : marketEntries) {
            if (!q.isEmpty()) {
                String hay = (e.name + " " + e.description + " " + e.category + " " + e.locationSummary()).toLowerCase(Locale.US);
                boolean ok = true;
                for (String term : q.split("\\s+")) if (!hay.contains(term)) { ok = false; break; }
                if (!ok) continue;
            }
            out.add(e);
        }
        return out;
    }

    private void renderMarketListOnly() {
        if (marketListContainer == null) return;
        marketListContainer.removeAllViews();
        List<ClaudePackageInstaller.MarketplaceEntry> list = filteredMarketEntries();
        if (list.isEmpty()) {
            marketListContainer.addView(emptyNote("No marketplace plugins match \"" + marketSearch + "\"."));
            return;
        }
        for (final ClaudePackageInstaller.MarketplaceEntry e : list) {
            LinearLayout card = cardBox();
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            TextView name = label(e.name, Color.WHITE, 15);
            name.setTypeface(null, Typeface.BOLD);
            name.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            head.addView(name);
            if (e.category != null && !e.category.isEmpty()) head.addView(label(e.category, GOLD, 11));
            card.addView(head);

            if (e.description != null && !e.description.isEmpty()) {
                TextView d = label(e.description, LIGHT, 12);
                d.setMaxLines(3);
                card.addView(d);
            }
            card.addView(label(e.locationSummary(), MUTED, 10));

            if (e.installBlockedReason != null && !e.installBlockedReason.isEmpty()) {
                card.addView(label("Cannot auto-install: " + e.installBlockedReason, MUTED, 11));
            } else {
                LinearLayout row = actionRow();
                boolean installing = installingMarketNames.contains(e.name.toLowerCase(Locale.US));
                TextView inst = smallAction(installing ? "Installing…" : "⬇ Install Plugin", installing ? DARK_BTN : GREEN, installing ? MUTED : Color.BLACK, new View.OnClickListener() {
                    public void onClick(View v) { installSingleMarketplaceEntry(e); }
                });
                row.addView(inst);
                card.addView(row);
            }
            marketListContainer.addView(card);
        }
    }

    private void loadMarketplaceFromInput(final String input) {
        final String s = input == null ? "" : input.trim();
        if (s.isEmpty()) { toast("Enter a marketplace GitHub URL or owner/repo"); return; }
        connStore.applyTokenToClient();
        runBg("Loading " + s + "…", new Runnable() {
            public void run() {
                try {
                    final ClaudePackageInstaller.InstallReport rep = installer.inspectGitHub(gh, s, progressCb());
                    runOnUiThreadSafe(new Runnable() {
                        public void run() { handleInspectedReport(rep, false); }
                    });
                } catch (final Exception e) {
                    runOnUiThreadSafe(new Runnable() {
                        public void run() {
                            showResultDialog("Could not load marketplace / repo",
                                    "URL: " + s + "\n\nError: " + (e.getMessage() == null ? e.toString() : e.getMessage()), null);
                        }
                    });
                }
            }
        });
    }

    private void installSingleMarketplaceEntry(final ClaudePackageInstaller.MarketplaceEntry entry) {
        final String key = entry.name.toLowerCase(Locale.US);
        if (installingMarketNames.contains(key)) return;
        installingMarketNames.add(key);
        renderMarketListOnly();

        connStore.applyTokenToClient();
        runBg("Downloading plugin " + entry.name + "…", new Runnable() {
            public void run() {
                try {
                    final ClaudePackageInstaller.InstallReport rep = installer.loadMarketplaceEntryItems(gh, entry, progressCb());
                    runOnUiThreadSafe(new Runnable() {
                        public void run() {
                            installingMarketNames.remove(key);
                            if (currentTab == 2) renderMarketListOnly();
                            if (rep.items.isEmpty() && rep.pendingMcp.isEmpty()) {
                                toast("No skills/commands/HTTP MCP servers found in " + entry.name);
                                return;
                            }
                            // If it needs tokens we haven't saved, prompt (non-batch); otherwise finalize quietly
                            Set<String> remaining = unresolvedAfterSaved(rep);
                            if (!remaining.isEmpty()) {
                                handleInspectedReport(rep, true);
                            } else {
                                finalizeReportAsync(rep, new HashMap<String, String>(), true);
                            }
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThreadSafe(new Runnable() {
                        public void run() {
                            installingMarketNames.remove(key);
                            if (currentTab == 2) renderMarketListOnly();
                            showResultDialog("Could not install " + entry.name,
                                    "Source: " + entry.locationSummary() + "\n\nError: " + (e.getMessage() == null ? e.toString() : e.getMessage()), null);
                        }
                    });
                }
            }
        });
    }

    private void confirmBatchInstall(final List<ClaudePackageInstaller.MarketplaceEntry> targets) {
        List<ClaudePackageInstaller.MarketplaceEntry> installable = new ArrayList<ClaudePackageInstaller.MarketplaceEntry>();
        for (ClaudePackageInstaller.MarketplaceEntry e : targets) {
            if (e.installBlockedReason == null || e.installBlockedReason.isEmpty()) installable.add(e);
        }
        final List<ClaudePackageInstaller.MarketplaceEntry> list = installable;
        if (list.isEmpty()) { toast("No installable plugins in current filter"); return; }

        new AlertDialog.Builder(this)
                .setTitle("Install " + list.size() + " plugins?")
                .setMessage("This downloads and installs skills, slash commands, agents, and HTTP MCP servers from " + list.size() + " plugins in \"" + marketName + "\".\n\n• MCP servers are deduplicated by URL.\n• Saved GitHub/env tokens are filled in automatically; plugins needing other API keys are still installed (you can add tokens later and tap Install again on them).\n• Local shell (stdio) MCP servers like npx are skipped and listed in the final report.\n\nGitHub's unauthenticated API allows ~60 requests/hour — add a GitHub token in Connectors first for large batches.")
                .setPositiveButton("Install " + list.size(), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { runBatchInstall(list); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void runBatchInstall(final List<ClaudePackageInstaller.MarketplaceEntry> list) {
        connStore.applyTokenToClient();
        runBg("Installing plugins 0/" + list.size() + "…", new Runnable() {
            public void run() {
                int okPlugins = 0, failPlugins = 0;
                int totalSkills = 0, totalCmds = 0, totalAgents = 0, totalMcp = 0;
                List<String> failures = new ArrayList<String>();
                Map<String, String> savedSecrets = connStore.getAllEnvSecrets();
                Map<String, String> autoFilled = new HashMap<String, String>();

                // Pre-fill GitHub tokens into autoFilled from saved secrets (finalizeInstall also uses savedSecrets)
                for (int i = 0; i < list.size(); i++) {
                    ClaudePackageInstaller.MarketplaceEntry entry = list.get(i);
                    setProgressText("Installing " + entry.name + " (" + (i + 1) + "/" + list.size() + ")…");
                    try {
                        ClaudePackageInstaller.InstallReport rep = installer.loadMarketplaceEntryItems(gh, entry, null);
                        // Replace missing GITHUB vars from GitHub token if available
                        Map<String, String> envVals = new HashMap<String, String>();
                        String ghToken = connStore.getGitHubToken();
                        if (!ghToken.isEmpty()) {
                            envVals.put("GITHUB_TOKEN", ghToken);
                            envVals.put("GITHUB_PERSONAL_ACCESS_TOKEN", ghToken);
                        }
                        installer.finalizeInstall(rep, envVals, connStore.getAllEnvSecrets(), skillStore, mcpBridge);
                        okPlugins++;
                        totalSkills += rep.skillsAdded + rep.skillsUpdated;
                        totalCmds += rep.commandsAdded + rep.commandsUpdated;
                        totalAgents += rep.agentsAdded + rep.agentsUpdated;
                        totalMcp += rep.mcpAdded + rep.mcpUpdated;
                    } catch (Exception e) {
                        failPlugins++;
                        failures.add(entry.name + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                    }
                }
                setProgressText("");
                final String summary = "Batch install finished for \"" + marketName + "\":\n\n"
                        + "• Plugins succeeded: " + okPlugins + " (failed: " + failPlugins + ")\n"
                        + "• Skills installed/updated: " + totalSkills + "\n"
                        + "• Slash commands installed/updated: " + totalCmds + "\n"
                        + "• Agents installed/updated: " + totalAgents + "\n"
                        + "• MCP servers saved/updated (deduplicated by URL): " + totalMcp + "\n\n"
                        + "Tip: Type /plugins list or /skills in chat to use them, or open the Skills tab to run any skill.\n"
                        + (failures.isEmpty() ? "" : "\nFailed items (often GitHub rate limit — retry with a GitHub token in Connectors):\n• " + android.text.TextUtils.join("\n• ", failures.subList(0, Math.min(10, failures.size()))));
                runOnUiThreadSafe(new Runnable() {
                    public void run() {
                        renderCurrent();
                        showResultDialog("Batch install complete", summary, null);
                    }
                });
            }
        });
    }

    // ==================== Marketplace cache (persists last browsed catalog) ====================

    private File marketCacheFile() { return new File(getFilesDir(), "plugins/last_marketplace.json"); }

    private void saveMarketplaceCache() {
        try {
            JSONObject root = new JSONObject();
            root.put("name", marketName);
            root.put("label", marketLabel);
            root.put("sourceUrl", marketSourceUrl);
            JSONArray arr = new JSONArray();
            for (ClaudePackageInstaller.MarketplaceEntry e : marketEntries) {
                JSONObject o = new JSONObject();
                o.put("name", e.name);
                o.put("description", e.description);
                o.put("sourceRepo", e.sourceRepo);
                o.put("sourceRef", e.sourceRef);
                o.put("subPath", e.subPath);
                o.put("externalUrl", e.externalUrl);
                o.put("category", e.category);
                o.put("version", e.version);
                o.put("locationSummary", e.locationSummary());
                o.put("installBlockedReason", e.installBlockedReason == null ? "" : e.installBlockedReason);
                arr.put(o);
            }
            root.put("entries", arr);
            SkillStore.writeFileAtomic(marketCacheFile(), root.toString());
        } catch (Exception ignored) {}
    }

    private void loadMarketplaceCache() {
        File f = marketCacheFile();
        if (!f.exists()) return;
        try {
            JSONObject root = new JSONObject(SkillStore.readFileText(f));
            marketName = root.optString("name", "");
            marketLabel = root.optString("label", "");
            marketSourceUrl = root.optString("sourceUrl", "");
            JSONArray arr = root.optJSONArray("entries");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    ClaudePackageInstaller.MarketplaceEntry e = new ClaudePackageInstaller.MarketplaceEntry();
                    e.name = o.optString("name", "");
                    e.description = o.optString("description", "");
                    e.sourceRepo = o.optString("sourceRepo", "");
                    e.sourceRef = o.optString("sourceRef", "");
                    e.subPath = o.optString("subPath", "");
                    e.externalUrl = o.optString("externalUrl", "");
                    e.category = o.optString("category", "");
                    e.version = o.optString("version", "");
                    e.installBlockedReason = o.optString("installBlockedReason", "");
                    if (!e.name.isEmpty()) marketEntries.add(e);
                }
            }
        } catch (Exception ignored) {}
    }
}
