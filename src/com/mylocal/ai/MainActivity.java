package com.mylocal.ai;

import com.mylocal.ui.Ui;
import com.mylocal.mcp.*;
import com.mylocal.plugins.*;
import org.json.JSONObject;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.*;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class MainActivity extends Activity {
    private Store store;
    private McpManager mcpManager;
    private PluginCommands pluginCommands;
    private LocalModelEngine engine;
    private Store.Chat chat;

    private LinearLayout messageContainer;
    private ScrollView scrollView;
    private EditText input;
    private TextView modelButton;
    private TextView subtitle;
    private LinearLayout attachPreview;
    private LinearLayout restrictionsBar;

    private String pendingAttachmentPath = null;
    private String pendingAttachmentType = null;
    private Uri pendingCameraUri = null;
    private File pendingCameraFile = null;

    private static final int REQ_PICK_IMAGE = 101;
    private static final int REQ_PICK_VIDEO = 102;
    private static final int REQ_PICK_FILE = 103;
    private static final int REQ_CAMERA_PHOTO = 104;
    private static final int REQ_CAMERA_VIDEO = 105;

    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int GREEN = Color.parseColor("#3DDC97");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);

        store = new Store(this);
        loadOrCreateState();
        mcpManager = McpManager.get(this);
        buildUi();
        mcpManager.prewarmAsync();
        refreshAll();
        handleIncomingAttach(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingAttach(intent);
    }

    private void handleIncomingAttach(Intent intent) {
        if (intent == null) return;
        String ap = intent.getStringExtra("attachPath");
        String at = intent.getStringExtra("attachType");
        if (ap != null && new File(ap).exists()) {
            pendingAttachmentPath = ap;
            pendingAttachmentType = (at == null || at.isEmpty()) ? "file" : at;
            renderAttachPreview();
            intent.removeExtra("attachPath");
            intent.removeExtra("attachType");
        }
        String prefill = intent.getStringExtra("prefillText");
        if (prefill != null && !prefill.isEmpty() && input != null) {
            input.setText(prefill);
            input.setSelection(input.getText().length());
            intent.removeExtra("prefillText");
        }
        String runSkillId = intent.getStringExtra("runSkillId");
        if (runSkillId != null && !runSkillId.isEmpty()) {
            final String runArgs = intent.getStringExtra("runSkillArgs");
            intent.removeExtra("runSkillId");
            intent.removeExtra("runSkillArgs");
            final SkillItem item = SkillStore.get(this).getById(runSkillId);
            if (item != null) {
                final LocalModelEngine eng = engine;
                final String cid = chat.id;
                final long t = appendMsg("ai", "⏳ Running " + item.typeLabel() + " " + item.name + "…", null, null);
                new Thread(new Runnable() { public void run() {
                    String out = pluginsCmd().runItemDirect(item, runArgs == null ? "" : runArgs, eng);
                    deliverAsyncResult(cid, t, out, null, null);
                }}, "plugin-intent-skill").start();
            }
        }
        String runPrompt = intent.getStringExtra("runPrompt");
        if (runPrompt != null && !runPrompt.trim().isEmpty() && input != null) {
            intent.removeExtra("runPrompt");
            input.setText(runPrompt.trim());
            input.post(new Runnable() { public void run() { sendMessage(); } });
        }
    }

    private PluginCommands pluginsCmd() {
        if (pluginCommands == null) pluginCommands = new PluginCommands(this);
        return pluginCommands;
    }

    private void openPluginsActivity(String tab, String installUrl, String openMarketplace) {
        Intent i = new Intent(this, PluginsActivity.class);
        if (engine != null) i.putExtra("modelId", engine.getModelId());
        if (tab != null && !tab.isEmpty()) i.putExtra("tab", tab);
        if (installUrl != null && !installUrl.isEmpty()) i.putExtra("install_url", installUrl);
        if (openMarketplace != null && !openMarketplace.isEmpty()) i.putExtra("open_marketplace", openMarketplace);
        startActivity(i);
    }

    private void loadOrCreateState() {
        String modelId = store.getActiveModelId();
        List<Store.ModelInfo> models = store.listModels();
        boolean found = false;
        for (Store.ModelInfo m : models) if (m.id.equals(modelId)) found = true;
        if (!found) { modelId = models.get(0).id; }

        String chatId = store.getActiveChatId();
        if (!TextUtils.isEmpty(chatId)) chat = store.loadChat(chatId);
        if (chat == null || !chat.modelId.equals(modelId)) {
            List<Store.Chat> existing = store.listChats(modelId);
            if (!existing.isEmpty()) chat = store.loadChat(existing.get(0).id);
            else chat = store.newChat(modelId);
        }
        store.setActive(modelId, chat.id);
        engine = new LocalModelEngine(this, modelId);
        store.setActiveModelId(modelId);
    }

    private TextView smallBtn(String text) {
        TextView t = Ui.button(this, text, Color.parseColor("#24302E"), Color.parseColor("#E8F2EE"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), 0, dp(3), 0);
        t.setLayoutParams(lp);
        t.setTextSize(13);
        t.setPadding(dp(10), dp(7), dp(10), dp(7));
        return t;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // Top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(PANEL);
        top.setPadding(dp(10), dp(8), dp(10), dp(8));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        modelButton = new TextView(this);
        modelButton.setTextColor(Color.WHITE);
        modelButton.setTextSize(18);
        modelButton.setTypeface(null, 1);
        modelButton.setSingleLine(true);
        modelButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        modelButton.setLayoutParams(mblp);
        modelButton.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showModelSwitcher(); } });
        row1.addView(modelButton);

        TextView histBtn = smallBtn("History");
        histBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(MainActivity.this, HistoryActivity.class));
        }});
        row1.addView(histBtn);

        TextView termBtn = smallBtn("Terminal");
        termBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(MainActivity.this, TerminalActivity.class));
        }});
        row1.addView(termBtn);

        TextView mcpBtn = smallBtn("MCP");
        mcpBtn.setTextColor(GREEN);
        mcpBtn.setTypeface(null, 1);
        mcpBtn.setPadding(dp(8), dp(7), dp(8), dp(7));
        mcpBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            openMcpActivity(null);
        }});
        row1.addView(mcpBtn);

        TextView plugBtn = smallBtn("Plugins");
        plugBtn.setTextColor(Color.parseColor("#FFD166"));
        plugBtn.setTypeface(null, 1);
        plugBtn.setPadding(dp(8), dp(7), dp(8), dp(7));
        plugBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            openPluginsActivity(null, null, null);
        }});
        row1.addView(plugBtn);
        top.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.setMargins(0, dp(8), 0, 0);
        row2.setLayoutParams(r2lp);

        TextView trainBtn = Ui.button(this, "Train", GREEN, Color.BLACK);
        trainBtn.setTextSize(13);
        trainBtn.setTypeface(null, 1);
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tblp.setMargins(0, 0, dp(4), 0);
        trainBtn.setLayoutParams(tblp);
        trainBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(MainActivity.this, TrainActivity.class);
            i.putExtra("modelId", engine.getModelId());
            i.putExtra("modelName", engine.getModelName());
            startActivity(i);
        }});
        row2.addView(trainBtn);

        TextView createBtn = smallBtn("Create");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(4), 0, dp(4), 0);
        createBtn.setLayoutParams(clp);
        createBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(MainActivity.this, com.mylocal.create.CreatorActivity.class);
            i.putExtra("modelId", engine.getModelId());
            startActivity(i);
        }});
        row2.addView(createBtn);

        TextView modelBtn = smallBtn("AI Settings");
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        mlp.setMargins(dp(4), 0, dp(4), 0);
        modelBtn.setLayoutParams(mlp);
        modelBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(MainActivity.this, ModelActivity.class);
            i.putExtra("modelId", engine.getModelId());
            i.putExtra("modelName", engine.getModelName());
            startActivity(i);
        }});
        row2.addView(modelBtn);

        TextView newBtn = smallBtn("+ New");
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(dp(4), 0, 0, 0);
        newBtn.setLayoutParams(nlp);
        newBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            chat = store.newChat(engine.getModelId());
            store.setActive(engine.getModelId(), chat.id);
            pendingAttachmentPath = null; pendingAttachmentType = null;
            refreshAll();
        }});
        row2.addView(newBtn);
        top.addView(row2);

        subtitle = new TextView(this);
        subtitle.setTextSize(11);
        subtitle.setTextColor(Color.parseColor("#8AA39B"));
        subtitle.setPadding(0, dp(6), 0, 0);
        top.addView(subtitle);

        root.addView(top);

        // restrictions quick bar
        restrictionsBar = new LinearLayout(this);
        restrictionsBar.setOrientation(LinearLayout.HORIZONTAL);
        restrictionsBar.setBackgroundColor(Color.parseColor("#121817"));
        restrictionsBar.setPadding(dp(10), dp(4), dp(10), dp(4));
        root.addView(restrictionsBar);

        scrollView = new ScrollView(this);
        messageContainer = new LinearLayout(this);
        messageContainer.setOrientation(LinearLayout.VERTICAL);
        messageContainer.setPadding(dp(10), dp(10), dp(10), dp(10));
        scrollView.addView(messageContainer);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        scrollView.setLayoutParams(svlp);
        root.addView(scrollView);

        // attachment preview
        attachPreview = new LinearLayout(this);
        attachPreview.setOrientation(LinearLayout.VERTICAL);
        attachPreview.setPadding(dp(10), dp(4), dp(10), 0);
        root.addView(attachPreview);

        // bottom input bar
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(8), dp(8), dp(8), dp(10));
        bottom.setBackgroundColor(PANEL);

        TextView attachBtn = Ui.button(this, "+", Color.parseColor("#24302E"), GREEN);
        attachBtn.setTextSize(22);
        attachBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showAttachMenu(); }});
        LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(dp(46), dp(46));
        ablp.setMargins(0, 0, dp(8), 0);
        attachBtn.setLayoutParams(ablp);
        bottom.addView(attachBtn);

        input = new EditText(this);
        input.setHint("Message or teach " + engine.getModelName() + "…");
        input.setHintTextColor(Color.parseColor("#6E8780"));
        input.setTextColor(Color.WHITE);
        input.setBackgroundResource(R.drawable.bg_input);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        input.setMinLines(1);
        input.setMaxLines(4);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        ilp.setMargins(0, 0, dp(8), 0);
        input.setLayoutParams(ilp);
        bottom.addView(input);

        TextView sendBtn = Ui.button(this, "Send", GREEN, Color.BLACK);
        sendBtn.setTextSize(14);
        sendBtn.setTypeface(null, 1);
        sendBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { sendMessage(); }});
        bottom.addView(sendBtn);

        root.addView(bottom);
        setContentView(root);
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private void refreshAll() {
        modelButton.setText(engine.getModelName() + " ▾");
        String mcpInfo = "";
        if (mcpManager != null) {
            int srvCount = mcpManager.listServers().size();
            int toolCount = mcpManager.getAllConnectedTools().size();
            if (srvCount > 0) mcpInfo = " · MCP: " + (toolCount > 0 ? toolCount + " tools" : srvCount + " srv");
        }
        subtitle.setText("Local · Samples: " + engine.getTrainedSamples() + " · Knowledge: " + engine.getKnowledgeCount()
                + " · Vocab: " + engine.getVocabSize() + " · Restrictions: " + engine.getRestrictionCount() + mcpInfo);
        input.setHint("Message " + engine.getModelName() + "…");
        renderRestrictionsBar();
        renderMessages();
        renderAttachPreview();
    }

    private void renderRestrictionsBar() {
        restrictionsBar.removeAllViews();
        List<String> rules = engine.getRestrictions();
        if (rules.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("No restrictions set · Untrain what you don't want");
            t.setTextSize(11);
            t.setTextColor(Color.parseColor("#5C756E"));
            restrictionsBar.addView(t);
            return;
        }
        TextView t = new TextView(this);
        t.setText("Restrictions (" + rules.size() + "): tap to view/remove");
        t.setTextSize(11);
        t.setTextColor(Color.parseColor("#FFCC80"));
        t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(MainActivity.this, ModelActivity.class);
            i.putExtra("modelId", engine.getModelId());
            i.putExtra("modelName", engine.getModelName());
            i.putExtra("tab", "restrictions");
            startActivity(i);
        }});
        restrictionsBar.addView(t);
    }

    private void renderMessages() {
        messageContainer.removeAllViews();
        if (chat.messages.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("This is " + engine.getModelName() + ", your own local model.\nI remember everything you teach me.\n\n• Teach: /train question => answer\n• Add fact: /remember fact\n• Select what to forget: /forget\n• Forget matching text: /forget <words>\n• Or tap Train for the full trainer.\n• Connect MCP tools: /mcp add <url> or tap MCP.\n• Claude skills & plugins: tap Plugins or /plugin install <github-url>.\n• GitHub in chat: @github issues <owner/repo> or /github help");
            empty.setTextColor(Color.parseColor("#8AA39B"));
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20), dp(40), dp(20), dp(20));
            messageContainer.addView(empty);
            return;
        }

        for (int i = 0; i < chat.messages.size(); i++) {
            final int idx = i;
            final Store.Message m = chat.messages.get(i);
            boolean isUser = "user".equals(m.role);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(isUser ? Gravity.RIGHT : Gravity.LEFT);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, dp(4), 0, dp(4));
            row.setLayoutParams(rlp);

            LinearLayout bubble = new LinearLayout(this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(dp(12), dp(10), dp(12), dp(10));
            bubble.setBackgroundResource(isUser ? R.drawable.bg_bubble_user : R.drawable.bg_bubble_ai);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.84);
            bubble.setLayoutParams(blp);

            TextView sender = new TextView(this);
            sender.setText(isUser ? "You" : engine.getModelName());
            sender.setTextSize(11);
            sender.setTextColor(isUser ? Color.parseColor("#B5F5DF") : GREEN);
            bubble.addView(sender);

            if (m.attachmentPath != null && !m.attachmentPath.isEmpty()) {
                File af = new File(m.attachmentPath);
                if ("image".equals(m.attachmentType) && af.exists()) {
                    ImageView iv = new ImageView(this);
                    Bitmap bmp = decodeScaled(af.getAbsolutePath(), 720);
                    if (bmp != null) iv.setImageBitmap(bmp);
                    iv.setAdjustViewBounds(true);
                    LinearLayout.LayoutParams ivlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200));
                    ivlp.setMargins(0, dp(6), 0, dp(6));
                    iv.setLayoutParams(ivlp);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openFile(new File(m.attachmentPath)); }});
                    bubble.addView(iv);
                } else {
                    TextView att = Ui.button(this, ("video".equals(m.attachmentType) ? "▶ Video: " : "📎 File: ") + af.getName(), Color.parseColor("#24302E"), Color.WHITE);
                    att.setTextSize(12);
                    LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    alp.setMargins(0, dp(6), 0, dp(6));
                    att.setLayoutParams(alp);
                    att.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openFile(new File(m.attachmentPath)); }});
                    bubble.addView(att);
                }
            }

            TextView body = new TextView(this);
            body.setText(m.text);
            body.setTextSize(15);
            body.setTextColor(Color.parseColor("#E8F2EE"));
            body.setTextIsSelectable(true);
            bubble.addView(body);

            TextView time = new TextView(this);
            time.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(m.time)));
            time.setTextSize(10);
            time.setTextColor(Color.parseColor("#A0BDB4"));
            time.setGravity(Gravity.RIGHT);
            time.setPadding(0, dp(4), 0, 0);
            bubble.addView(time);

            bubble.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    showMessageActions(idx);
                    return true;
                }
            });

            row.addView(bubble);
            messageContainer.addView(row);
        }

        scrollView.post(new Runnable() { public void run() { scrollView.fullScroll(View.FOCUS_DOWN); } });
    }

    private Bitmap decodeScaled(String path, int maxDim) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            int scale = 1;
            while (opts.outWidth / scale > maxDim || opts.outHeight / scale > maxDim) scale *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = Math.max(1, scale);
            return BitmapFactory.decodeFile(path, o2);
        } catch (Exception e) { return null; }
    }

    private void showMessageActions(final int idx) {
        if (idx < 0 || idx >= chat.messages.size()) return;
        final Store.Message m = chat.messages.get(idx);
        final String[] opts = ("ai".equals(m.role) ? new String[]{"Teach correct answer for this reply", "Save as knowledge", "Forget matching memory", "Delete message"}
                : new String[]{"Save as knowledge", "Train as example", "Forget matching memory", "Delete message"});
        new AlertDialog.Builder(this).setTitle("Message").setItems(opts, new android.content.DialogInterface.OnClickListener() {
            public void onClick(android.content.DialogInterface d, int which) {
                if ("ai".equals(m.role)) {
                    if (which == 0) promptTeachCorrection(idx);
                    else if (which == 1) { engine.addKnowledge(m.text); refreshAll(); toast("Saved to knowledge"); }
                    else if (which == 2) {
                        String clean = m.text.length() > 40 ? m.text.substring(0, 40) : m.text;
                        int n = engine.forgetMatching(clean);
                        toast("Forgot " + n + " matching memory item(s)");
                        refreshAll();
                    } else { chat.messages.remove(idx); store.saveChat(chat); refreshAll(); }
                } else {
                    if (which == 0) { engine.addKnowledge(m.text); refreshAll(); toast("Saved to knowledge"); }
                    else if (which == 1) promptTeachCorrection(idx);
                    else if (which == 2) {
                        String clean = m.text.length() > 40 ? m.text.substring(0, 40) : m.text;
                        int n = engine.forgetMatching(clean);
                        toast("Forgot " + n + " matching memory item(s)");
                        refreshAll();
                    } else { chat.messages.remove(idx); store.saveChat(chat); refreshAll(); }
                }
            }
        }).setNegativeButton("Cancel", null).show();
    }

    private void promptTeachCorrection(final int idx) {
        final String prompt = findPromptFor(idx);
        final EditText et = new EditText(this);
        et.setText(chat.messages.get(idx).text);
        et.setMinLines(3);
        et.setGravity(Gravity.TOP);
        new AlertDialog.Builder(this).setTitle("Teach correct answer")
            .setMessage("Prompt: " + (prompt.isEmpty() ? "(general)" : prompt))
            .setView(et)
            .setPositiveButton("Train", new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    String ans = et.getText().toString().trim();
                    if (!ans.isEmpty()) { engine.trainExample(prompt, ans); toast("Trained! Model updated on device."); refreshAll(); }
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private String findPromptFor(int idx) {
        for (int i = idx - 1; i >= 0; i--) {
            if ("user".equals(chat.messages.get(i).role)) return chat.messages.get(i).text;
        }
        return "";
    }

    private void sendMessage() {
        String text = input.getText().toString().trim();
        if (text.isEmpty() && pendingAttachmentPath == null) return;
        input.setText("");

        final String ap = pendingAttachmentPath;
        final String at = pendingAttachmentType;

        // Handle MCP & tool slash commands (some are asynchronous)
        if (text.startsWith("/")) {
            if (tryHandleMcpCommand(text, ap, at)) return;
            if (tryHandlePluginCommand(text, ap, at)) return;
            String reply = handleCommand(text);
            appendMsg("user", text, ap, at);
            clearPending();
            appendMsg("ai", reply, null, null);
            return;
        }

        appendMsg("user", text.isEmpty() ? "(sent an attachment)" : text, ap, at);
        clearPending();

        // Explicit @tool invocation
        if (!text.isEmpty() && text.startsWith("@") && tryHandleAtTool(text)) {
            return;
        }

        // @github natural connector (real GitHub API on background thread)
        if (!text.isEmpty() && text.toLowerCase(Locale.US).startsWith("@github")) {
            runNaturalPluginAsync(text);
            return;
        }

        // Conservative auto-trigger Claude skills (pure local match first; network only runs off UI thread)
        if (!text.isEmpty() && isAutoSkillsGlobalEnabled()) {
            SkillItem autoSkill = SkillStore.get(this).findAutoTrigger(text);
            if (autoSkill != null) {
                runNaturalPluginAsync(text);
                return;
            }
        }

        // Automatic MCP tool matching (uses in-memory cached tools: zero delay for non-matching chat)
        if (!text.isEmpty() && mcp() != null && mcp().isAutoToolsEnabled()) {
            List<McpModels.ToolInfo> cachedTools = mcp().getAllConnectedTools();
            if (cachedTools.isEmpty() && !mcp().listServers().isEmpty()) {
                mcp().prewarmAsync(); // warm up quietly in background for upcoming messages
            }
            if (!cachedTools.isEmpty()) {
                McpArgBuilder.ToolMatch match = McpArgBuilder.findBestToolMatch(text, cachedTools);
                if (match != null) {
                    executeToolMatchAsync(match.tool, "", text, true);
                    return;
                }
            }
        }

        String reply = engine.generate(text.isEmpty() ? "attachment" : text);
        appendMsg("ai", reply, null, null);
    }

    // ================= PLUGIN / SKILL / CONNECTOR INTEGRATION =================

    private boolean isAutoSkillsGlobalEnabled() {
        return getSharedPreferences("mylocal_plugins_prefs", MODE_PRIVATE).getBoolean("auto_skills_global", true);
    }

    private boolean tryHandlePluginCommand(final String text, final String ap, final String at) {
        if (!pluginsCmd().isPluginSlash(text)) return false;
        appendMsg("user", text, ap, at);
        clearPending();

        if (pluginsCmd().shouldOpenUi(text)) {
            openPluginsActivity(null, null, null);
            appendMsg("ai", "Opened Plugins & Connectors — install Claude skills/plugins from GitHub or ZIP/.skill, browse Marketplaces, or manage GitHub & API connectors.\n\n" + pluginsCmd().listInstalledText(""), null, null);
            return true;
        }

        final LocalModelEngine eng = engine;
        final String cid = chat.id;
        final long t = appendMsg("ai", "⏳ Running plugin/skill command…", null, null);
        new Thread(new Runnable() { public void run() {
            String out;
            try {
                out = pluginsCmd().runSlashSync(text, eng, new PluginCommands.Opener() {
                    public void openPlugins(final String tab, final String installUrl, final String openMarketplace) {
                        runOnUiThread(new Runnable() { public void run() { openPluginsActivity(tab, installUrl, openMarketplace); } });
                    }
                });
            } catch (Exception e) {
                out = "Plugin command error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            deliverAsyncResult(cid, t, out, null, null);
        }}, "plugin-cmd").start();
        return true;
    }

    private void runNaturalPluginAsync(final String text) {
        final LocalModelEngine eng = engine;
        final String cid = chat.id;
        final long t = appendMsg("ai", text.toLowerCase(Locale.US).startsWith("@github") ? "🐙 Contacting GitHub…" : "🧩 Running matched skill…", null, null);
        new Thread(new Runnable() { public void run() {
            String out;
            try {
                out = pluginsCmd().tryNaturalChatSync(text, eng, isAutoSkillsGlobalEnabled());
                if (out == null) out = eng.generate(text);
            } catch (Exception e) {
                out = "Plugin/skill error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            deliverAsyncResult(cid, t, out, null, null);
        }}, "plugin-natural").start();
    }

    // ================= MCP INTEGRATION =================

    private McpManager mcp() {
        if (mcpManager == null) mcpManager = McpManager.get(this);
        return mcpManager;
    }

    private void openMcpActivity(String addUrl) {
        Intent i = new Intent(this, McpActivity.class);
        i.putExtra("modelId", engine.getModelId());
        if (addUrl != null && !addUrl.isEmpty()) i.putExtra("add_url", addUrl);
        startActivity(i);
    }

    private boolean tryHandleMcpCommand(final String text, final String ap, final String at) {
        String lower = text.toLowerCase(Locale.US).trim();
        boolean isMcp = lower.equals("/mcp") || lower.startsWith("/mcp ") || lower.startsWith("/mcp\n");
        boolean isTool = lower.equals("/tool") || lower.startsWith("/tool ") || lower.startsWith("/tool\n");
        if (!isMcp && !isTool) return false;

        appendMsg("user", text, ap, at);
        clearPending();
        mcp().prewarmAsync();

        if (isTool) {
            String rest = text.length() > 5 ? text.substring(5).trim() : "";
            if (rest.isEmpty()) {
                appendMsg("ai", "Usage: /tool <toolname> [key=value args or JSON]\nExample: /tool get_weather city=Paris\nUse /mcp tools to see available tools.", null, null);
                return true;
            }
            String toolRef = rest.split("\\s+")[0];
            String argsText = rest.substring(toolRef.length()).trim();
            runNamedToolAsync(toolRef, argsText, null);
            return true;
        }

        final String body = text.length() > 4 ? text.substring(4).trim() : "";
        final String bLower = body.toLowerCase(Locale.US);

        if (body.isEmpty() || bLower.equals("status") || bLower.equals("help")) {
            appendMsg("ai", mcp().statusSummaryText(), null, null);
            return true;
        }
        if (bLower.equals("open") || bLower.equals("ui") || bLower.equals("settings")) {
            openMcpActivity(null);
            appendMsg("ai", "Opened MCP settings — paste any MCP server URL and tap Save & Connect.", null, null);
            return true;
        }
        if (bLower.equals("add")) {
            openMcpActivity(null);
            appendMsg("ai", "Opening MCP settings to add a server URL…", null, null);
            return true;
        }
        if (bLower.startsWith("add ")) {
            String arg = body.substring(4).trim();
            String urlPart = arg.split("\\s+")[0];
            String namePart = arg.substring(urlPart.length()).trim();
            addMcpServerAsync(urlPart, namePart);
            return true;
        }
        if (bLower.equals("connect") || bLower.startsWith("connect ")) {
            final String target = body.length() > 7 ? body.substring(7).trim() : "";
            final String cid = chat.id;
            final long t = appendMsg("ai", "Connecting to MCP " + (target.isEmpty() ? "servers" : "\"" + target + "\"") + "…", null, null);
            new Thread(new Runnable() { public void run() {
                final String res = mcp().connectNamedSync(target);
                deliverAsyncResult(cid, t, res, null, null);
            }}, "mcp-connect").start();
            return true;
        }
        if (bLower.equals("disconnect") || bLower.startsWith("disconnect ")) {
            final String target = body.length() > 10 ? body.substring(10).trim() : "";
            final String cid = chat.id;
            final long t = appendMsg("ai", "Disconnecting…", null, null);
            new Thread(new Runnable() { public void run() {
                final String res = mcp().disconnectNamed(target);
                deliverAsyncResult(cid, t, res, null, null);
            }}, "mcp-disconnect").start();
            return true;
        }
        if (bLower.equals("servers") || bLower.equals("list")) {
            appendMsg("ai", mcp().statusSummaryText(), null, null);
            return true;
        }
        if (bLower.equals("tools") || bLower.startsWith("tools ") || bLower.equals("tools")) {
            final String filter = body.length() > 5 ? body.substring(5).trim().toLowerCase(Locale.US) : "";
            if (mcp().getAllConnectedTools().isEmpty() && !mcp().listServers().isEmpty()) {
                final String cid = chat.id;
                final long t = appendMsg("ai", "Connecting to MCP servers and fetching tools…", null, null);
                new Thread(new Runnable() { public void run() {
                    mcp().connectAllEnabledSync(false, true);
                    deliverAsyncResult(cid, t, mcp().filteredToolsText(filter), null, null);
                }}, "mcp-tools").start();
            } else {
                appendMsg("ai", mcp().filteredToolsText(filter), null, null);
            }
            return true;
        }
        if (bLower.equals("resources")) {
            if (mcp().getAllConnectedResources().isEmpty() && !mcp().listServers().isEmpty()) {
                final String cid = chat.id;
                final long t = appendMsg("ai", "Connecting and listing MCP resources…", null, null);
                new Thread(new Runnable() { public void run() {
                    mcp().connectAllEnabledSync(false, true);
                    deliverAsyncResult(cid, t, mcp().resourcesListText(), null, null);
                }}, "mcp-resources").start();
            } else {
                appendMsg("ai", mcp().resourcesListText(), null, null);
            }
            return true;
        }
        if (bLower.equals("prompts")) {
            if (mcp().getAllConnectedPrompts().isEmpty() && !mcp().listServers().isEmpty()) {
                final String cid = chat.id;
                final long t = appendMsg("ai", "Connecting and listing MCP prompts…", null, null);
                new Thread(new Runnable() { public void run() {
                    mcp().connectAllEnabledSync(false, true);
                    deliverAsyncResult(cid, t, mcp().promptsListText(), null, null);
                }}, "mcp-prompts").start();
            } else {
                appendMsg("ai", mcp().promptsListText(), null, null);
            }
            return true;
        }
        if (bLower.startsWith("read ") || bLower.equals("read")) {
            final String uri = body.length() > 4 ? body.substring(4).trim() : "";
            if (uri.isEmpty()) { appendMsg("ai", "Usage: /mcp read <uri>  (see /mcp resources for URIs)", null, null); return true; }
            final String cid = chat.id;
            final long t = appendMsg("ai", "Reading MCP resource " + uri + "…", null, null);
            new Thread(new Runnable() { public void run() {
                String out = mcp().readResourceByUriSync(uri);
                deliverAsyncResult(cid, t, "MCP Resource " + uri + ":\n\n" + out, null, null);
            }}, "mcp-read").start();
            return true;
        }
        if (bLower.startsWith("call ") || bLower.equals("call")) {
            String rest = body.length() > 4 ? body.substring(4).trim() : "";
            if (rest.isEmpty()) { appendMsg("ai", "Usage: /mcp call <tool> [key=value args or JSON]", null, null); return true; }
            String toolRef = rest.split("\\s+")[0];
            String argsText = rest.substring(toolRef.length()).trim();
            runNamedToolAsync(toolRef, argsText, text);
            return true;
        }

        appendMsg("ai", "MCP commands:\n"
                + "/mcp — status & servers\n"
                + "/mcp open — open MCP manager screen\n"
                + "/mcp add <url> [name] — save & connect by URL\n"
                + "/mcp connect [name] — connect enabled (or matching) servers\n"
                + "/mcp disconnect [name] — disconnect\n"
                + "/mcp tools [filter] — list tools\n"
                + "/mcp resources — list resources\n"
                + "/mcp read <uri> — read a resource\n"
                + "/mcp prompts — list prompts\n"
                + "/mcp call <tool> [args] — run a tool\n"
                + "@toolname args — run any MCP tool in chat", null, null);
        return true;
    }

    private void addMcpServerAsync(final String rawUrl, final String namePart) {
        final String url = McpManager.normalizeUrl(rawUrl);
        if (!McpManager.isValidHttpUrl(url)) {
            appendMsg("ai", "That doesn't look like a valid MCP server URL: \"" + rawUrl + "\"\nUse http:// or https:// (e.g. /mcp add https://mcp.deepwiki.com/mcp)", null, null);
            return;
        }
        final String cid = chat.id;
        final long t = appendMsg("ai", "Adding MCP server " + url + " and connecting…", null, null);
        new Thread(new Runnable() { public void run() {
            McpServerConfig cfg = new McpServerConfig();
            cfg.url = url;
            cfg.name = namePart.isEmpty() ? deriveNameFromUrl(url) : namePart;
            cfg.transport = "auto";
            cfg.enabled = true;
            mcp().saveServer(cfg);
            final McpManager.ServerState st = mcp().connectNamedStateForId(cfg.id);
            String msg;
            if (st.connected) {
                StringBuilder sb = new StringBuilder("Connected to MCP server \"" + st.serverName + "\" at " + url + "!\n");
                sb.append(st.statusMessage).append("\n\n");
                if (!st.tools.isEmpty()) {
                    sb.append("Top tools (tap or type @toolname args):\n");
                    int n = 0;
                    for (McpModels.ToolInfo ti : st.tools) {
                        sb.append("• @").append(ti.name).append(" — ").append(ti.paramSummary()).append("\n");
                        if (++n >= 8) break;
                    }
                }
                sb.append("\nMCP tools are now active in your chat.");
                msg = sb.toString();
            } else {
                msg = "Saved MCP server " + url + ", but connection failed:\n" + st.statusMessage
                        + "\n\nTips: check the URL path (often /mcp or /sse), check Wi-Fi/network reachability, or open MCP settings to add a Bearer token / custom headers.";
            }
            deliverAsyncResult(cid, t, msg, null, null);
            runOnUiThread(new Runnable() { public void run() { refreshAll(); }});
        }}, "mcp-add").start();
    }

    private static String deriveNameFromUrl(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            String h = u.getHost();
            if (h != null) {
                h = h.replaceFirst("^www\\.", "");
                if (h.startsWith("mcp.")) h = h.substring(4);
                int dot = h.indexOf('.');
                if (dot > 0) h = h.substring(0, dot);
                if (!h.isEmpty()) return Character.toUpperCase(h.charAt(0)) + h.substring(1);
            }
        } catch (Exception ignored) {}
        return "MCP Server";
    }

    private boolean tryHandleAtTool(final String text) {
        String rest = text.substring(1).trim();
        if (rest.isEmpty()) return false;
        int sp = rest.indexOf(' ');
        String ref = sp > 0 ? rest.substring(0, sp) : rest;
        String argsText = sp > 0 ? rest.substring(sp + 1).trim() : "";
        if (!ref.matches("[A-Za-z0-9_][A-Za-z0-9_/-]*")) return false;

        McpModels.ToolInfo cached = mcp().findTool(ref, false);
        if (cached != null) {
            executeToolMatchAsync(cached, argsText, text, false);
            return true;
        }
        if (!mcp().listServers().isEmpty()) {
            final String cid = chat.id;
            final String fRef = ref, fArgs = argsText;
            final long t = appendMsg("ai", "🔌 Looking for MCP tool @" + ref + "…", null, null);
            new Thread(new Runnable() { public void run() {
                McpModels.ToolInfo found = mcp().findTool(fRef, true);
                if (found != null) {
                    McpModels.ToolResult r = mcp().callToolArgsSync(found.serverId, found.name, McpArgBuilder.buildFromNatural(found, fArgs.isEmpty() ? text : fArgs, true));
                    String[] pa = postProcessToolResult(r);
                    deliverAsyncResult(cid, t, pa[0], pa.length > 1 ? pa[1] : null, pa.length > 2 ? pa[2] : null);
                } else {
                    deliverAsyncResult(cid, t, "Tool @" + ref + " not found on MCP servers.\n\n" + mcp().filteredToolsText(""), null, null);
                }
            }}, "mcp-at").start();
            return true;
        }
        return false;
    }

    private void runNamedToolAsync(final String toolRef, final String argsText, final String naturalText) {
        final String cid = chat.id;
        final long t = appendMsg("ai", "🔌 Calling MCP tool " + toolRef + "…", null, null);
        new Thread(new Runnable() { public void run() {
            McpModels.ToolResult r = mcp().callToolSync(toolRef, argsText, naturalText, true);
            String[] pa = postProcessToolResult(r);
            deliverAsyncResult(cid, t, pa[0], pa.length > 1 ? pa[1] : null, pa.length > 2 ? pa[2] : null);
        }}, "mcp-named-call").start();
    }

    private void executeToolMatchAsync(final McpModels.ToolInfo tool, final String argsText, final String naturalText, final boolean autoMatched) {
        final String cid = chat.id;
        final String ph = (autoMatched ? "🔌 Using MCP tool " : "🔌 Calling MCP tool ") + tool.name + " (" + tool.serverName + ")…";
        final long t = appendMsg("ai", ph, null, null);
        new Thread(new Runnable() { public void run() {
            try {
                JSONObject args;
                if (argsText != null && !argsText.trim().isEmpty()) {
                    args = McpArgBuilder.buildArgs(tool.inputSchema, argsText);
                    JSONObject nat = McpArgBuilder.buildFromNatural(tool, naturalText != null ? naturalText : argsText, true);
                    for (String req : tool.requiredParams()) {
                        if (args.isNull(req) && !nat.isNull(req)) {
                            try { args.put(req, nat.opt(req)); } catch (Exception ignored) {}
                        }
                    }
                } else {
                    args = McpArgBuilder.buildFromNatural(tool, naturalText != null ? naturalText : "", true);
                }
                McpModels.ToolResult r = mcp().callToolArgsSync(tool.serverId, tool.name, args);
                String[] pa = postProcessToolResultWithArgs(r, args, autoMatched);
                deliverAsyncResult(cid, t, pa[0], pa.length > 1 ? pa[1] : null, pa.length > 2 ? pa[2] : null);
            } catch (Exception e) {
                deliverAsyncResult(cid, t, "MCP tool error: " + (e.getMessage() == null ? e.toString() : e.getMessage()), null, null);
            }
        }}, "mcp-match-call").start();
    }

    private String[] postProcessToolResult(McpModels.ToolResult r) {
        return postProcessToolResultWithArgs(r, null, false);
    }

    private String[] postProcessToolResultWithArgs(McpModels.ToolResult r, JSONObject args, boolean autoMatched) {
        StringBuilder sb = new StringBuilder();
        String srv = r.serverName == null ? "" : r.serverName;
        String tool = r.toolName == null ? "" : r.toolName;
        if (!tool.isEmpty()) {
            sb.append("🔌 MCP · ").append(srv.isEmpty() ? "" : srv + " / ").append(tool);
            if (args != null && args.length() > 0) sb.append("\nArgs: ").append(args.toString());
            sb.append("\n\n");
        }
        if (r.isError) sb.append("⚠ ");
        sb.append(r.displayText());

        String attachPath = null, attachType = null;
        if (r.images != null && !r.images.isEmpty()) {
            String p = mcp().saveImageBlock(r.images.get(0));
            if (p != null) { attachPath = p; attachType = "image"; }
            if (r.images.size() > 1) sb.append("\n\n(").append(r.images.size()).append(" images returned — attached the first image.)");
        }

        if (mcp().isLearnFromMcpEnabled() && !r.isError && !tool.isEmpty()) {
            final String learnLabel = ("MCP " + tool + (args != null ? " " + args.toString() : "")).length() > 240
                    ? ("MCP " + tool + (args != null ? " " + args.toString() : "")).substring(0, 240)
                    : ("MCP " + tool + (args != null ? " " + args.toString() : ""));
            final String learnText = r.displayText();
            final LocalModelEngine eng = engine;
            new Thread(new Runnable() { public void run() {
                try { McpManager.trainModelOnResult(eng, learnLabel, learnText); eng.save(); } catch (Exception ignored) {}
            }}, "mcp-learn").start();
        }
        return new String[]{sb.toString(), attachPath, attachType};
    }

    /** Persist updated message text to disk immediately and refresh UI if visible. Safe against chat switching. */
    private void deliverAsyncResult(final String chatId, final long msgTime, final String newText, final String ap, final String at) {
        try {
            Store.Chat disk = store.loadChat(chatId);
            if (disk != null) {
                for (Store.Message m : disk.messages) {
                    if (m.time == msgTime) {
                        m.text = newText;
                        if (ap != null) { m.attachmentPath = ap; m.attachmentType = at; }
                        break;
                    }
                }
                disk.updated = System.currentTimeMillis();
                store.saveChat(disk);
            }
        } catch (Exception ignored) {}

        runOnUiThread(new Runnable() { public void run() {
            try {
                if (chat != null && chat.id.equals(chatId)) {
                    for (Store.Message m : chat.messages) {
                        if (m.time == msgTime) {
                            m.text = newText;
                            if (ap != null) { m.attachmentPath = ap; m.attachmentType = at; }
                            break;
                        }
                    }
                    chat.updated = System.currentTimeMillis();
                    refreshAll();
                }
            } catch (Exception ignored) {}
        }});
    }

    private void clearPending() {
        pendingAttachmentPath = null;
        pendingAttachmentType = null;
        renderAttachPreview();
    }

    private long appendMsg(String role, String text, String ap, String at) {
        if (chat.title.equals("New chat") && "user".equals(role) && !text.startsWith("/") && !text.startsWith("@")) {
            chat.title = text.length() > 32 ? text.substring(0, 32) + "…" : text;
        }
        long t = System.currentTimeMillis();
        Set<Long> used = new HashSet<Long>();
        for (Store.Message m : chat.messages) used.add(m.time);
        while (used.contains(t)) t++;
        chat.messages.add(new Store.Message(role, text, ap, at, t));
        chat.updated = System.currentTimeMillis();
        store.saveChat(chat);
        refreshAll();
        return t;
    }

    private String handleCommand(String cmdLine) {
        String lower = cmdLine.toLowerCase(Locale.US).trim();
        if (lower.equals("/forget")) {
            showForgetPickerDialog();
            return "Opened memory picker — check what you want me to forget.";
        } else if (lower.startsWith("/forget ")) {
            String arg = cmdLine.substring(8).trim();
            if (arg.equalsIgnoreCase("all")) {
                showConfirmForgetAll();
                return "Confirm to erase all learned memory.";
            }
            try {
                int n = Integer.parseInt(arg);
                if (engine.removeKnowledge(n - 1)) {
                    return "Forgot knowledge #" + n + ". I no longer remember it.";
                }
                return "No knowledge item #" + n + ". Use /knowledge to see numbers, or type /forget to pick items.";
            } catch (NumberFormatException e) {
                int count = engine.forgetMatching(arg);
                if (count > 0) return "Forgot " + count + " item(s) matching \"" + arg + "\". Everything matching that is permanently unlearned.";
                return "I don't remember anything matching \"" + arg + "\". Type /forget to browse and select from my memory.";
            }
        } else if (lower.equals("/train")) {
            showQuickTrainDialog();
            return "Opened quick train dialog.";
        } else if (lower.startsWith("/train ")) {
            String body = cmdLine.substring(7).trim();
            int arrow = body.indexOf("=>");
            if (arrow > 0) {
                String q = body.substring(0, arrow).trim();
                String a = body.substring(arrow + 2).trim();
                if (!a.isEmpty()) {
                    engine.trainExample(q, a);
                    return "Learned and saved permanently. Total items in memory: " + engine.getTotalMemoryCount();
                }
            }
            if (lower.startsWith("/train q:") && lower.contains(" a:")) {
                int aIdx = lower.indexOf(" a:");
                engine.trainExample(body.substring(2, aIdx).trim(), body.substring(aIdx + 3).trim());
                return "Learned and saved permanently. Total items in memory: " + engine.getTotalMemoryCount();
            }
            return "Usage: /train prompt => correct response (or just /train to open the dialog)";
        } else if (lower.equals("/remember") || lower.equals("/knowledge add")) {
            showQuickRememberDialog();
            return "Opened add-knowledge dialog.";
        } else if (lower.startsWith("/remember ") || lower.startsWith("/knowledge ")) {
            String fact = cmdLine.substring(cmdLine.indexOf(" ") + 1).trim();
            engine.addKnowledge(fact);
            return "Saved to permanent knowledge: \"" + fact + "\" (I will remember this until you forget it).";
        } else if (lower.startsWith("/restrict ")) {
            String r = cmdLine.substring(10).trim();
            engine.addRestriction(r);
            return "Added restriction: \"" + r + "\" (total " + engine.getRestrictionCount() + ")";
        } else if (lower.equals("/restrictions")) {
            List<String> r = engine.getRestrictions();
            if (r.isEmpty()) return "No restrictions. Add with /restrict <topic> or in AI Settings.";
            StringBuilder sb = new StringBuilder("Restrictions:\n");
            for (int i = 0; i < r.size(); i++) sb.append(i + 1).append(". ").append(r.get(i)).append("\n");
            sb.append("\nRemove with /unrestrict <number>");
            return sb.toString().trim();
        } else if (lower.startsWith("/unrestrict ")) {
            try {
                int n = Integer.parseInt(cmdLine.substring(12).trim());
                boolean ok = engine.removeRestriction(n - 1);
                return ok ? "Removed restriction #" + n : "Invalid number";
            } catch (Exception e) { return "Usage: /unrestrict <number>"; }
        } else if (lower.equals("/knowledge")) {
            List<String> k = engine.getKnowledge();
            if (k.isEmpty()) return "Knowledge is empty. Add with /remember <fact> or Train tab.";
            StringBuilder sb = new StringBuilder("Knowledge (" + k.size() + "):\n");
            for (int i = 0; i < k.size(); i++) sb.append(i + 1).append(". ").append(k.get(i)).append("\n");
            sb.append("\nForget by number: /forget <number>\nOr type /forget to select items, or /forget <words> to forget matching items.");
            return sb.toString();
        } else if (lower.startsWith("/name ")) {
            String newName = cmdLine.substring(6).trim();
            if (newName.isEmpty()) return "Usage: /name NewModelName";
            engine.setModelName(newName);
            store.renameModel(engine.getModelId(), newName);
            return "Renamed model to " + newName;
        } else if (lower.startsWith("/imagine ")) {
            return engine.imagine(cmdLine.substring(9).trim());
        } else if (lower.equals("/memory")) {
            return "I am remembering " + engine.getTotalMemoryCount() + " items you taught me (" + engine.getKnowledgeCount()
                    + " facts, " + engine.getExampleCount() + " Q&A examples, " + engine.getTextMemoryCount()
                    + " learned text passages). I keep everything until you forget it.";
        } else if (lower.equals("/help")) {
            return "Commands:\n"
                    + "/train prompt => answer   (or just /train)\n"
                    + "/remember fact   (or just /remember)\n"
                    + "/knowledge   - list facts\n"
                    + "/memory   - how much I remember\n"
                    + "/forget   - select items to forget\n"
                    + "/forget <words>   - forget anything matching\n"
                    + "/forget <number>   - forget knowledge #number\n"
                    + "/forget all   - erase all learned memory\n"
                    + "/restrict rule   - add restriction\n"
                    + "/restrictions / /unrestrict #\n"
                    + "/name NewName\n"
                    + "/imagine <topic>   - creative mix of learned words\n\nMCP (external tools by URL):\n"
                    + "/mcp   - status, servers, help\n"
                    + "/mcp open   - open MCP manager screen\n"
                    + "/mcp add <url>   - connect an MCP server by URL\n"
                    + "/mcp tools   - list MCP tools\n"
                    + "/mcp call <tool> <args>   - call a tool\n"
                    + "@toolname <args>   - run a tool in chat\n"
                    + "Or just ask naturally — matching safe MCP tools run automatically!\n\nPlugins, Claude Skills & GitHub:\n"
                    + "/plugins or /plugin open  - open Plugins & Connectors\n"
                    + "/plugin install <github-url>  - install Claude skills/plugins\n"
                    + "/plugin list  ·  /skills  - list installed skills/commands\n"
                    + "/skill <name> <args>  ·  /<commandName> <args>\n"
                    + "/github <op>  or  @github <request>  - GitHub connector\n"
                    + "/connector list  - weather, Wikipedia & custom REST APIs";
        }
        return "Unknown command. Type /help for commands (or /plugin list for installed skills & plugins).";
    }

    private void showForgetPickerDialog() {
        MemoryPickerDialog.show(this, engine, engine.getModelName(), new MemoryPickerDialog.Callback() {
            public void onMemoryChanged(String summary) {
                chat.messages.add(new Store.Message("ai", summary, null, null, System.currentTimeMillis()));
                chat.updated = System.currentTimeMillis();
                store.saveChat(chat);
                refreshAll();
            }
        });
    }

    private void showConfirmForgetAll() {
        new AlertDialog.Builder(this)
            .setTitle("Forget ALL learned memory?")
            .setMessage(engine.getModelName() + " will permanently forget all " + engine.getTotalMemoryCount()
                    + " learned facts, examples, and text passages (like a factory reset of knowledge). Restrictions stay.")
            .setPositiveButton("Forget everything", new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    int total = engine.getTotalMemoryCount();
                    List<String> allTokens = new ArrayList<String>();
                    for (LocalModelEngine.MemoryEntry m : engine.listMemory()) allTokens.add(m.token);
                    engine.forgetByTokens(allTokens);
                    chat.messages.add(new Store.Message("ai", "I forgot all " + total + " learned items. My memory is now blank (minimal English only).", null, null, System.currentTimeMillis()));
                    store.saveChat(chat);
                    refreshAll();
                }
            })
            .setNegativeButton("Cancel", null).show();
    }

    private void showQuickTrainDialog() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(18), dp(8), dp(18), dp(8));
        final EditText q = new EditText(this);
        q.setHint("Prompt / question");
        final EditText a = new EditText(this);
        a.setHint("What I should answer");
        wrap.addView(q); wrap.addView(a);
        new AlertDialog.Builder(this).setTitle("Train " + engine.getModelName()).setView(wrap)
            .setPositiveButton("Train", new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    String ans = a.getText().toString().trim();
                    if (ans.isEmpty()) { toast("Answer cannot be empty"); return; }
                    engine.trainExample(q.getText().toString(), ans);
                    refreshAll();
                    toast("Saved to permanent memory!");
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private void showQuickRememberDialog() {
        final EditText f = new EditText(this);
        f.setHint("Fact to remember forever");
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(18), dp(8), dp(18), dp(8));
        wrap.addView(f);
        new AlertDialog.Builder(this).setTitle("Remember fact").setView(wrap)
            .setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    String s = f.getText().toString().trim();
                    if (!s.isEmpty()) { engine.addKnowledge(s); refreshAll(); toast("Saved!"); }
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void showModelSwitcher() {
        final List<Store.ModelInfo> models = store.listModels();
        final String[] items = new String[models.size() + 2];
        for (int i = 0; i < models.size(); i++) items[i] = models.get(i).name;
        items[models.size()] = "+ Create new model";
        items[models.size() + 1] = "Rename current model";

        new AlertDialog.Builder(this).setTitle("Your Models").setItems(items, new android.content.DialogInterface.OnClickListener() {
            public void onClick(android.content.DialogInterface d, int which) {
                if (which < models.size()) {
                    String id = models.get(which).id;
                    List<Store.Chat> chats = store.listChats(id);
                    chat = chats.isEmpty() ? store.newChat(id) : store.loadChat(chats.get(0).id);
                    engine = new LocalModelEngine(MainActivity.this, id);
                    store.setActive(id, chat.id);
                    refreshAll();
                } else if (which == models.size()) {
                    promptNewModel();
                } else {
                    promptRenameCurrent();
                }
            }
        }).setNegativeButton("Cancel", null).show();
    }

    private void promptNewModel() {
        final EditText et = new EditText(this);
        et.setHint("Model name (e.g. MyBot)");
        new AlertDialog.Builder(this).setTitle("Create a new AI model").setView(et)
            .setPositiveButton("Create", new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) name = "Model" + System.currentTimeMillis() % 1000;
                    Store.ModelInfo mi = store.ensureModel(name);
                    LocalModelEngine e = new LocalModelEngine(MainActivity.this, mi.id);
                    e.setModelName(name);
                    engine = e;
                    chat = store.newChat(mi.id);
                    store.setActive(mi.id, chat.id);
                    refreshAll();
                    toast("Created model: " + name + " (starts blank)");
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private void promptRenameCurrent() {
        final EditText et = new EditText(this);
        et.setText(engine.getModelName());
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(this).setTitle("Rename model").setView(et)
            .setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    String n = et.getText().toString().trim();
                    if (!n.isEmpty()) { engine.setModelName(n); store.renameModel(engine.getModelId(), n); refreshAll(); }
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private static final int REQ_CREATE_ATTACH = 106;

    private void showAttachMenu() {
        String[] opts = new String[]{"Create new file / photo / video…", "Photo from gallery", "Video from gallery", "Take photo with camera", "Record video with camera", "Attach file"};
        new AlertDialog.Builder(this).setTitle("Attach").setItems(opts, new android.content.DialogInterface.OnClickListener() {
            public void onClick(android.content.DialogInterface d, int which) {
                if (which == 0) {
                    Intent i = new Intent(MainActivity.this, com.mylocal.create.CreatorActivity.class);
                    i.putExtra(com.mylocal.create.CreatorActivity.EXTRA_ATTACH_MODE, true);
                    i.putExtra("modelId", engine.getModelId());
                    try { startActivityForResult(i, REQ_CREATE_ATTACH); } catch (Exception e) { toast("Cannot open Create Studio"); }
                }
                else if (which == 1) pickMedia(REQ_PICK_IMAGE, "image/*");
                else if (which == 2) pickMedia(REQ_PICK_VIDEO, "video/*");
                else if (which == 3) launchCameraPhoto();
                else if (which == 4) launchCameraVideo();
                else pickMedia(REQ_PICK_FILE, "*/*");
            }
        }).setNegativeButton("Cancel", null).show();
    }

    private void pickMedia(int code, String type) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType(type);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(Intent.createChooser(i, "Select"), code); }
        catch (ActivityNotFoundException e) { toast("No app found"); }
    }

    private void launchCameraPhoto() {
        try {
            File dir = new File(getCacheDir(), "camera");
            if (!dir.exists()) dir.mkdirs();
            pendingCameraFile = new File(dir, "cam_" + System.currentTimeMillis() + ".jpg");
            pendingCameraUri = SimpleFileProvider.uriForFile(this, pendingCameraFile);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, pendingCameraUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri("output", pendingCameraUri));
            startActivityForResult(i, REQ_CAMERA_PHOTO);
        } catch (Exception e) { toast("Camera not available: " + e.getMessage()); }
    }

    private void launchCameraVideo() {
        try {
            File dir = new File(getCacheDir(), "camera");
            if (!dir.exists()) dir.mkdirs();
            pendingCameraFile = new File(dir, "vid_" + System.currentTimeMillis() + ".mp4");
            pendingCameraUri = SimpleFileProvider.uriForFile(this, pendingCameraFile);
            Intent i = new Intent(MediaStore.ACTION_VIDEO_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, pendingCameraUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri("output", pendingCameraUri));
            startActivityForResult(i, REQ_CAMERA_VIDEO);
        } catch (Exception e) { toast("Camera not available: " + e.getMessage()); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) return;

        if (requestCode == REQ_CREATE_ATTACH) {
            if (data != null && data.getStringExtra("attachPath") != null) {
                setAttachment(data.getStringExtra("attachPath"), data.getStringExtra("attachType"));
            }
            return;
        }

        if (requestCode == REQ_CAMERA_PHOTO) {
            if (pendingCameraFile != null && pendingCameraFile.exists()) {
                setAttachment(pendingCameraFile.getAbsolutePath(), "image");
            } else toast("Photo not captured");
            return;
        } else if (requestCode == REQ_CAMERA_VIDEO) {
            if (pendingCameraFile != null && pendingCameraFile.exists()) {
                setAttachment(pendingCameraFile.getAbsolutePath(), "video");
            } else if (data != null && data.getData() != null) {
                String p = copyUriToInternal(data.getData());
                if (p != null) setAttachment(p, "video");
            } else toast("Video not captured");
            return;
        }

        if (data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String path = copyUriToInternal(uri);
        if (path == null) { toast("Could not import file"); return; }
        String type = "file";
        if (requestCode == REQ_PICK_IMAGE) type = "image";
        else if (requestCode == REQ_PICK_VIDEO) type = "video";
        else {
            String mime = getContentResolver().getType(uri);
            if (mime != null) {
                if (mime.startsWith("image/")) type = "image";
                else if (mime.startsWith("video/")) type = "video";
            }
        }
        setAttachment(path, type);
    }

    private String copyUriToInternal(Uri uri) {
        try {
            File dir = new File(getFilesDir(), "attachments");
            if (!dir.exists()) dir.mkdirs();
            String name = "att_" + System.currentTimeMillis();
            String ext = ".bin";
            try {
                Cursor c = getContentResolver().query(uri, null, null, null, null);
                if (c != null) {
                    int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && c.moveToFirst()) {
                        String dn = c.getString(idx);
                        if (dn != null && dn.contains(".")) ext = dn.substring(dn.lastIndexOf("."));
                    }
                    c.close();
                }
            } catch (Exception ignored) {}
            if (name.length() < 5) name = "file";
            File out = new File(dir, name + ext);
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[8192]; int n;
            while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
            fos.close(); is.close();
            return out.getAbsolutePath();
        } catch (Exception e) { return null; }
    }

    private void setAttachment(String path, String type) {
        pendingAttachmentPath = path;
        pendingAttachmentType = type;
        renderAttachPreview();
    }

    private void renderAttachPreview() {
        attachPreview.removeAllViews();
        if (pendingAttachmentPath == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        box.setBackgroundResource(R.drawable.bg_chip);

        TextView info = new TextView(this);
        info.setText("📎 " + pendingAttachmentType + ": " + new File(pendingAttachmentPath).getName());
        info.setTextColor(Color.WHITE);
        info.setTextSize(12);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        info.setLayoutParams(ilp);
        box.addView(info);

        TextView rm = Ui.button(this, "✕", Color.parseColor("#3A2222"), Color.WHITE);
        rm.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { clearPending(); }});
        box.addView(rm);
        attachPreview.addView(box);
    }

    private void openFile(File f) {
        try {
            Uri u = SimpleFileProvider.uriForFile(this, f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            String mime = "*/*";
            String n = f.getName().toLowerCase();
            if (n.endsWith(".jpg") || n.endsWith(".jpeg")) mime = "image/jpeg";
            else if (n.endsWith(".png")) mime = "image/png";
            else if (n.endsWith(".mp4") || n.endsWith(".3gp")) mime = "video/mp4";
            else if (n.endsWith(".txt")) mime = "text/plain";
            i.setDataAndType(u, mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri("file", u));
            startActivity(i);
        } catch (Exception e) {
            toast("Cannot open file: " + e.getMessage());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (store == null) return;
        String activeModelId = store.getActiveModelId();
        String activeChatId = store.getActiveChatId();
        if (engine == null || !engine.getModelId().equals(activeModelId)) {
            engine = new LocalModelEngine(this, activeModelId);
        } else {
            engine.load();
        }
        if (activeChatId != null && !activeChatId.isEmpty() && (chat == null || !chat.id.equals(activeChatId))) {
            Store.Chat loaded = store.loadChat(activeChatId);
            if (loaded != null) chat = loaded;
        } else if (chat != null) {
            Store.Chat reloaded = store.loadChat(chat.id);
            if (reloaded != null) chat = reloaded;
        }
        refreshAll();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (store != null && chat != null) store.saveChat(chat);
        if (engine != null) engine.save();
    }
}
