package com.mylocal.ai;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;

public class MemoryPickerDialog {
    public interface Callback {
        void onMemoryChanged(String summary);
    }

    public static void show(final Activity activity, final LocalModelEngine engine, final String modelLabel, final Callback callback) {
        final Set<String> selectedTokens = new HashSet<String>();
        final List<LocalModelEngine.MemoryEntry> all = engine.listMemory();
        final List<LocalModelEngine.MemoryEntry> shown = new ArrayList<LocalModelEngine.MemoryEntry>();
        shown.addAll(all);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 14);
        root.setPadding(pad, dp(activity, 8), pad, dp(activity, 4));

        TextView summary = new TextView(activity);
        summary.setTextSize(12);
        summary.setTextColor(Color.parseColor("#9BB8AE"));
        summary.setText("Total remembered: " + all.size() + " items. Check items to permanently forget.");
        root.addView(summary);

        final EditText filter = new EditText(activity);
        filter.setHint("Filter items (optional)…");
        filter.setSingleLine(true);
        filter.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        root.addView(filter);

        final TextView selCount = new TextView(activity);
        selCount.setTextSize(12);
        selCount.setTextColor(Color.parseColor("#3DDC97"));
        selCount.setText("Selected: 0");

        LinearLayout tools = new LinearLayout(activity);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        selCount.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tools.addView(selCount);

        TextView selAll = UiTextBtn(activity, "Select shown", new View.OnClickListener() {
            public void onClick(View v) { for (LocalModelEngine.MemoryEntry m : shown) selectedTokens.add(m.token); }
        });
        tools.addView(selAll);
        TextView clearSel = UiTextBtn(activity, "Clear", new View.OnClickListener() {
            public void onClick(View v) { for (LocalModelEngine.MemoryEntry m : shown) selectedTokens.remove(m.token); }
        });
        tools.addView(clearSel);

        // store refs for refresh
        final ListView lv = new ListView(activity);
        lv.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        lv.setDividerHeight(dp(activity, 2));
        lv.setBackgroundColor(Color.parseColor("#121918"));
        LinearLayout.LayoutParams lvlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 360));
        lvlp.setMargins(0, dp(activity, 6), 0, dp(activity, 6));
        lv.setLayoutParams(lvlp);

        final BaseAdapter adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View convert, ViewGroup parent) {
                LocalModelEngine.MemoryEntry m = shown.get(i);
                CheckBox cb;
                if (convert instanceof CheckBox) cb = (CheckBox) convert;
                else {
                    cb = new CheckBox(activity);
                    cb.setTextSize(13);
                    cb.setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8));
                }
                cb.setOnCheckedChangeListener(null);
                cb.setText(m.displayLabel());
                cb.setTextColor(Color.parseColor("#E8F2EE"));
                cb.setChecked(selectedTokens.contains(m.token));
                final String tok = m.token;
                cb.setTag(tok);
                cb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        boolean nowChecked = ((CheckBox) v).isChecked();
                        if (nowChecked) selectedTokens.add(tok); else selectedTokens.remove(tok);
                        selCount.setText("Selected: " + selectedTokens.size());
                    }
                });
                return cb;
            }
        };

        // selAll / clearSel refresh adapter via tags
        selAll.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { for (LocalModelEngine.MemoryEntry m : shown) selectedTokens.add(m.token); selCount.setText("Selected: " + selectedTokens.size()); adapter.notifyDataSetChanged(); }
        });
        clearSel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { for (LocalModelEngine.MemoryEntry m : shown) selectedTokens.remove(m.token); selCount.setText("Selected: " + selectedTokens.size()); adapter.notifyDataSetChanged(); }
        });

        lv.setAdapter(adapter);
        filter.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                String q = s.toString().trim().toLowerCase(Locale.US);
                shown.clear();
                for (LocalModelEngine.MemoryEntry m : all) {
                    if (q.isEmpty() || m.searchableText().contains(q) || m.kind.contains(q)) shown.add(m);
                }
                adapter.notifyDataSetChanged();
            }
            public void afterTextChanged(Editable s) {}
        });

        tools.setPadding(0, dp(activity, 4), 0, 0);
        root.addView(tools);
        root.addView(lv);

        if (all.isEmpty()) {
            summary.setText("Memory is empty — teach the model something first!");
        }

        final AlertDialog dlg = new AlertDialog.Builder(activity)
            .setTitle("Forget — choose what " + modelLabel + " forgets")
            .setView(root)
            .setPositiveButton("Forget Selected", null)
            .setNegativeButton("Cancel", null)
            .create();

        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            public void onShow(DialogInterface d) {
                Button pos = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
                pos.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        if (selectedTokens.isEmpty()) {
                            Toast.makeText(activity, "Check the items you want to forget first", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        final Set<String> toForget = new HashSet<String>(selectedTokens);
                        final int count = engine.forgetByTokens(toForget);
                        dlg.dismiss();
                        if (callback != null) callback.onMemoryChanged("Forgot " + count + " selected item(s). They are permanently unlearned.");
                    }
                });
            }
        });
        dlg.show();
    }

    private static TextView UiTextBtn(Activity a, String text, View.OnClickListener l) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(Color.parseColor("#3DDC97"));
        t.setPadding(dp(a, 10), dp(a, 8), dp(a, 10), dp(a, 8));
        t.setOnClickListener(l);
        return t;
    }

    private static int dp(Activity a, int v) { return com.mylocal.ui.Ui.dp(a, v); }
}
