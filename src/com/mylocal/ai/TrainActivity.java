package com.mylocal.ai;

import com.mylocal.ui.Ui;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.List;

public class TrainActivity extends Activity {
    private LocalModelEngine engine;
    private String modelId, modelName;
    private LinearLayout content;
    private TextView statsView;
    private int tab = 0; // 0 examples, 1 knowledge, 2 text
    private static final int REQ_IMPORT_TEXT = 77;

    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int GREEN = Color.parseColor("#3DDC97");

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow(); w.setStatusBarColor(BG); w.setNavigationBarColor(BG);
        modelId = getIntent().getStringExtra("modelId");
        modelName = getIntent().getStringExtra("modelName");
        if (modelId == null) modelId = "default";
        engine = new LocalModelEngine(this, modelId);
        if (modelName != null) engine.setModelName(modelName);
        buildUi();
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
        title.setText("Train " + engine.getModelName());
        title.setTextSize(18);
        title.setTextColor(Color.WHITE);
        title.setTypeface(null, 1);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.setMargins(dp(10), 0, 0, 0);
        title.setLayoutParams(tlp);
        top.addView(title);
        root.addView(top);

        statsView = new TextView(this);
        statsView.setTextSize(12);
        statsView.setTextColor(Color.parseColor("#9BB8AE"));
        statsView.setPadding(dp(14), dp(8), dp(14), dp(4));
        root.addView(statsView);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(10), dp(4), dp(10), dp(8));
        String[] names = {"Examples", "Knowledge", "Text / File", "Memory"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Ui.button(this, names[i], i == tab ? GREEN : Color.parseColor("#24302E"), i == tab ? Color.BLACK : Color.WHITE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMargins(dp(3), 0, dp(3), 0);
            t.setLayoutParams(lp);
            t.setTag("tab_" + i);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { tab = idx; renderTab(); }});
            tabs.addView(t);
        }
        root.addView(tabs);

        ScrollView sv = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(30));
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        renderTab();
    }

    private void renderTab() {
        statsView.setText("Samples trained: " + engine.getTrainedSamples() + " · Knowledge items: " + engine.getKnowledgeCount()
                + " · Learned words: " + engine.getVocabSize());
        content.removeAllViews();
        ViewGroup parent = (ViewGroup) content.getParent();
        View tabsView = null;
        if (parent != null && parent.getParent() instanceof ViewGroup) {
            ViewGroup root = (ViewGroup) parent.getParent();
            for (int i = 0; i < root.getChildCount(); i++) {
                View child = root.getChildAt(i);
                if (child instanceof LinearLayout) {
                    for (int j = 0; j < ((LinearLayout) child).getChildCount(); j++) {
                        View c2 = ((LinearLayout) child).getChildAt(j);
                        if (c2.getTag() != null && String.valueOf(c2.getTag()).startsWith("tab_")) { tabsView = child; break; }
                    }
                }
            }
        }
        if (tabsView instanceof LinearLayout) {
            LinearLayout tabs = (LinearLayout) tabsView;
            for (int i = 0; i < tabs.getChildCount(); i++) {
                View c = tabs.getChildAt(i);
                if (c instanceof TextView) {
                    TextView tv = (TextView) c;
                    tv.setBackground(Ui.roundBg(i == tab ? GREEN : Color.parseColor("#24302E"), 18, this));
                    tv.setTextColor(i == tab ? Color.BLACK : Color.WHITE);
                }
            }
        }
        if (tab == 0) renderExamples();
        else if (tab == 1) renderKnowledge();
        else if (tab == 2) renderTextTraining();
        else renderMemoryTab();
    }

    private void renderMemoryTab() {
        content.addView(sectionTitle("Everything " + engine.getModelName() + " Remembers"));
        content.addView(desc("I keep every fact, Q&A example, and text passage you teach me permanently (saved to disk). Nothing expires or gets overwritten.\n\n"
                + "Facts: " + engine.getKnowledgeCount() + " · Q&A pairs: " + engine.getExampleCount() + " · Text passages: " + engine.getTextMemoryCount()
                + " · Total: " + engine.getTotalMemoryCount()));

        TextView pickForget = Ui.button(this, "☑ Select What to Forget…", Color.parseColor("#5A2525"), Color.WHITE);
        pickForget.setTypeface(null, 1);
        pickForget.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            MemoryPickerDialog.show(TrainActivity.this, engine, engine.getModelName(), new MemoryPickerDialog.Callback() {
                public void onMemoryChanged(String summary) {
                    renderTab();
                    Toast.makeText(TrainActivity.this, summary, Toast.LENGTH_LONG).show();
                }
            });
        }});
        LinearLayout.LayoutParams pflp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pflp.setMargins(0, 0, 0, dp(10));
        pickForget.setLayoutParams(pflp);
        content.addView(pickForget);

        content.addView(desc("In chat you can also type:\n/forget  — opens this selector\n/forget words  — forgets everything containing those words\n/forget 3  — forgets fact #3 from /knowledge"));

        final List<LocalModelEngine.MemoryEntry> all = engine.listMemory();
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        final EditText filter = field("Filter remembered items…", 1);
        content.addView(filter);
        content.addView(listBox);

        final Runnable renderList = new Runnable() {
            public void run() {
                listBox.removeAllViews();
                String q = filter.getText().toString().trim().toLowerCase(java.util.Locale.US);
                int shownCount = 0;
                for (final LocalModelEngine.MemoryEntry m : all) {
                    if (!q.isEmpty() && !m.searchableText().contains(q)) continue;
                    shownCount++;
                    LinearLayout c = card();
                    TextView t = new TextView(thisRef());
                    t.setText(m.displayLabel());
                    t.setTextColor(Color.parseColor("#E8F2EE"));
                    t.setTextSize(13);
                    c.addView(t);
                    TextView rm = Ui.button(TrainActivity.this, "Forget this", Color.parseColor("#5A2525"), Color.WHITE);
                    rm.setTextSize(12);
                    rm.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                        engine.forgetByTokens(java.util.Collections.singleton(m.token));
                        renderTab();
                    }});
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.setMargins(0, dp(8), 0, 0);
                    rm.setLayoutParams(rlp);
                    c.addView(rm);
                    listBox.addView(c);
                    if (shownCount >= 300) {
                        TextView more = new TextView(thisRef());
                        more.setText("Showing first 300 — use filter or Select What to Forget above to see everything.");
                        more.setTextColor(Color.parseColor("#9BB8AE"));
                        more.setTextSize(12);
                        listBox.addView(more);
                        break;
                    }
                }
                if (all.isEmpty()) {
                    TextView empty = new TextView(thisRef());
                    empty.setText("No memory yet. Teach me something!");
                    empty.setTextColor(Color.parseColor("#9BB8AE"));
                    listBox.addView(empty);
                }
            }
        };
        filter.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { renderList.run(); }
            public void afterTextChanged(android.text.Editable s) {}
        });
        renderList.run();
    }

    private TrainActivity thisRef() { return this; }

    private TextView sectionTitle(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14);
        t.setTextColor(GREEN);
        t.setPadding(0, dp(6), 0, dp(6));
        return t;
    }

    private TextView desc(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(Color.parseColor("#9BB8AE"));
        t.setPadding(0, 0, 0, dp(10));
        return t;
    }

    private EditText field(String hint, int minLines) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Color.parseColor("#6E8780"));
        e.setTextColor(Color.WHITE);
        e.setBackgroundResource(R.drawable.bg_input);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setMinLines(minLines);
        if (minLines > 1) e.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(8));
        e.setLayoutParams(lp);
        return e;
    }

    private void renderExamples() {
        content.addView(sectionTitle("Teach Prompt → Response"));
        content.addView(desc("Add examples of how your model should answer. It matches your questions to what you taught it, and learns the words too."));
        final EditText q = field("Prompt / question (e.g. What is your favorite food?)", 2);
        final EditText a = field("Correct answer your model should give", 3);
        content.addView(q);
        content.addView(a);

        TextView save = Ui.button(this, "Train Example", GREEN, Color.BLACK);
        save.setTypeface(null, 1);
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String qs = q.getText().toString().trim(), as = a.getText().toString().trim();
            if (as.isEmpty()) { Toast.makeText(TrainActivity.this, "Answer is required", Toast.LENGTH_SHORT).show(); return; }
            engine.trainExample(qs, as);
            renderTab();
            Toast.makeText(TrainActivity.this, "Trained! Total samples: " + engine.getTrainedSamples(), Toast.LENGTH_SHORT).show();
        }});
        content.addView(save);

        content.addView(sectionTitle("Learned Examples (" + engine.getExamples().size() + ")"));
        java.util.List<String[]> ex = engine.getExamples();
        for (int i = ex.size() - 1; i >= 0; i--) {
            final int idx = i;
            String[] p = ex.get(i);
            LinearLayout card = card();
            TextView t = new TextView(this);
            t.setText("Q: " + (p[0].isEmpty() ? "(general)" : p[0]) + "\nA: " + p[1]);
            t.setTextColor(Color.parseColor("#E8F2EE"));
            t.setTextSize(13);
            card.addView(t);
            TextView del = Ui.button(this, "Remove", Color.parseColor("#3A2222"), Color.WHITE);
            del.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                engine.removeExample(idx);
                renderTab();
            }});
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.setMargins(0, dp(8), 0, 0);
            del.setLayoutParams(dlp);
            card.addView(del);
            content.addView(card);
        }
    }

    private void renderKnowledge() {
        content.addView(sectionTitle("Knowledge Base"));
        content.addView(desc("Facts your model remembers permanently until removed. Add facts here or with /remember fact in chat. To remove specific items in bulk, use the Memory tab or /forget."));
        final EditText f = field("Enter a fact (e.g. My name is Alex and I like space)", 2);
        content.addView(f);
        TextView add = Ui.button(this, "Add Knowledge", GREEN, Color.BLACK);
        add.setTypeface(null, 1);
        add.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String s = f.getText().toString().trim();
            if (!s.isEmpty()) { engine.addKnowledge(s); renderTab(); }
        }});
        content.addView(add);

        java.util.List<String> kb = engine.getKnowledge();
        content.addView(sectionTitle("Facts (" + kb.size() + ")"));
        for (int i = 0; i < kb.size(); i++) {
            final int idx = i;
            LinearLayout card = card();
            TextView t = new TextView(this);
            t.setText((i + 1) + ". " + kb.get(i));
            t.setTextColor(Color.parseColor("#E8F2EE"));
            t.setTextSize(14);
            card.addView(t);
            TextView rm = Ui.button(this, "Remove (unlearn)", Color.parseColor("#3A2222"), Color.WHITE);
            rm.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { engine.removeKnowledge(idx); renderTab(); }});
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, dp(8), 0, 0);
            rm.setLayoutParams(rlp);
            card.addView(rm);
            content.addView(card);
        }
    }

    private void renderTextTraining() {
        content.addView(sectionTitle("Train From Text"));
        content.addView(desc("Paste text for the model to learn. Multi-line code and paragraphs stay intact (separate blocks with a blank line). Or write examples like:\nmake a calculator in python => <code>\nTip: for exact code answers, use Prompt → Response above."));
        final EditText txt = field("Paste or type text to learn…", 6);
        content.addView(txt);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView learn = Ui.button(this, "Train Text", GREEN, Color.BLACK);
        learn.setTypeface(null, 1);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        llp.setMargins(0, 0, dp(6), 0);
        learn.setLayoutParams(llp);
        learn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String t = txt.getText().toString();
            if (t.trim().isEmpty()) return;
            engine.trainText(t);
            renderTab();
            Toast.makeText(TrainActivity.this, "Learned text on device!", Toast.LENGTH_SHORT).show();
        }});
        row.addView(learn);

        TextView imp = Ui.button(this, "Import .txt", Color.parseColor("#24302E"), Color.WHITE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMargins(dp(6), 0, 0, 0);
        imp.setLayoutParams(ilp);
        imp.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("text/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            try { startActivityForResult(Intent.createChooser(i, "Select text file"), REQ_IMPORT_TEXT); } catch (Exception e) {}
        }});
        row.addView(imp);
        content.addView(row);

        content.addView(sectionTitle("Reset Model"));
        content.addView(desc("Your model remembers everything you teach permanently. Resetting wipes all learned examples, knowledge and restrictions for " + engine.getModelName() + " and returns it to minimal English. To forget only specific things, use the Memory tab."));
        TextView reset = Ui.button(this, "Reset to blank state", Color.parseColor("#5A2525"), Color.WHITE);
        reset.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            new AlertDialog.Builder(TrainActivity.this).setTitle("Reset model?")
                .setMessage("This permanently erases everything " + engine.getModelName() + " has learned.")
                .setPositiveButton("Reset", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { engine.resetModel(); renderTab(); }
                }).setNegativeButton("Cancel", null).show();
        }});
        content.addView(reset);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        c.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(8));
        c.setLayoutParams(lp);
        return c;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_IMPORT_TEXT && res == RESULT_OK && data != null && data.getData() != null) {
            try {
                InputStream is = getContentResolver().openInputStream(data.getData());
                if (is == null) throw new Exception("Cannot open file");
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192]; int n;
                int total = 0;
                while ((n = is.read(buf)) != -1 && total < 2_000_000) { baos.write(buf, 0, n); total += n; }
                is.close();
                String text = new String(baos.toByteArray(), Charset.forName("UTF-8"));
                engine.trainText(text);
                renderTab();
                Toast.makeText(this, "Imported and trained on text file!", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "Import failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override protected void onPause() { super.onPause(); if (engine != null) engine.save(); }
}
