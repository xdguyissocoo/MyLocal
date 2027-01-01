package com.mylocal.ai;

import com.mylocal.ui.Ui;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.*;
import java.util.List;

public class ModelActivity extends Activity {
    private Store store;
    private LocalModelEngine engine;
    private String modelId;
    private LinearLayout content;

    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int GREEN = Color.parseColor("#3DDC97");

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow(); w.setStatusBarColor(BG); w.setNavigationBarColor(BG);
        store = new Store(this);
        modelId = getIntent().getStringExtra("modelId");
        if (modelId == null) modelId = store.getActiveModelId();
        engine = new LocalModelEngine(this, modelId);
        buildUi();
        render();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(12), dp(10), dp(12), dp(10));
        top.setBackgroundColor(PANEL);

        TextView back = Ui.button(this, "←", PANEL, GREEN);
        back.setTextSize(20);
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); }});
        top.addView(back);

        TextView title = new TextView(this);
        title.setText("AI Settings · " + engine.getModelName());
        title.setTextSize(18);
        title.setTextColor(Color.WHITE);
        title.setTypeface(null, 1);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.setMargins(dp(10), 0, 0, 0);
        title.setLayoutParams(tlp);
        top.addView(title);
        root.addView(top);

        ScrollView sv = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(12), dp(14), dp(30));
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    private TextView sec(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setTextColor(GREEN);
        t.setTypeface(null, 1);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }
    private TextView info(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13);
        t.setTextColor(Color.parseColor("#A5BFB6"));
        t.setPadding(0, 0, 0, dp(8));
        return t;
    }
    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Color.parseColor("#6E8780"));
        e.setTextColor(Color.WHITE);
        e.setBackgroundResource(R.drawable.bg_input);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        return e;
    }

    private void render() {
        content.removeAllViews();
        content.addView(info("Model ID: " + engine.getModelId() + "\nLearned samples: " + engine.getTrainedSamples()
                + "\nVocabulary words: " + engine.getVocabSize() + "\nKnowledge facts: " + engine.getKnowledgeCount()
                + "\nRestrictions: " + engine.getRestrictionCount()
                + "\n\nEverything is stored on this device. Nothing is sent to any server."));

        // Rename
        content.addView(sec("Model Name"));
        final EditText nameInput = input("Model name");
        nameInput.setText(engine.getModelName());
        content.addView(nameInput);
        TextView renameBtn = Ui.button(this, "Save Name", GREEN, Color.BLACK);
        renameBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String n = nameInput.getText().toString().trim();
            if (!n.isEmpty()) { engine.setModelName(n); store.renameModel(engine.getModelId(), n); render(); }
        }});
        content.addView(renameBtn);

        // Restrictions
        content.addView(sec("Restrictions"));
        content.addView(info("Restrictions tell the model what it must not respond to. Add a topic, word or rule. Remove any restriction anytime to make it less restricted."));

        final EditText rIn = input("e.g. no violence  or  never talk about politics");
        content.addView(rIn);

        TextView addR = Ui.button(this, "Add Restriction", GREEN, Color.BLACK);
        addR.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            engine.addRestriction(rIn.getText().toString());
            render();
        }});
        content.addView(addR);

        // presets to add/remove
        content.addView(info("Quick presets (tap to add or remove):"));
        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.VERTICAL);
        String[] pRules = new String[]{"no politics", "no adult content", "no hate speech", "no dangerous advice", "never reveal private data"};
        for (final String pr : pRules) {
            boolean active = engine.getRestrictions().contains(pr);
            TextView b = Ui.button(this, (active ? "✓ " : "+ ") + pr, active ? Color.parseColor("#1E6F5C") : Color.parseColor("#24302E"), Color.WHITE);
            b.setGravity(Gravity.LEFT);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMargins(0, dp(4), 0, 0);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (engine.getRestrictions().contains(pr)) {
                    List<String> cur = engine.getRestrictions();
                    engine.removeRestriction(cur.indexOf(pr));
                } else engine.addRestriction(pr);
                render();
            }});
            presets.addView(b);
        }
        content.addView(presets);

        List<String> rules = engine.getRestrictions();
        content.addView(info("Current restrictions (" + rules.size() + "):"));
        for (int i = 0; i < rules.size(); i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(PANEL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, dp(6));
            row.setLayoutParams(rlp);

            TextView t = new TextView(this);
            t.setText(rules.get(i));
            t.setTextColor(Color.WHITE);
            t.setTextSize(13);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(t);

            TextView rm = Ui.button(this, "Remove", Color.parseColor("#5A2525"), Color.WHITE);
            rm.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { engine.removeRestriction(idx); render(); }});
            row.addView(rm);
            content.addView(row);
        }

        // Remove ALL restrictions button
        TextView clearR = Ui.button(this, "Remove All Restrictions (unrestricted mode)", Color.parseColor("#5A2525"), Color.WHITE);
        clearR.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int n = engine.getRestrictions().size();
            for (int i = n - 1; i >= 0; i--) engine.removeRestriction(i);
            render();
            Toast.makeText(ModelActivity.this, "All restrictions removed", Toast.LENGTH_SHORT).show();
        }});
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(8), 0, 0);
        clearR.setLayoutParams(clp);
        content.addView(clearR);

        // Model management
        content.addView(sec("Manage Models"));
        TextView createNew = Ui.button(this, "+ Create Another Model", Color.parseColor("#24302E"), Color.WHITE);
        createNew.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showCreateModelDialog(); }});
        content.addView(createNew);

        final List<Store.ModelInfo> all = store.listModels();
        content.addView(info("Existing models (tap to switch):"));
        for (final Store.ModelInfo m : all) {
            final Store.ModelInfo mm = m;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(6), dp(10), dp(6));
            TextView name = new TextView(this);
            name.setText(m.name + (m.id.equals(engine.getModelId()) ? "  (active)" : ""));
            name.setTextColor(m.id.equals(engine.getModelId()) ? GREEN : Color.WHITE);
            name.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(name);
            if (!m.id.equals(engine.getModelId())) {
                TextView sw = Ui.button(this, "Use", Color.parseColor("#24302E"), GREEN);
                sw.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    store.setActiveModelId(mm.id);
                    engine = new LocalModelEngine(ModelActivity.this, mm.id);
                    modelId = mm.id;
                    render();
                }});
                row.addView(sw);
                TextView del = Ui.button(this, "Delete", Color.parseColor("#5A2525"), Color.WHITE);
                del.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    store.deleteModel(mm.id);
                    if (engine.getModelId().equals(mm.id)) { engine = new LocalModelEngine(ModelActivity.this, store.getActiveModelId()); }
                    render();
                }});
                row.addView(del);
            }
            content.addView(row);
        }
    }

    private void showCreateModelDialog() {
        final EditText et = input("New model name");
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), dp(4));
        wrap.addView(et);
        new AlertDialog.Builder(this).setTitle("Create Model").setView(wrap)
            .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) n = "Model" + (System.currentTimeMillis() % 1000);
                    Store.ModelInfo mi = store.ensureModel(n);
                    LocalModelEngine e = new LocalModelEngine(ModelActivity.this, mi.id);
                    e.setModelName(n);
                    store.setActiveModelId(mi.id);
                    engine = e; modelId = mi.id;
                    render();
                }
            }).setNegativeButton("Cancel", null).show();
    }
}
