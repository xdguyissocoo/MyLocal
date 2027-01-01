package com.mylocal.create;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.*;
import com.mylocal.ai.MainActivity;
import com.mylocal.ai.R;
import com.mylocal.ai.SimpleFileProvider;
import com.mylocal.ui.DrawView;
import com.mylocal.ui.Ui;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class CreatorActivity extends Activity {
    public static final String EXTRA_ATTACH_MODE = "attach_mode";
    private static final int REQ_EXPORT = 501;
    private static final String EXPORT_PREFIX_PATH = "export_path:";

    private boolean attachMode = false;
    private int tab = 0; // 0 files, 1 photo, 2 video
    private LinearLayout content, tabsRow;
    private TextView statsView;
    private String modelId;

    // Photo state
    private DrawView drawView;
    private int drawColor = Color.WHITE;
    private Bitmap generatedPreview = null;
    private Bitmap preservedDrawing = null;
    private ProgressBar videoProgressBar = null;
    private TextView videoStatusView = null;
    private String generatedPrompt = "";
    private String generatedStyle = "auto";
    private boolean withCaption = true;

    // Video state
    private String videoStyle = "space";
    private int videoDurationSec = 5;
    private boolean generatingVideo = false;

    private File pendingExportFile = null;

    private final int BG = Color.parseColor("#0F1413");
    private final int PANEL = Color.parseColor("#161D1C");
    private final int GREEN = Color.parseColor("#3DDC97");

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow(); w.setStatusBarColor(BG); w.setNavigationBarColor(BG);
        attachMode = getIntent().getBooleanExtra(EXTRA_ATTACH_MODE, false);
        modelId = getIntent().getStringExtra("modelId");
        buildUi();
    }

    private int dp(int v) { return Ui.dp(this, v); }

    private File dirFor(int kind) {
        String sub = kind == 0 ? "files" : (kind == 1 ? "photos" : "videos");
        File d = new File(getFilesDir(), "created/" + sub);
        if (!d.exists()) d.mkdirs();
        return d;
    }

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
        title.setText("Create Studio");
        title.setTextSize(18);
        title.setTextColor(Color.WHITE);
        title.setTypeface(null, 1);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.setMargins(dp(10), 0, 0, 0);
        title.setLayoutParams(tlp);
        top.addView(title);
        root.addView(top);

        tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsRow.setPadding(dp(10), dp(8), dp(10), dp(6));
        String[] names = {"Files", "Photo", "Video"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Ui.button(this, names[i], i == tab ? GREEN : Color.parseColor("#24302E"), i == tab ? Color.BLACK : Color.WHITE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMargins(dp(4), 0, dp(4), 0);
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (generatingVideo) { toast("Please wait for video to finish"); return; }
                tab = idx; refreshTabs(); renderContent();
            }});
            tabsRow.addView(t);
        }
        root.addView(tabsRow);

        statsView = new TextView(this);
        statsView.setTextSize(11);
        statsView.setTextColor(Color.parseColor("#8AA39B"));
        statsView.setPadding(dp(14), 0, dp(14), dp(4));
        root.addView(statsView);

        ScrollView sv = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(6), dp(12), dp(30));
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        renderContent();
    }

    private void refreshTabs() {
        for (int i = 0; i < tabsRow.getChildCount(); i++) {
            View c = tabsRow.getChildAt(i);
            if (c instanceof TextView) {
                ((TextView) c).setBackground(Ui.roundBg(i == tab ? GREEN : Color.parseColor("#24302E"), 18, this));
                ((TextView) c).setTextColor(i == tab ? Color.BLACK : Color.WHITE);
            }
        }
    }

    private void renderContent() {
        if (drawView != null) {
            preservedDrawing = drawView.getCanvasBitmap();
            drawView = null;
        }
        content.removeAllViews();
        statsView.setText(attachMode ? "Create something and tap Attach to send it to your chat." : "Everything is created 100% locally on your device.");
        if (tab == 0) renderFilesTab();
        else if (tab == 1) renderPhotoTab();
        else renderVideoTab();
    }

    private TextView sec(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setTextColor(GREEN);
        t.setTypeface(null, 1);
        t.setPadding(0, dp(10), 0, dp(6));
        return t;
    }
    private TextView info(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(Color.parseColor("#9BB8AE"));
        t.setPadding(0, 0, 0, dp(8));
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
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(PANEL);
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(10));
        c.setLayoutParams(lp);
        return c;
    }
    private LinearLayout buttonRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(6));
        r.setLayoutParams(lp);
        return r;
    }
    private TextView rowBtn(LinearLayout row, String label, int bg, int fg, View.OnClickListener l) {
        TextView b = Ui.button(this, label, bg, fg);
        b.setTextSize(12);
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        row.addView(b);
        return b;
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void attachOrOpen(File f, String type) {
        if (attachMode) {
            Intent res = new Intent();
            res.putExtra("attachPath", f.getAbsolutePath());
            res.putExtra("attachType", type);
            setResult(RESULT_OK, res);
            finish();
        } else {
            Intent i = new Intent(this, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("attachPath", f.getAbsolutePath());
            i.putExtra("attachType", type);
            startActivity(i);
        }
    }

    private void openFile(File f, String mime) {
        try {
            Uri u = SimpleFileProvider.uriForFile(this, f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri("file", u));
            startActivity(i);
        } catch (Exception e) { toast("Cannot open: " + e.getMessage()); }
    }

    private void exportFile(File f, String mime) {
        pendingExportFile = f;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_TITLE, f.getName());
        try { startActivityForResult(i, REQ_EXPORT); } catch (Exception e) { toast("Export not supported"); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_EXPORT && res == RESULT_OK && data != null && data.getData() != null && pendingExportFile != null) {
            try {
                InputStream in = new FileInputStream(pendingExportFile);
                OutputStream out = getContentResolver().openOutputStream(data.getData());
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.close(); in.close();
                toast("Saved to selected location!");
            } catch (Exception e) { toast("Export failed: " + e.getMessage()); }
            pendingExportFile = null;
        }
    }

    private static void writeFileBytes(File f, byte[] bytes) throws IOException {
        FileOutputStream fos = new FileOutputStream(f);
        fos.write(bytes); fos.flush(); fos.close();
    }

    private void saveBitmapPng(Bitmap bmp, String prefix) {
        try {
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File out = new File(dirFor(1), prefix + "_" + ts + ".png");
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush(); fos.close();
            toast("Photo saved: " + out.getName());
            renderContent();
        } catch (Exception e) { toast("Save failed: " + e.getMessage()); }
    }

    // ================= FILES TAB =================
    private void renderFilesTab() {
        content.addView(sec("Create a New File"));
        content.addView(info("Create text notes, code (.py, .sh, .java, .json, .md), HTML pages, or any text-based file."));
        final EditText name = field("File name (e.g. ideas.txt or script.py)", 1);
        name.setText("notes_" + System.currentTimeMillis() % 10000 + ".txt");
        name.setSelection(name.getText().length());
        content.addView(name);

        final EditText body = field("Type or paste file contents here…", 6);
        content.addView(body);

        LinearLayout r = buttonRow();
        TextView save = Ui.button(this, "Create File", GREEN, Color.BLACK);
        save.setTypeface(null, 1);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, 0, dp(8), 0);
        save.setLayoutParams(slp);
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String fname = name.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]", "_");
            if (fname.isEmpty()) { toast("Enter a file name"); return; }
            File f = new File(dirFor(0), fname);
            try {
                writeFileBytes(f, body.getText().toString().getBytes("UTF-8"));
                toast("File created!");
                body.setText("");
                renderContent();
            } catch (Exception e) { toast("Error: " + e.getMessage()); }
        }});
        r.addView(save);
        content.addView(r);

        content.addView(sec("Your Created Files"));
        File[] files = dirFor(0).listFiles();
        if (files == null || files.length == 0) {
            content.addView(info("No files created yet."));
            return;
        }
        Arrays.sort(files, new Comparator<File>() { public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); } });
        for (final File f : files) {
            LinearLayout c = card();
            TextView title = new TextView(this);
            title.setText(f.getName() + "  (" + (f.length() / 1024) + " KB)");
            title.setTextColor(Color.WHITE);
            title.setTextSize(14);
            c.addView(title);

            String preview = "";
            try {
                BufferedReader br = new BufferedReader(new FileReader(f));
                String line = br.readLine();
                br.close();
                if (line != null) preview = line.substring(0, Math.min(80, line.length()));
            } catch (Exception ignored) {}
            if (!preview.isEmpty()) c.addView(info(preview));

            LinearLayout row1 = buttonRow();
            rowBtn(row1, "Edit", Color.parseColor("#24302E"), GREEN, new View.OnClickListener() { public void onClick(View v) { showEditFileDialog(f); }});
            rowBtn(row1, "Attach", Color.parseColor("#1E6F5C"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { attachOrOpen(f, "file"); }});
            rowBtn(row1, "Export", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { exportFile(f, "text/plain"); }});
            c.addView(row1);

            LinearLayout row2 = buttonRow();
            rowBtn(row2, "Train AI on File", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) {
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    FileInputStream fis = new FileInputStream(f);
                    byte[] buf = new byte[4096]; int n; int total = 0;
                    while ((n = fis.read(buf)) != -1 && total < 1_000_000) { baos.write(buf, 0, n); total += n; }
                    fis.close();
                    com.mylocal.ai.LocalModelEngine eng = new com.mylocal.ai.LocalModelEngine(CreatorActivity.this, modelId == null ? "default" : modelId);
                    eng.trainText(new String(baos.toByteArray(), "UTF-8"));
                    toast("Your AI model learned from " + f.getName() + "!");
                } catch (Exception e) { toast("Train failed: " + e.getMessage()); }
            }});
            rowBtn(row2, "Delete", Color.parseColor("#5A2525"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { f.delete(); renderContent(); }});
            c.addView(row2);
            content.addView(c);
        }
    }

    private void showEditFileDialog(final File f) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(18), dp(10), dp(18), dp(10));
        final EditText body = new EditText(this);
        body.setMinLines(8);
        body.setGravity(Gravity.TOP);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            FileInputStream fis = new FileInputStream(f);
            byte[] buf = new byte[4096]; int n;
            while ((n = fis.read(buf)) != -1) baos.write(buf, 0, n);
            fis.close();
            body.setText(new String(baos.toByteArray(), "UTF-8"));
        } catch (Exception ignored) {}
        wrap.addView(body);
        new AlertDialog.Builder(this).setTitle("Edit " + f.getName()).setView(wrap)
            .setPositiveButton("Save", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                try { writeFileBytes(f, body.getText().toString().getBytes("UTF-8")); renderContent(); } catch (Exception ignored) {}
            }})
            .setNeutralButton("Rename", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                final EditText ne = new EditText(CreatorActivity.this); ne.setText(f.getName());
                new AlertDialog.Builder(CreatorActivity.this).setTitle("Rename").setView(ne)
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d2, int w2) {
                        String nn = ne.getText().toString().trim();
                        if (!nn.isEmpty()) { f.renameTo(new File(f.getParentFile(), nn)); renderContent(); }
                    }}).show();
            }})
            .setNegativeButton("Cancel", null).show();
    }

    // ================= PHOTO TAB =================
    private void renderPhotoTab() {
        content.addView(sec("1 · Draw & Paint a Photo"));
        content.addView(info("Draw freehand with brushes, add text, undo, and save as a PNG photo."));

        drawView = new DrawView(this);
        drawView.setBgColor(Color.parseColor("#14211E"));
        drawView.setPaintColor(drawColor);
        if (preservedDrawing != null) {
            final Bitmap saved = preservedDrawing.copy(Bitmap.Config.ARGB_8888, false);
            drawView.post(new Runnable() { public void run() { if (drawView != null) drawView.setBitmap(saved); }});
        }
        LinearLayout.LayoutParams dvlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
        drawView.setLayoutParams(dvlp);
        content.addView(drawView);

        // Color palette
        final int[] colors = {Color.WHITE, Color.BLACK, Color.parseColor("#3DDC97"), Color.parseColor("#FF5252"), Color.parseColor("#40C4FF"),
                Color.parseColor("#FFD740"), Color.parseColor("#E040FB"), Color.parseColor("#FF6E40")};
        LinearLayout palRow = buttonRow();
        for (final int col : colors) {
            TextView sw = new TextView(this);
            sw.setBackground(Ui.roundBg(col, 20, this));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(32), dp(32));
            slp.setMargins(dp(4), dp(4), dp(4), dp(4));
            sw.setLayoutParams(slp);
            sw.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { drawColor = col; drawView.setPaintColor(col); }});
            palRow.addView(sw);
        }
        content.addView(palRow);

        LinearLayout toolsRow = buttonRow();
        rowBtn(toolsRow, "Thin", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { drawView.setBrushSize(8f); }});
        rowBtn(toolsRow, "Medium", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { drawView.setBrushSize(18f); }});
        rowBtn(toolsRow, "Thick", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { drawView.setBrushSize(40f); }});
        rowBtn(toolsRow, "Undo", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { drawView.undo(); }});
        rowBtn(toolsRow, "Clear", Color.parseColor("#5A2525"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { drawView.clearCanvas(); }});
        content.addView(toolsRow);

        LinearLayout saveRow = buttonRow();
        rowBtn(saveRow, "Add Text", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) {
            final EditText et = new EditText(CreatorActivity.this);
            et.setHint("Text to put on photo");
            new AlertDialog.Builder(CreatorActivity.this).setTitle("Add Text").setView(et)
                .setPositiveButton("Draw", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    if (drawView != null) drawView.drawTextStamp(et.getText().toString(), drawColor);
                }}).setNegativeButton("Cancel", null).show();
        }});
        rowBtn(saveRow, "Save Drawing", GREEN, Color.BLACK, new View.OnClickListener() { public void onClick(View v) {
            if (drawView != null) saveBitmapPng(drawView.getCanvasBitmap(), "draw");
        }});
        rowBtn(saveRow, "→ Animate", Color.parseColor("#1E6F5C"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) {
            if (drawView != null) preservedDrawing = drawView.getCanvasBitmap();
            videoStyle = "drawing";
            tab = 2; refreshTabs(); renderContent();
        }});
        content.addView(saveRow);

        // Prompt art generator
        content.addView(sec("2 · Generate a Photo from a Text Prompt"));
        content.addView(info("Creates original procedural art on your device based on your words (space, sunset, neon, mandala…)."));
        final EditText promptIn = field("Describe the photo (e.g. neon space planet)", 2);
        promptIn.setText(generatedPrompt);
        content.addView(promptIn);

        final String[] styles = {"auto", "space", "sunset", "neon", "mandala"};
        final String[] labels = {"Auto style", "Space", "Sunset", "Neon", "Mandala"};
        LinearLayout styleRow = buttonRow();
        for (int i = 0; i < styles.length; i++) {
            final String st = styles[i];
            rowBtn(styleRow, labels[i], st.equals(generatedStyle) ? GREEN : Color.parseColor("#24302E"), st.equals(generatedStyle) ? Color.BLACK : Color.WHITE,
                    new View.OnClickListener() { public void onClick(View v) { generatedStyle = st; renderContent(); }});
        }
        content.addView(styleRow);

        LinearLayout genRow = buttonRow();
        rowBtn(genRow, withCaption ? "Caption: ON" : "Caption: OFF", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) {
            withCaption = !withCaption; renderContent();
        }});
        rowBtn(genRow, "Generate Photo", GREEN, Color.BLACK, new View.OnClickListener() { public void onClick(View v) {
            String p = promptIn.getText().toString().trim();
            generatedPrompt = p;
            generatedPreview = ArtGenerator.generate(1024, 1024, p, generatedStyle, 0.35f, withCaption);
            renderContent();
        }});
        content.addView(genRow);

        if (generatedPreview != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(generatedPreview);
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            iv.setBackgroundColor(Color.BLACK);
            LinearLayout.LayoutParams ivlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(280));
            iv.setLayoutParams(ivlp);
            content.addView(iv);

            LinearLayout gsave = buttonRow();
            rowBtn(gsave, "Save Generated Photo", GREEN, Color.BLACK, new View.OnClickListener() { public void onClick(View v) {
                saveBitmapPng(generatedPreview, "art");
            }});
            content.addView(gsave);
        }

        // Saved photos gallery
        content.addView(sec("Your Created Photos"));
        File[] files = dirFor(1).listFiles();
        if (files == null || files.length == 0) {
            content.addView(info("No photos created yet."));
            return;
        }
        Arrays.sort(files, new Comparator<File>() { public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); } });
        for (final File f : files) {
            LinearLayout c = card();
            Bitmap bmp = decodeSmall(f.getAbsolutePath());
            if (bmp != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bmp);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
                iv.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openFile(f, "image/png"); }});
                c.addView(iv);
            }
            TextView name = new TextView(this);
            name.setText(f.getName());
            name.setTextColor(Color.WHITE);
            name.setTextSize(12);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.setMargins(0, dp(6), 0, 0);
            name.setLayoutParams(nlp);
            c.addView(name);

            LinearLayout row = buttonRow();
            rowBtn(row, "Attach", Color.parseColor("#1E6F5C"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { attachOrOpen(f, "image"); }});
            rowBtn(row, "Open", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { openFile(f, "image/png"); }});
            rowBtn(row, "Export", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { exportFile(f, "image/png"); }});
            rowBtn(row, "Delete", Color.parseColor("#5A2525"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { f.delete(); renderContent(); }});
            c.addView(row);
            content.addView(c);
        }
    }

    private Bitmap decodeSmall(String path) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        o.inSampleSize = Math.max(1, Math.max(o.outWidth, o.outHeight) / 640);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(path, o);
    }

    // ================= VIDEO TAB =================
    private void renderVideoTab() {
        content.addView(sec("Create a Real Video (.mp4)"));
        content.addView(info("Encodes an actual H.264 MP4 video file on your device using Android's hardware encoder. Choose a style, prompt or text, and duration."));

        final EditText promptIn = field("Prompt for video theme (e.g. space planet journey) — for Text Slides, put each slide on its own line", 3);
        promptIn.setText(generatedPrompt);
        content.addView(promptIn);

        final String[] vstyles = {"space", "sunset", "neon", "mandala", "text", "drawing"};
        final String[] vlabels = {"Space", "Sunset", "Neon", "Mandala", "Text Slides", "My Drawing"};
        LinearLayout srow = buttonRow();
        for (int i = 0; i < vstyles.length; i++) {
            final String st = vstyles[i];
            rowBtn(srow, vlabels[i], st.equals(videoStyle) ? GREEN : Color.parseColor("#24302E"), st.equals(videoStyle) ? Color.BLACK : Color.WHITE,
                    new View.OnClickListener() { public void onClick(View v) { generatedPrompt = promptIn.getText().toString(); videoStyle = st; renderContent(); }});
        }
        content.addView(srow);

        content.addView(info("Duration:"));
        LinearLayout drow = buttonRow();
        final int[] durations = {3, 5, 8, 12};
        for (final int dur : durations) {
            rowBtn(drow, dur + " sec", dur == videoDurationSec ? GREEN : Color.parseColor("#24302E"), dur == videoDurationSec ? Color.BLACK : Color.WHITE,
                    new View.OnClickListener() { public void onClick(View v) { videoDurationSec = dur; renderContent(); }});
        }
        content.addView(drow);

        LinearLayout capRow = buttonRow();
        rowBtn(capRow, withCaption ? "Prompt Caption: ON" : "Prompt Caption: OFF", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) {
            withCaption = !withCaption; renderContent();
        }});
        content.addView(capRow);

        videoProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        videoProgressBar.setMax(100);
        videoProgressBar.setProgress(0);
        content.addView(videoProgressBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        videoStatusView = new TextView(this);
        videoStatusView.setText(generatingVideo ? "Encoding video…" : "Ready to create video");
        videoStatusView.setTextColor(Color.parseColor("#9BB8AE"));
        videoStatusView.setTextSize(12);
        videoStatusView.setPadding(0, dp(6), 0, dp(6));
        content.addView(videoStatusView);

        LinearLayout vrow = buttonRow();
        TextView genBtn = Ui.button(this, generatingVideo ? "Encoding…" : "Create Video (.mp4)", generatingVideo ? Color.GRAY : GREEN, Color.BLACK);
        genBtn.setTypeface(null, 1);
        genBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (generatingVideo) return;
            String p = promptIn.getText().toString().trim();
            startVideoCreation(p, videoStyle, videoDurationSec, withCaption);
        }});
        vrow.addView(genBtn);
        content.addView(vrow);

        // Saved videos
        content.addView(sec("Your Created Videos"));
        File[] files = dirFor(2).listFiles();
        if (files == null || files.length == 0) {
            content.addView(info("No videos created yet."));
            return;
        }
        Arrays.sort(files, new Comparator<File>() { public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); } });
        for (final File f : files) {
            LinearLayout c = card();
            final TextView meta = new TextView(this);
            meta.setText(f.getName() + " · " + (f.length() / 1024) + " KB");
            meta.setTextColor(Color.WHITE);
            meta.setTextSize(13);
            c.addView(meta);

            Bitmap thumb = videoThumbnail(f.getAbsolutePath());
            if (thumb != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(thumb);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)));
                iv.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { playVideoDialog(f); }});
                c.addView(iv);
            }

            LinearLayout row1 = buttonRow();
            rowBtn(row1, "▶ Play", Color.parseColor("#1E6F5C"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { playVideoDialog(f); }});
            rowBtn(row1, "Attach", Color.parseColor("#24302E"), GREEN, new View.OnClickListener() { public void onClick(View v) { attachOrOpen(f, "video"); }});
            rowBtn(row1, "Export", Color.parseColor("#24302E"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { exportFile(f, "video/mp4"); }});
            rowBtn(row1, "Delete", Color.parseColor("#5A2525"), Color.WHITE, new View.OnClickListener() { public void onClick(View v) { f.delete(); renderContent(); }});
            c.addView(row1);
            content.addView(c);
        }
    }

    private Bitmap videoThumbnail(String path) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(path);
            Bitmap b = mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            return b;
        } catch (Exception e) { return null; }
        finally { try { mmr.release(); } catch (Exception ignored) {} }
    }

    private void playVideoDialog(File f) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(Color.BLACK);
        final VideoView vv = new VideoView(this);
        vv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
        MediaController mc = new MediaController(this);
        vv.setMediaController(mc);
        vv.setVideoURI(SimpleFileProvider.uriForFile(this, f));
        wrap.addView(vv);
        final AlertDialog dlg = new AlertDialog.Builder(this).setView(wrap)
            .setPositiveButton("Close", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { vv.stopPlayback(); }})
            .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() { public void onDismiss(DialogInterface d) { try { vv.stopPlayback(); } catch (Exception ignored) {} }});
        dlg.show();
        vv.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
            public void onPrepared(android.media.MediaPlayer mp) { vv.start(); }
        });
    }

    private void startVideoCreation(final String prompt, final String style, final int durationSec, final boolean caption) {
        if (style.equals("drawing") && drawView != null) preservedDrawing = drawView.getCanvasBitmap();
        final Bitmap drawingSource = preservedDrawing != null ? preservedDrawing.copy(Bitmap.Config.ARGB_8888, false) : null;

        generatingVideo = true;
        renderContent();
        final String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        final File out = new File(dirFor(2), "video_" + ts + ".mp4");
        final int fps = 24;
        final int totalFrames = durationSec * fps;
        final String[] slides = prompt.isEmpty() ? new String[]{"MyLocal"} : prompt.split("\\n+");

        final ProgressDialog pd = new ProgressDialog(this);
        pd.setTitle("Creating MP4 video…");
        pd.setMessage("Encoding frames locally on your device");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();

        new Thread(new Runnable() { public void run() {
            try {
                Mp4Encoder.encode(out, 640, 480, fps, totalFrames, new Mp4Encoder.FrameSource() {
                    public Bitmap getFrame(int idx, int total) {
                        float t = idx / (float) total;
                        if (style.equals("text")) {
                            int slideCount = Math.max(1, slides.length);
                            int sIdx = (int) ((long) idx * slideCount / total);
                            if (sIdx >= slideCount) sIdx = slideCount - 1;
                            float localT = ((idx % Math.max(1, total / slideCount)) / (float) Math.max(1, total / slideCount));
                            return ArtGenerator.textSlide(640, 480, slides[sIdx].trim(), sIdx, localT);
                        } else if (style.equals("drawing") && drawingSource != null) {
                            return renderDrawingFrame(drawingSource, prompt, t, caption);
                        } else {
                            return ArtGenerator.generate(640, 480, prompt, style, t, caption);
                        }
                    }
                }, new Mp4Encoder.ProgressListener() {
                    public void onProgress(final int percent) {
                        runOnUiThread(new Runnable() { public void run() { pd.setProgress(percent); }});
                    }
                });
                runOnUiThread(new Runnable() { public void run() {
                    generatingVideo = false;
                    pd.dismiss();
                    renderContent();
                    toast("Video created! Saved as " + out.getName());
                }});
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    generatingVideo = false;
                    pd.dismiss();
                    renderContent();
                    new AlertDialog.Builder(CreatorActivity.this).setTitle("Video creation failed")
                        .setMessage(String.valueOf(e.getMessage()))
                        .setPositiveButton("OK", null).show();
                }});
            }
        }}).start();
    }

    private Bitmap renderDrawingFrame(Bitmap base, String prompt, float t, boolean caption) {
        Bitmap out = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0, 0, 640, 480, Color.parseColor("#0E2A23"), Color.parseColor("#1C1230"), android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 640, 480, p);
        p.setShader(null);
        float scale = 0.72f + 0.18f * (float) Math.sin(t * Math.PI);
        float w = 520 * scale, h = 380 * scale;
        float dx = (float) Math.sin(t * Math.PI * 2) * 40f;
        android.graphics.RectF dst = new android.graphics.RectF(320 - w / 2f + dx, 240 - h / 2f, 320 + w / 2f + dx, 240 + h / 2f);
        c.drawBitmap(base, null, dst, p);
        if (caption && !prompt.isEmpty()) {
            p.setColor(Color.WHITE);
            p.setTextSize(26f);
            p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            p.setShadowLayer(6, 0, 2, Color.BLACK);
            c.drawText(prompt, 24, 450, p);
        }
        return out;
    }
}
