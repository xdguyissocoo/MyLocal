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
import java.text.SimpleDateFormat;
import java.util.*;

public class HistoryActivity extends Activity {
    private Store store;
    private LinearLayout listBox;
    private boolean showAll = false;
    private String currentModelId;

    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int GREEN = Color.parseColor("#3DDC97");

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow(); w.setStatusBarColor(BG); w.setNavigationBarColor(BG);
        store = new Store(this);
        currentModelId = store.getActiveModelId();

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
        title.setText("Chat History");
        title.setTextSize(18);
        title.setTextColor(Color.WHITE);
        title.setTypeface(null, 1);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.setMargins(dp(10), 0, dp(8), 0);
        title.setLayoutParams(tlp);
        top.addView(title);

        TextView filterBtn = Ui.button(this, showAll ? "All models" : "This model", Color.parseColor("#24302E"), GREEN);
        filterBtn.setTag("filter");
        filterBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showAll = !showAll; render(); }});
        top.addView(filterBtn);
        root.addView(top);

        ScrollView sv = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(12), dp(12), dp(12), dp(30));
        sv.addView(listBox);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        render();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private void render() {
        // refresh filter button text
        try {
            ViewGroup vg = (ViewGroup) ((ViewGroup) listBox.getParent()).getParent();
            LinearLayout top = (LinearLayout) vg.getChildAt(0);
            for (int i = 0; i < top.getChildCount(); i++) {
                View c = top.getChildAt(i);
                if ("filter".equals(c.getTag())) ((TextView) c).setText(showAll ? "All models" : "This model");
            }
        } catch (Exception ignored) {}

        listBox.removeAllViews();
        List<Store.Chat> chats = store.listChats(showAll ? null : currentModelId);
        if (chats.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("No chats yet. Start chatting to create history.");
            t.setTextColor(Color.parseColor("#8AA39B"));
            t.setPadding(dp(10), dp(20), dp(10), dp(20));
            listBox.addView(t);
        }
        final String activeChat = store.getActiveChatId();
        for (final Store.Chat c : chats) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(PANEL);
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, dp(8));
            row.setLayoutParams(rlp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            info.setLayoutParams(ilp);

            TextView title = new TextView(this);
            title.setText(c.title + (c.id.equals(activeChat) ? " ✓" : ""));
            title.setTextColor(c.id.equals(activeChat) ? GREEN : Color.WHITE);
            title.setTextSize(15);
            title.setTypeface(null, 1);
            info.addView(title);

            TextView sub = new TextView(this);
            String modelName = c.modelId;
            for (Store.ModelInfo m : store.listModels()) if (m.id.equals(c.modelId)) modelName = m.name;
            sub.setText(modelName + " · " + new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(new Date(c.updated)));
            sub.setTextColor(Color.parseColor("#8AA39B"));
            sub.setTextSize(12);
            info.addView(sub);

            row.addView(info);
            row.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openChat(c); }});
            row.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showActions(c); return true; }});

            TextView more = Ui.button(this, "⋮", Color.parseColor("#24302E"), Color.WHITE);
            more.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showActions(c); }});
            row.addView(more);

            listBox.addView(row);
        }
    }

    private void openChat(Store.Chat c) {
        store.setActive(c.modelId, c.id);
        finish();
    }

    private void showActions(final Store.Chat c) {
        String[] opts = {"Open chat", "Rename chat", "Delete chat"};
        new AlertDialog.Builder(this).setTitle(c.title).setItems(opts, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int which) {
                if (which == 0) openChat(c);
                else if (which == 1) {
                    final EditText et = new EditText(HistoryActivity.this);
                    et.setText(c.title);
                    new AlertDialog.Builder(HistoryActivity.this).setTitle("Rename chat").setView(et)
                        .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d2, int w2) {
                                Store.Chat full = store.loadChat(c.id);
                                if (full != null) { full.title = et.getText().toString().trim(); if (full.title.isEmpty()) full.title = c.title; store.saveChat(full); }
                                render();
                            }
                        }).setNegativeButton("Cancel", null).show();
                } else {
                    store.deleteChat(c.id);
                    if (c.id.equals(store.getActiveChatId())) {
                        List<Store.Chat> left = store.listChats(store.getActiveModelId());
                        if (left.isEmpty()) { Store.Chat nc = store.newChat(store.getActiveModelId()); store.setActive(store.getActiveModelId(), nc.id); }
                        else store.setActive(store.getActiveModelId(), left.get(0).id);
                    }
                    render();
                }
            }
        }).setNegativeButton("Cancel", null).show();
    }
}
