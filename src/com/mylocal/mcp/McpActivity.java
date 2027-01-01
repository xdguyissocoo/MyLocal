package com.mylocal.mcp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.*;

import com.mylocal.ai.LocalModelEngine;
import com.mylocal.ai.MainActivity;
import com.mylocal.ai.R;
import com.mylocal.ui.Ui;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.*;

public class McpActivity extends Activity {
    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int CARD = Color.parseColor("#1B2523");
    private final int GREEN = Color.parseColor("#3DDC97");
    private final int MUTED = Color.parseColor("#8AA39B");
    private final int BORDER = Color.parseColor("#24302E");

    private McpManager manager;
    private LocalModelEngine engine;
    private LinearLayout rootContainer, bodyContainer;
    private LinearLayout addFormContainer;
    private LinearLayout serverListContainer;
    private TextView statusBanner;

    private boolean showAddForm = true;
    private String selectedTransport = "auto";
    private boolean showAdvanced = false;

    private EditText urlInput, nameInput, tokenInput, headersInput;
    private LinearLayout advancedBox, transportRow;
    private TextView transportChipAuto, transportChipHttp, transportChipSse;
    private Button saveConnectBtn, testBtn;
    private TextView formStatusText;

    // Detail view state
    private String detailServerId = null;
    private int detailTab = 0; // 0 tools, 1 resources, 2 prompts


    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);

        manager = McpManager.get(this);
        String modelId = getIntent().getStringExtra("modelId");
        if (modelId == null || modelId.isEmpty()) modelId = new com.mylocal.ai.Store(this).getActiveModelId();
        engine = new LocalModelEngine(this, modelId);

        buildUi();

        String addUrl = getIntent().getStringExtra("add_url");
        if (addUrl != null && !addUrl.isEmpty()) {
            showAddForm = true;
            renderHome();
            urlInput.setText(McpManager.normalizeUrl(addUrl));
            urlInput.setSelection(urlInput.getText().length());
        } else {
            renderHome();
        }
        // Pre-warm enabled servers quietly when opening MCP screen
        manager.prewarmAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (engine != null) engine.load();
        if (detailServerId != null && bodyContainer != null) renderServerDetail();
        else if (serverListContainer != null) renderServerCards();
        if (statusBanner != null) refreshStatusBanner();
    }

    @Override
    public void onBackPressed() {
        if (detailServerId != null) {
            detailServerId = null;
            renderHome();
        } else {
            super.onBackPressed();
        }
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private TextView label(String text, int color, int sp) {
        TextView t = new TextView(this);
        t.setText(text);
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
        if (multiLine) {
            e.setMinLines(2);
            e.setMaxLines(5);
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
        return t;
    }

    private void buildUi() {
        rootContainer = new LinearLayout(this);
        rootContainer.setOrientation(LinearLayout.VERTICAL);
        rootContainer.setBackgroundColor(BG);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(10), dp(12), dp(10));
        top.setBackgroundColor(PANEL);

        TextView back = btn("←", PANEL, GREEN, -1);
        back.setTextSize(20);
        back.setPadding(dp(10), dp(6), dp(10), dp(6));
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onBackPressed(); }});
        top.addView(back);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tclp.setMargins(dp(8), 0, 0, 0);
        titleCol.setLayoutParams(tclp);
        TextView title = label("MCP Servers", Color.WHITE, 18);
        title.setTypeface(null, 1);
        titleCol.addView(title);
        statusBanner = label("Model Context Protocol · connect via URL", MUTED, 11);
        titleCol.addView(statusBanner);
        top.addView(titleCol);

        TextView chatBtn = btn("Chat", GREEN, Color.BLACK, -1);
        chatBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); }});
        top.addView(chatBtn);
        rootContainer.addView(top);

        ScrollView sv = new ScrollView(this);
        bodyContainer = new LinearLayout(this);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.setPadding(dp(12), dp(8), dp(12), dp(24));
        sv.addView(bodyContainer);
        rootContainer.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(rootContainer);
    }

    private void refreshStatusBanner() {
        List<McpServerConfig> list = manager.listServers();
        int conn = 0, tools = 0;
        for (McpServerConfig c : list) {
            McpManager.ServerState st = manager.getState(c.id);
            if (st.connected) { conn++; tools += st.tools.size(); }
        }
        statusBanner.setText(list.isEmpty() ? "Connect AI to MCP servers by URL"
                : conn + "/" + list.size() + " connected · " + tools + " live tools");
    }

    // ================= HOME VIEW =================

    private void renderHome() {
        detailServerId = null;
        bodyContainer.removeAllViews();

        // Add server toggle + form
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView toggleTitle = label("Connect a Server by URL", Color.WHITE, 16);
        toggleTitle.setTypeface(null, 1);
        toggleTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        toggleRow.addView(toggleTitle);
        TextView toggleBtn = btn(showAddForm ? "Hide" : "+ Add URL", showAddForm ? BORDER : GREEN, showAddForm ? Color.WHITE : Color.BLACK, -1);
        toggleBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showAddForm = !showAddForm; renderHome(); }});
        toggleRow.addView(toggleBtn);
        bodyContainer.addView(toggleRow);

        if (showAddForm) {
            bodyContainer.addView(buildAddForm(null));
        }

        // Settings card
        LinearLayout settings = cardBox();
        settings.addView(label("Chat Integration & Learning", GREEN, 13));
        final Switch autoSwitch = new Switch(this);
        autoSwitch.setText("Automatically use matching MCP tools when I chat");
        autoSwitch.setTextColor(Color.WHITE);
        autoSwitch.setTextSize(13);
        autoSwitch.setChecked(manager.isAutoToolsEnabled());
        autoSwitch.setPadding(0, dp(8), 0, dp(4));
        autoSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) { manager.setAutoToolsEnabled(isChecked); }
        });
        settings.addView(autoSwitch);

        final Switch learnSwitch = new Switch(this);
        learnSwitch.setText("Learn from MCP tool results automatically");
        learnSwitch.setTextColor(Color.WHITE);
        learnSwitch.setTextSize(13);
        learnSwitch.setChecked(manager.isLearnFromMcpEnabled());
        learnSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) { manager.setLearnFromMcpEnabled(isChecked); }
        });
        settings.addView(learnSwitch);
        bodyContainer.addView(settings);

        // Server list header + connect all
        LinearLayout listHeader = new LinearLayout(this);
        listHeader.setOrientation(LinearLayout.HORIZONTAL);
        listHeader.setGravity(Gravity.CENTER_VERTICAL);
        listHeader.setPadding(0, dp(8), 0, 0);
        TextView sh = label("Saved Servers", Color.WHITE, 16);
        sh.setTypeface(null, 1);
        sh.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        listHeader.addView(sh);
        TextView connectAll = btn("Connect All", BORDER, GREEN, -1);
        connectAll.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            toast("Connecting to enabled servers…");
            manager.connectAllEnabledAsync(new McpManager.ConnectCb() {
                public void onResult(boolean ok, String message, McpManager.ServerState state) {
                    toast(message);
                    refreshStatusBanner();
                    renderServerCards();
                }
            });
        }});
        listHeader.addView(connectAll);
        bodyContainer.addView(listHeader);

        serverListContainer = new LinearLayout(this);
        serverListContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.addView(serverListContainer);
        renderServerCards();

        // Chat quick tips
        TextView tips = label("Chat shortcuts:\n• @toolname args — run any MCP tool in chat (e.g. @get_weather Paris)\n• /mcp — status & servers · /mcp tools — list tools\n• /mcp add https://… — add & connect right from chat\n• /mcp call <tool> <args or JSON> — run a tool explicitly", MUTED, 12);
        tips.setPadding(dp(4), dp(12), dp(4), dp(10));
        bodyContainer.addView(tips);
        refreshStatusBanner();
    }

    private LinearLayout buildAddForm(final McpServerConfig editExisting) {
        addFormContainer = cardBox();
        addFormContainer.addView(label(editExisting == null ? "Add MCP Server URL" : "Edit Server", GREEN, 14));

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        urlInput = makeInput("https://example.com/mcp  or  http://192.168.x.x:8000/sse", false);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        urlRow.addView(urlInput, ulp);
        TextView pasteBtn = btn("Paste", BORDER, GREEN, -1);
        pasteBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                    if (cs != null) { urlInput.setText(cs.toString().trim()); toast("URL pasted"); return; }
                }
                toast("Clipboard is empty");
            } catch (Exception e) { toast("Cannot read clipboard"); }
        }});
        urlRow.addView(pasteBtn);
        addFormContainer.addView(urlRow);

        nameInput = makeInput("Optional name (e.g. GitHub, Home Assistant, Local Server)", false);
        addFormContainer.addView(nameInput);

        transportRow = new LinearLayout(this);
        transportRow.setOrientation(LinearLayout.HORIZONTAL);
        transportRow.addView(label("Transport:  ", MUTED, 12));
        transportChipAuto = btn("Auto", GREEN, Color.BLACK, -1);
        transportChipHttp = btn("HTTP", BORDER, Color.WHITE, -1);
        transportChipSse = btn("SSE", BORDER, Color.WHITE, -1);
        View.OnClickListener tClick = new View.OnClickListener() { public void onClick(View v) {
            if (v == transportChipAuto) selectedTransport = "auto";
            else if (v == transportChipHttp) selectedTransport = "http";
            else selectedTransport = "sse";
            refreshTransportChips();
        }};
        transportChipAuto.setOnClickListener(tClick);
        transportChipHttp.setOnClickListener(tClick);
        transportChipSse.setOnClickListener(tClick);
        transportRow.addView(transportChipAuto);
        transportRow.addView(transportChipHttp);
        transportRow.addView(transportChipSse);
        addFormContainer.addView(transportRow);

        TextView advToggle = btn("Authentication & Headers (optional) ▾", PANEL, MUTED, -1);
        advToggle.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        advToggle.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showAdvanced = !showAdvanced; advancedBox.setVisibility(showAdvanced ? View.VISIBLE : View.GONE); }});
        addFormContainer.addView(advToggle);

        advancedBox = new LinearLayout(this);
        advancedBox.setOrientation(LinearLayout.VERTICAL);
        advancedBox.setVisibility(showAdvanced ? View.VISIBLE : View.GONE);
        tokenInput = makeInput("Bearer token (or full Authorization value)", false);
        tokenInput.setSingleLine(true);
        headersInput = makeInput("Custom headers, one per line: Key: Value", true);
        advancedBox.addView(tokenInput);
        advancedBox.addView(headersInput);
        addFormContainer.addView(advancedBox);

        formStatusText = label("", MUTED, 12);
        formStatusText.setPadding(0, dp(6), 0, dp(2));
        addFormContainer.addView(formStatusText);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        saveConnectBtn = (Button) makeButtonView("Save & Connect", GREEN, Color.BLACK);
        testBtn = (Button) makeButtonView("Test Connection", BORDER, Color.WHITE);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        b1.setMargins(0, dp(4), dp(4), 0);
        saveConnectBtn.setLayoutParams(b1);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        b2.setMargins(dp(4), dp(4), 0, 0);
        testBtn.setLayoutParams(b2);

        saveConnectBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onSaveAndConnect(editExisting); }});
        testBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onTestConfig(editExisting); }});
        actionRow.addView(saveConnectBtn);
        actionRow.addView(testBtn);
        addFormContainer.addView(actionRow);

        if (editExisting != null) {
            urlInput.setText(editExisting.url);
            nameInput.setText(editExisting.name);
            selectedTransport = editExisting.transport == null ? "auto" : editExisting.transport;
            tokenInput.setText(editExisting.authToken);
            headersInput.setText(editExisting.customHeaders);
            refreshTransportChips();
        }
        return addFormContainer;
    }

    private Button makeButtonView(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setTypeface(null, 1);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setBackground(Ui.roundBg(bg, 18, this));
        return b;
    }

    private void refreshTransportChips() {
        if (transportChipAuto == null) return;
        styleChip(transportChipAuto, "auto".equals(selectedTransport));
        styleChip(transportChipHttp, "http".equals(selectedTransport));
        styleChip(transportChipSse, "sse".equals(selectedTransport));
    }

    private void styleChip(TextView chip, boolean active) {
        chip.setBackground(Ui.roundBg(active ? GREEN : BORDER, 14, this));
        chip.setTextColor(active ? Color.BLACK : Color.WHITE);
    }

    private McpServerConfig configFromForm(McpServerConfig editExisting) {
        String url = urlInput.getText().toString().trim();
        String name = nameInput.getText().toString().trim();
        String token = tokenInput.getText().toString().trim();
        String hdrs = headersInput.getText().toString().trim();
        if (editExisting != null) {
            editExisting.url = McpManager.normalizeUrl(url);
            editExisting.name = name.isEmpty() ? (editExisting.name == null ? "MCP Server" : editExisting.name) : name;
            editExisting.transport = selectedTransport;
            editExisting.authToken = token;
            editExisting.customHeaders = hdrs;
            editExisting.enabled = true;
            return editExisting;
        }
        McpServerConfig cfg = new McpServerConfig();
        cfg.url = McpManager.normalizeUrl(url);
        cfg.name = name.isEmpty() ? "MCP Server" : name;
        cfg.transport = selectedTransport;
        cfg.authToken = token;
        cfg.customHeaders = hdrs;
        cfg.enabled = true;
        return cfg;
    }

    private void onSaveAndConnect(final McpServerConfig editExisting) {
        String rawUrl = urlInput.getText().toString().trim();
        if (!McpManager.isValidHttpUrl(rawUrl)) {
            toast("Enter a valid http:// or https:// URL");
            urlInput.requestFocus();
            return;
        }
        final McpServerConfig cfg = manager.saveServer(configFromForm(editExisting));
        saveConnectBtn.setEnabled(false);
        testBtn.setEnabled(false);
        formStatusText.setTextColor(MUTED);
        formStatusText.setText("Connecting to " + cfg.shortUrl() + " …");
        refreshStatusBanner();

        manager.connectAsync(cfg.id, new McpManager.ConnectCb() {
            public void onResult(boolean ok, String message, McpManager.ServerState state) {
                if (isFinishing()) return;
                saveConnectBtn.setEnabled(true);
                testBtn.setEnabled(true);
                formStatusText.setTextColor(ok ? GREEN : Color.parseColor("#FF8A80"));
                formStatusText.setText((ok ? "✓ " : "✕ ") + message);
                refreshStatusBanner();
                if (ok && detailServerId == null) {
                    detailServerId = cfg.id;
                    detailTab = 0;
                    renderServerDetail();
                } else {
                    renderServerCards();
                }
            }
        });
    }

    private void onTestConfig(final McpServerConfig editExisting) {
        String rawUrl = urlInput.getText().toString().trim();
        if (!McpManager.isValidHttpUrl(rawUrl)) {
            toast("Enter a valid http:// or https:// URL");
            return;
        }
        final McpServerConfig cfg = configFromForm(editExisting);
        cfg.url = McpManager.normalizeUrl(rawUrl);
        testBtn.setEnabled(false);
        saveConnectBtn.setEnabled(false);
        formStatusText.setTextColor(MUTED);
        formStatusText.setText("Testing connection to " + cfg.shortUrl() + " (trying HTTP/SSE as needed)…");
        manager.testConfigAsync(cfg, new McpManager.ConnectCb() {
            public void onResult(boolean ok, String message, McpManager.ServerState state) {
                if (isFinishing()) return;
                testBtn.setEnabled(true);
                saveConnectBtn.setEnabled(true);
                formStatusText.setTextColor(ok ? GREEN : Color.parseColor("#FF8A80"));
                formStatusText.setText((ok ? "✓ " : "✕ ") + message);
            }
        });
    }

    private void renderServerCards() {
        if (serverListContainer == null || detailServerId != null) return;
        serverListContainer.removeAllViews();
        List<McpServerConfig> list = manager.listServers();
        if (list.isEmpty()) {
            TextView empty = label("No MCP servers saved yet. Paste a server URL above and tap Save & Connect.\n\nWorks with local servers (http://192.168.x.x:port/mcp) and public HTTPS MCP servers (…/mcp or …/sse).", MUTED, 13);
            empty.setPadding(dp(6), dp(14), dp(6), dp(14));
            serverListContainer.addView(empty);
            return;
        }
        for (final McpServerConfig cfg : list) {
            final McpManager.ServerState st = manager.getState(cfg.id);
            LinearLayout box = cardBox();

            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView dot = label(st.connected ? "● " : "○ ", st.connected ? GREEN : MUTED, 15);
            topRow.addView(dot);
            TextView name = label(cfg.name, Color.WHITE, 15);
            name.setTypeface(null, 1);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            name.setLayoutParams(nlp);
            topRow.addView(name);
            if (!cfg.enabled) topRow.addView(label("disabled", Color.parseColor("#FFCC80"), 11));
            box.addView(topRow);

            TextView urlTv = label(cfg.url, MUTED, 12);
            urlTv.setPadding(0, dp(3), 0, 0);
            box.addView(urlTv);

            TextView statusTv = label(st.statusMessage, st.connected ? GREEN : (st.statusMessage.startsWith("Error:") ? Color.parseColor("#FF8A80") : MUTED), 12);
            statusTv.setPadding(0, dp(5), 0, dp(6));
            box.addView(statusTv);

            LinearLayout btnRow1 = new LinearLayout(this);
            btnRow1.setOrientation(LinearLayout.HORIZONTAL);
            TextView openBtn = btn(st.connected ? "Tools & Data (" + st.tools.size() + ")" : "Open", st.connected ? GREEN : BORDER, st.connected ? Color.BLACK : Color.WHITE, 1);
            openBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                detailServerId = cfg.id;
                detailTab = 0;
                renderServerDetail();
            }});
            TextView connBtn = btn(st.connected ? "Reconnect" : "Connect", BORDER, GREEN, 1);
            connBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                st.statusMessage = "Connecting…";
                renderServerCards();
                manager.connectAsync(cfg.id, new McpManager.ConnectCb() {
                    public void onResult(boolean ok, String message, McpManager.ServerState state) {
                        toast(message);
                        if (detailServerId != null) renderServerDetail(); else { refreshStatusBanner(); renderServerCards(); }
                    }
                });
            }});
            TextView discBtn = btn("Disconnect", BORDER, Color.WHITE, 1);
            discBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                manager.disconnectAsync(cfg.id, new McpManager.VoidCb() { public void run() { refreshStatusBanner(); renderServerCards(); toast("Disconnected " + cfg.name); }});
            }});
            btnRow1.addView(openBtn);
            btnRow1.addView(connBtn);
            btnRow1.addView(discBtn);
            box.addView(btnRow1);

            LinearLayout btnRow2 = new LinearLayout(this);
            btnRow2.setOrientation(LinearLayout.HORIZONTAL);
            TextView enableBtn = btn(cfg.enabled ? "Enabled ✓ (tap to disable)" : "Enable", PANEL, cfg.enabled ? GREEN : MUTED, 2);
            enableBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                McpServerConfig cur = manager.getServer(cfg.id);
                if (cur != null) { cur.enabled = !cur.enabled; manager.saveServer(cur); renderServerCards(); }
            }});
            TextView editBtn = btn("Edit", PANEL, Color.WHITE, 1);
            editBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showEditServerDialog(cfg.id); }});
            TextView delBtn = btn("Delete", Color.parseColor("#3A2222"), Color.WHITE, 1);
            delBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                new AlertDialog.Builder(McpActivity.this).setTitle("Delete MCP server?")
                    .setMessage("Remove " + cfg.name + " (" + cfg.url + ") from MyLocal?")
                    .setPositiveButton("Delete", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                        manager.deleteServer(cfg.id); refreshStatusBanner(); renderServerCards();
                    }})
                    .setNegativeButton("Cancel", null).show();
            }});
            btnRow2.addView(enableBtn);
            btnRow2.addView(editBtn);
            btnRow2.addView(delBtn);
            box.addView(btnRow2);

            serverListContainer.addView(box);
        }
        refreshStatusBanner();
    }

    private void showEditServerDialog(String serverId) {
        final McpServerConfig cfg = manager.getServer(serverId);
        if (cfg == null) return;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(4), dp(16), 0);
        final EditText nameEt = makeInput("Server name", false);
        nameEt.setText(cfg.name);
        final EditText urlEt = makeInput("Server URL", false);
        urlEt.setText(cfg.url);
        final EditText tokenEt = makeInput("Bearer token (optional)", false);
        tokenEt.setText(cfg.authToken);
        final EditText hdrEt = makeInput("Headers Key: Value", true);
        hdrEt.setText(cfg.customHeaders);
        wrap.addView(nameEt); wrap.addView(urlEt); wrap.addView(tokenEt); wrap.addView(hdrEt);
        new AlertDialog.Builder(this).setTitle("Edit " + cfg.name).setView(wrap)
            .setPositiveButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                cfg.name = nameEt.getText().toString().trim();
                if (cfg.name.isEmpty()) cfg.name = "MCP Server";
                cfg.url = urlEt.getText().toString().trim();
                cfg.authToken = tokenEt.getText().toString().trim();
                cfg.customHeaders = hdrEt.getText().toString().trim();
                manager.saveServer(cfg);
                renderServerCards();
                toast("Saved. Reconnect to apply URL changes.");
            }})
            .setNegativeButton("Cancel", null).show();
    }

    // ================= SERVER DETAIL VIEW =================

    private void renderServerDetail() {
        bodyContainer.removeAllViews();
        final McpServerConfig cfg = manager.getServer(detailServerId);
        if (cfg == null) { renderHome(); return; }
        final McpManager.ServerState st = manager.getState(detailServerId);

        TextView backLink = btn("← Back to all servers", PANEL, GREEN, -1);
        backLink.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        backLink.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { detailServerId = null; renderHome(); }});
        bodyContainer.addView(backLink);

        LinearLayout head = cardBox();
        head.addView(label(cfg.name, Color.WHITE, 18));
        TextView u = label(cfg.url, MUTED, 12);
        u.setPadding(0, dp(3), 0, 0);
        head.addView(u);
        TextView info = label(st.statusMessage + (st.protocolVersion.isEmpty() ? "" : "\nProtocol: " + st.protocolVersion), st.connected ? GREEN : MUTED, 12);
        info.setPadding(0, dp(6), 0, dp(4));
        head.addView(info);

        LinearLayout hb = new LinearLayout(this);
        hb.setOrientation(LinearLayout.HORIZONTAL);
        TextView refreshBtn = btn("Refresh", BORDER, GREEN, 1);
        refreshBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            toast("Refreshing from " + cfg.name + "…");
            McpManager.ServerState cur = manager.getState(cfg.id);
            cur.statusMessage = "Refreshing…";
            manager.disconnectSync(cfg.id);
            manager.connectAsync(cfg.id, new McpManager.ConnectCb() {
                public void onResult(boolean ok, String message, McpManager.ServerState state) {
                    if (!isFinishing()) { toast(message); renderServerDetail(); }
                }
            });
        }});
        TextView chatUseBtn = btn("Use in Chat", GREEN, Color.BLACK, 1);
        chatUseBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); }});
        hb.addView(refreshBtn);
        hb.addView(chatUseBtn);
        head.addView(hb);
        bodyContainer.addView(head);

        // Tabs
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"Tools (" + st.tools.size() + ")", "Resources (" + st.resources.size() + ")", "Prompts (" + st.prompts.size() + ")"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = btn(names[i], idx == detailTab ? GREEN : BORDER, idx == detailTab ? Color.BLACK : Color.WHITE, 1);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { detailTab = idx; renderServerDetail(); }});
            tabs.addView(t);
        }
        bodyContainer.addView(tabs);

        if (!st.connected) {
            TextView notConn = label("Server is not connected.\n" + st.statusMessage + "\n\nTap Refresh above to connect.", MUTED, 13);
            notConn.setPadding(dp(8), dp(20), dp(8), dp(20));
            bodyContainer.addView(notConn);
            Button connNow = makeButtonView("Connect Now", GREEN, Color.BLACK);
            bodyContainer.addView(connNow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            connNow.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                manager.connectAsync(cfg.id, new McpManager.ConnectCb() {
                    public void onResult(boolean ok, String message, McpManager.ServerState state) {
                        toast(message); if (!isFinishing()) renderServerDetail();
                    }
                });
            }});
            return;
        }

        if (detailTab == 0) {
            if (st.tools.isEmpty()) { bodyContainer.addView(emptyNote("This server has no MCP tools (or tools/list is not supported).")); return; }
            for (final McpModels.ToolInfo tool : st.tools) {
                LinearLayout box = cardBox();
                LinearLayout tr = new LinearLayout(this);
                tr.setOrientation(LinearLayout.HORIZONTAL);
                tr.setGravity(Gravity.CENTER_VERTICAL);
                TextView nm = label(tool.name, GREEN, 15);
                nm.setTypeface(null, 1);
                nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                tr.addView(nm);
                tr.addView(label(tool.isReadOnlyOrSafe() ? "read-only/safe" : "action tool", MUTED, 10));
                box.addView(tr);
                if (tool.description != null && !tool.description.isEmpty()) {
                    TextView d = label(tool.description, Color.parseColor("#DCE8E3"), 12);
                    d.setPadding(0, dp(4), 0, 0);
                    box.addView(d);
                }
                TextView ps = label("Params: " + tool.paramSummary(), MUTED, 11);
                ps.setPadding(0, dp(5), 0, dp(6));
                box.addView(ps);
                TextView run = btn("Run Tool ▶", GREEN, Color.BLACK, -1);
                run.setGravity(Gravity.CENTER);
                run.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showToolRunnerDialog(tool); }});
                box.addView(run);
                box.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showToolRunnerDialog(tool); }});
                bodyContainer.addView(box);
            }
        } else if (detailTab == 1) {
            if (st.resources.isEmpty()) { bodyContainer.addView(emptyNote("This server exposes no resources.")); return; }
            for (final McpModels.ResourceInfo r : st.resources) {
                LinearLayout box = cardBox();
                TextView nm = label(r.name, Color.WHITE, 15);
                nm.setTypeface(null, 1);
                box.addView(nm);
                TextView uri = label(r.uri + (r.mimeType.isEmpty() ? "" : " · " + r.mimeType), MUTED, 11);
                uri.setPadding(0, dp(3), 0, 0);
                box.addView(uri);
                if (r.description != null && !r.description.isEmpty()) box.addView(label(r.description, Color.parseColor("#DCE8E3"), 12));
                LinearLayout row = new LinearLayout(this);
                TextView readBtn = btn("Read Resource", GREEN, Color.BLACK, 1);
                readBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    toast("Reading " + r.uri + "…");
                    manager.readResourceAsync(r.serverId, r.uri, new McpManager.TextCb() {
                        public void onResult(boolean ok, String text) {
                            if (!isFinishing()) showResultDialog("Resource: " + r.name, r.name + " (" + r.uri + ")", text, ok, new ArrayList<String>(), r.name + " — resource content");
                        }
                    });
                }});
                row.addView(readBtn);
                box.addView(row);
                bodyContainer.addView(box);
            }
        } else {
            if (st.prompts.isEmpty()) { bodyContainer.addView(emptyNote("This server exposes no prompts.")); return; }
            for (final McpModels.PromptInfo p : st.prompts) {
                LinearLayout box = cardBox();
                TextView nm = label(p.name, GREEN, 15);
                nm.setTypeface(null, 1);
                box.addView(nm);
                if (p.description != null && !p.description.isEmpty()) box.addView(label(p.description, Color.parseColor("#DCE8E3"), 12));
                box.addView(label("Arguments: " + p.argumentsSummary(), MUTED, 11));
                TextView getBtn = btn("Get Prompt ▶", GREEN, Color.BLACK, -1);
                getBtn.setGravity(Gravity.CENTER);
                getBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showPromptDialog(p); }});
                box.addView(getBtn);
                bodyContainer.addView(box);
            }
        }
        refreshStatusBanner();
    }

    private TextView emptyNote(String s) {
        TextView t = label(s, MUTED, 13);
        t.setPadding(dp(8), dp(20), dp(8), dp(20));
        return t;
    }

    // ================= TOOL RUNNER =================

    private void showToolRunnerDialog(final McpModels.ToolInfo tool) {
        final AlertDialog dialog = new AlertDialog.Builder(this).create();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setMinimumWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.84));
        root.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.setBackground(Ui.roundBg(PANEL, 14, this));

        TextView title = label("Run " + tool.name, GREEN, 17);
        title.setTypeface(null, 1);
        root.addView(title);
        TextView srv = label("Server: " + tool.serverName, MUTED, 11);
        srv.setPadding(0, dp(2), 0, dp(6));
        root.addView(srv);

        if (tool.description != null && !tool.description.isEmpty()) {
            root.addView(label(tool.description, Color.parseColor("#DCE8E3"), 12));
        }

        final LinearLayout formBox = new LinearLayout(this);
        formBox.setOrientation(LinearLayout.VERTICAL);
        final ScrollView formScroll = new ScrollView(this);
        formScroll.addView(formBox);
        int formH = Math.min(dp(260), Math.max(dp(110), (int) (getResources().getDisplayMetrics().heightPixels * 0.32)));
        LinearLayout.LayoutParams fslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, formH);
        fslp.setMargins(0, dp(6), 0, dp(6));
        root.addView(formScroll, fslp);

        final Map<String, View> fieldMap = new LinkedHashMap<String, View>();
        JSONObject props = tool.properties();
        List<String> req = tool.requiredParams();
        if (props != null) {
            Iterator<String> it = props.keys();
            while (it.hasNext()) {
                String key = it.next();
                JSONObject ps = props.optJSONObject(key);
                String type = ps != null ? ps.optString("type", "string") : "string";
                String desc = ps != null ? ps.optString("description", "") : "";
                JSONArray enumArr = ps != null ? ps.optJSONArray("enum") : null;

                String labText = key + " (" + type + (req.contains(key) ? ", required" : "") + ")";
                TextView lab = label(labText, GREEN, 12);
                lab.setPadding(0, dp(6), 0, dp(2));
                formBox.addView(lab);
                if (desc != null && !desc.isEmpty()) formBox.addView(label(desc, MUTED, 11));

                if (enumArr != null && enumArr.length() > 0) {
                    Spinner sp = new Spinner(this);
                    List<String> items = new ArrayList<String>();
                    for (int i = 0; i < enumArr.length(); i++) items.add(String.valueOf(enumArr.opt(i)));
                    ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items);
                    sp.setAdapter(ad);
                    sp.setBackground(Ui.roundBg(CARD, 8, this));
                    fieldMap.put(key, sp);
                    formBox.addView(sp);
                } else {
                    EditText et = new EditText(this);
                    String placeholder = type.equals("object") ? "{ ...json... }" : (type.equals("array") ? "a, b, c  or [json]" : "Enter " + key);
                    et.setHint(placeholder);
                    et.setHintTextColor(Color.parseColor("#5C756E"));
                    et.setTextColor(Color.WHITE);
                    et.setTextSize(14);
                    et.setBackgroundResource(R.drawable.bg_input);
                    et.setPadding(dp(10), dp(8), dp(10), dp(8));
                    et.setSingleLine(true);
                    if (ps != null && ps.has("default")) {
                        try { et.setText(String.valueOf(ps.opt("default"))); } catch (Exception ignored) {}
                    }
                    fieldMap.put(key, et);
                    formBox.addView(et);
                }
            }
        }

        final LinearLayout jsonBox = new LinearLayout(this);
        jsonBox.setOrientation(LinearLayout.VERTICAL);
        jsonBox.setVisibility(View.GONE);
        final EditText rawJsonEt = makeInput("{\"key\": \"value\"}", true);
        rawJsonEt.setMinLines(5);
        jsonBox.addView(label("Arguments as JSON:", MUTED, 11));
        jsonBox.addView(rawJsonEt);
        root.addView(jsonBox);

        final boolean[] jsonMode = {false};
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView modeBtn = btn("Use Raw JSON instead", BORDER, GREEN, -1);
        modeBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (!jsonMode[0]) {
                JSONObject built = buildArgsFromForm(tool, fieldMap);
                try { rawJsonEt.setText(built.toString(2)); } catch (Exception e) { rawJsonEt.setText(built.toString()); }
                formScroll.setVisibility(View.GONE);
                jsonBox.setVisibility(View.VISIBLE);
                modeBtn.setText("Back to Form");
            } else {
                formScroll.setVisibility(View.VISIBLE);
                jsonBox.setVisibility(View.GONE);
                modeBtn.setText("Use Raw JSON instead");
            }
            jsonMode[0] = !jsonMode[0];
        }});
        toggleRow.addView(modeBtn);
        root.addView(toggleRow);

        final ProgressBar progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        final TextView resultStatus = label("", MUTED, 12);
        root.addView(resultStatus);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        final TextView runBtn = btn("Run Tool", GREEN, Color.BLACK, 1);
        TextView cancelBtn = btn("Close", BORDER, Color.WHITE, 1);
        cancelBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dialog.dismiss(); }});
        runBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            JSONObject args = jsonMode[0] ? parseJsonOrText(rawJsonEt.getText().toString()) : buildArgsFromForm(tool, fieldMap);
            runBtn.setEnabled(false);
            progress.setVisibility(View.VISIBLE);
            resultStatus.setTextColor(MUTED);
            resultStatus.setText("Calling " + tool.name + " on " + tool.serverName + "…");
            manager.callToolAsync(tool.serverId, tool.name, args, new McpManager.ToolCb() {
                public void onResult(McpModels.ToolResult r) {
                    runBtn.setEnabled(true);
                    progress.setVisibility(View.GONE);
                    resultStatus.setText("");
                    dialog.dismiss();
                    String qLabel = buildToolQuestionLabel(tool.name, args);
                    List<String> savedImages = new ArrayList<String>();
                    for (McpModels.ImageBlock ib : r.images) {
                        String p = manager.saveImageBlock(ib);
                        if (p != null) savedImages.add(p);
                    }
                    showResultDialog(tool.name + " result", tool.name, r.displayText(), !r.isError, savedImages, qLabel);

                    // Auto-learn in background thread
                    if (manager.isLearnFromMcpEnabled() && !r.isError) {
                        final String learnText = r.displayText();
                        new Thread(new Runnable() { public void run() {
                            try {
                                McpManager.trainModelOnResult(engine, qLabel, learnText);
                                engine.save();
                            } catch (Exception ignored) {}
                        }}).start();
                    }
                }
            });
        }});
        actions.addView(runBtn);
        actions.addView(cancelBtn);
        root.addView(actions);

        dialog.setView(root);
        dialog.show();
        try { if (dialog.getWindow() != null) dialog.getWindow().setBackgroundDrawable(Ui.roundBg(PANEL, 14, this)); } catch (Exception ignored) {}
    }

    private static String buildToolQuestionLabel(String toolName, JSONObject args) {
        StringBuilder sb = new StringBuilder("MCP tool ").append(toolName).append(" with args ").append(args.toString());
        return sb.toString();
    }

    private static JSONObject parseJsonOrText(String text) {
        String t = text == null ? "" : text.trim();
        if (t.startsWith("{")) {
            try { return new JSONObject(t); } catch (Exception ignored) {}
        }
        JSONObject o = new JSONObject();
        try { o.put("input", t); o.put("query", t); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject buildArgsFromForm(McpModels.ToolInfo tool, Map<String, View> fieldMap) {
        JSONObject out = new JSONObject();
        JSONObject props = tool.properties();
        for (Map.Entry<String, View> e : fieldMap.entrySet()) {
            String key = e.getKey();
            View v = e.getValue();
            Object val = null;
            if (v instanceof Spinner) {
                val = ((Spinner) v).getSelectedItem();
            } else if (v instanceof EditText) {
                String s = ((EditText) v).getText().toString().trim();
                if (s.isEmpty()) continue;
                String type = "string";
                if (props != null && props.optJSONObject(key) != null) type = props.optJSONObject(key).optString("type", "string");
                try {
                    if ("integer".equals(type)) val = Long.parseLong(s);
                    else if ("number".equals(type)) val = Double.parseDouble(s);
                    else if ("boolean".equals(type)) val = Boolean.valueOf(s.equalsIgnoreCase("true") || s.equals("1") || s.equalsIgnoreCase("yes"));
                    else if ("array".equals(type)) {
                        if (s.startsWith("[")) val = new JSONArray(s);
                        else { JSONArray arr = new JSONArray(); for (String p : s.split(",")) if (!p.trim().isEmpty()) arr.put(p.trim()); val = arr; }
                    } else if ("object".equals(type)) {
                        if (s.startsWith("{")) val = new JSONObject(s);
                    } else val = s;
                } catch (Exception ex) { val = s; }
            }
            if (val != null) {
                try { out.put(key, val); } catch (Exception ignored) {}
            }
        }
        return out;
    }

    private void showPromptDialog(final McpModels.PromptInfo p) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(6), dp(16), 0);
        final Map<String, EditText> map = new LinkedHashMap<String, EditText>();
        if (p.arguments != null) {
            for (int i = 0; i < p.arguments.length(); i++) {
                JSONObject a = p.arguments.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "arg" + i);
                EditText et = makeInput(name + (a.optBoolean("required", false) ? " *" : "") + (a.optString("description", "").isEmpty() ? "" : " — " + a.optString("description")), false);
                map.put(name, et);
                wrap.addView(et);
            }
        }
        if (map.isEmpty()) wrap.addView(label("This prompt takes no arguments.", MUTED, 13));
        new AlertDialog.Builder(this).setTitle("Get prompt: " + p.name).setView(wrap)
            .setPositiveButton("Get Prompt", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                JSONObject args = new JSONObject();
                try { for (Map.Entry<String, EditText> e : map.entrySet()) if (!e.getValue().getText().toString().trim().isEmpty()) args.put(e.getKey(), e.getValue().getText().toString()); } catch (Exception ignored) {}
                toast("Fetching prompt " + p.name + "…");
                manager.getPromptAsync(p.serverId, p.name, args, new McpManager.TextCb() {
                    public void onResult(boolean ok, String text) {
                        if (isFinishing()) return;
                        List<String> noImgs = new ArrayList<String>();
                        showResultDialog("Prompt: " + p.name, p.name, text, ok, noImgs, p.name);
                    }
                });
            }})
            .setNegativeButton("Cancel", null).show();
    }

    // ================= RESULT VIEWER =================

    private void showResultDialog(String title, String sourceLabel, String text, boolean ok, final List<String> imagePaths, final String learnLabel) {
        final AlertDialog dialog = new AlertDialog.Builder(this).create();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setMinimumWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.84));
        root.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.setBackground(Ui.roundBg(PANEL, 14, this));

        TextView t = label(title, ok ? GREEN : Color.parseColor("#FF8A80"), 16);
        t.setTypeface(null, 1);
        root.addView(t);

        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        int svH = Math.min(dp(360), Math.max(dp(140), (int) (getResources().getDisplayMetrics().heightPixels * 0.48)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, svH);
        slp.setMargins(0, dp(8), 0, dp(8));
        root.addView(sv, slp);

        if (imagePaths != null) {
            for (final String p : imagePaths) {
                if (p == null) continue;
                ImageView iv = new ImageView(this);
                Bitmap bmp = BitmapFactory.decodeFile(p);
                if (bmp != null) iv.setImageBitmap(bmp);
                iv.setAdjustViewBounds(true);
                iv.setBackgroundColor(CARD);
                LinearLayout.LayoutParams ivlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ivlp.setMargins(0, dp(6), 0, dp(6));
                body.addView(iv, ivlp);
            }
        }

        final TextView content = label(text == null || text.isEmpty() ? "(empty result)" : text, Color.parseColor("#E8F2EE"), 13);
        content.setTextIsSelectable(true);
        body.addView(content);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        TextView trainBtn = btn("Train AI on Result", GREEN, Color.BLACK, 1);
        trainBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            new Thread(new Runnable() { public void run() {
                try {
                    McpManager.trainModelOnResult(engine, learnLabel, content.getText().toString());
                    engine.save();
                    runOnUiThread(new Runnable() { public void run() {
                        toast("Learned! " + engine.getModelName() + " now remembers this (Total memory: " + engine.getTotalMemoryCount() + ")");
                    }});
                } catch (Exception e) {
                    runOnUiThread(new Runnable() { public void run() { toast("Training failed: " + e.getMessage()); }});
                }
            }}).start();
        }});
        TextView copyBtn = btn("Copy", BORDER, Color.WHITE, 1);
        copyBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("MCP result", content.getText()));
            toast("Copied to clipboard");
        }});
        row1.addView(trainBtn);
        row1.addView(copyBtn);
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        TextView sendChatBtn = btn("Use in Chat", BORDER, GREEN, 1);
        sendChatBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(McpActivity.this, MainActivity.class);
            i.putExtra("prefillText", content.getText().toString());
            if (imagePaths != null && !imagePaths.isEmpty()) {
                i.putExtra("attachPath", imagePaths.get(0));
                i.putExtra("attachType", "image");
            }
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            dialog.dismiss();
        }});
        TextView closeBtn = btn("Close", BORDER, Color.WHITE, 1);
        closeBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dialog.dismiss(); }});
        row2.addView(sendChatBtn);
        row2.addView(closeBtn);
        root.addView(row2);

        dialog.setView(root);
        dialog.show();
        try { if (dialog.getWindow() != null) dialog.getWindow().setBackgroundDrawable(Ui.roundBg(PANEL, 14, this)); } catch (Exception ignored) {}
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
