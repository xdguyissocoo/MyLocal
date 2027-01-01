package com.mylocal.create;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class ArtGenerator {
    public static final String[] STYLES = {"auto", "space", "sunset", "neon", "mandala"};

    public static int detectStyle(String prompt, String requested) {
        if (requested != null && !"auto".equals(requested)) {
            for (int i = 1; i < STYLES.length; i++) if (STYLES[i].equals(requested)) return i;
        }
        String p = prompt == null ? "" : prompt.toLowerCase();
        if (p.contains("space") || p.contains("star") || p.contains("galaxy") || p.contains("planet") || p.contains("nebula") || p.contains("sky")) return 1;
        if (p.contains("sunset") || p.contains("beach") || p.contains("mountain") || p.contains("ocean") || p.contains("nature") || p.contains("land") || p.contains("sea")) return 2;
        if (p.contains("neon") || p.contains("cyber") || p.contains("grid") || p.contains("city") || p.contains("future") || p.contains("tech")) return 3;
        if (p.contains("flower") || p.contains("mandala") || p.contains("spiral") || p.contains("fractal") || p.contains("pattern")) return 4;
        return 1 + Math.abs(prompt == null ? 0 : prompt.hashCode()) % 4;
    }

    public static Bitmap generate(int width, int height, String prompt, String style, float t, boolean withCaption) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        int idx = detectStyle(prompt, style);
        long seed = (prompt == null ? "" : prompt).hashCode() * 31L + 7L;
        if (idx == 1) drawSpace(c, width, height, prompt, t, seed);
        else if (idx == 2) drawSunset(c, width, height, prompt, t, seed);
        else if (idx == 3) drawNeon(c, width, height, prompt, t, seed);
        else drawMandala(c, width, height, prompt, t, seed);

        if (withCaption && prompt != null && !prompt.trim().isEmpty()) {
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(Color.WHITE);
            tp.setTextSize(width * 0.045f);
            tp.setTypeface(Typeface.DEFAULT_BOLD);
            tp.setShadowLayer(8, 0, 2, Color.BLACK);
            drawWrappedBottom(c, prompt.trim(), width, height, tp);
        }
        return bmp;
    }

    private static void drawWrappedBottom(Canvas c, String text, int w, int h, Paint p) {
        String[] words = text.split("\\s+");
        List<String> lines = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (String word : words) {
            if (cur.length() > 0 && p.measureText(cur.toString() + " " + word) > w * 0.88f) {
                lines.add(cur.toString()); cur = new StringBuilder(word);
            } else {
                if (cur.length() > 0) cur.append(" ");
                cur.append(word);
            }
        }
        if (cur.length() > 0) lines.add(cur.toString());
        float y = h - (lines.size() * p.getTextSize() * 1.2f) - h * 0.04f;
        for (String line : lines) {
            c.drawText(line, w / 2f, y, p); y += p.getTextSize() * 1.2f;
        }
    }

    private static void drawSpace(Canvas c, int w, int h, String prompt, float t, long seed) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(Color.parseColor("#050814"));

        // nebula glows
        Random rng = new Random(seed);
        int[] nebCols = {Color.parseColor("#3D1E6D"), Color.parseColor("#124E5A"), Color.parseColor("#6B1D4A")};
        for (int i = 0; i < 6; i++) {
            float cx = rng.nextFloat() * w, cy = rng.nextFloat() * h, r = (0.2f + rng.nextFloat() * 0.35f) * w;
            int col = nebCols[i % nebCols.length];
            p.setShader(new RadialGradient(cx, cy, r, Color.argb(90, Color.red(col), Color.green(col), Color.blue(col)), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, p);
        }
        p.setShader(null);

        // stars flying toward viewer
        int starCount = 320;
        for (int i = 0; i < starCount; i++) {
            float sx = rng.nextFloat() - 0.5f;
            float sy = rng.nextFloat() - 0.5f;
            float z0 = rng.nextFloat();
            float speed = 0.08f + rng.nextFloat() * 0.12f;
            float z = ((z0 - t * speed) % 1f + 1f) % 1f;
            float depth = 0.02f + z * 0.98f;
            float px = (w / 2f) + sx / depth * w * 0.5f;
            float py = (h / 2f) + sy / depth * h * 0.5f;
            float radius = Math.max(0.6f, (1f - z) * 3.2f);
            if (px < -10 || px > w + 10 || py < -10 || py > h + 10) continue;
            int alpha = (int) (255 * (1f - z));
            p.setColor(Color.argb(alpha, 230, 245, 255));
            c.drawCircle(px, py, radius, p);
        }

        // central planet
        float pr = Math.min(w, h) * 0.18f;
        float cx = w * (0.5f + (float) Math.sin(t * 6.28f) * 0.03f);
        float cy = h * 0.42f;
        p.setShader(new RadialGradient(cx - pr * 0.35f, cy - pr * 0.35f, pr * 1.6f,
                new int[]{Color.parseColor("#7CF3C8"), Color.parseColor("#2E8BC0"), Color.parseColor("#102A43")},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, pr, p);
        p.setShader(null);

        // planet ring
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(pr * 0.12f);
        p.setColor(Color.argb(170, 255, 200, 120));
        c.save();
        c.rotate(-18f + t * 20f, cx, cy);
        android.graphics.RectF rf = new android.graphics.RectF(cx - pr * 1.7f, cy - pr * 0.38f, cx + pr * 1.7f, cy + pr * 0.38f);
        c.drawOval(rf, p);
        c.restore();
        p.setStyle(Paint.Style.FILL);
    }

    private static void drawSunset(Canvas c, int w, int h, String prompt, float t, long seed) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{Color.parseColor("#1B1F4B"), Color.parseColor("#C94B62"), Color.parseColor("#FF9A5A")},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // sun
        float sunY = h * (0.62f - 0.08f * (float) Math.sin(t * 6.28f));
        p.setColor(Color.parseColor("#FFE3A3"));
        p.setShader(new RadialGradient(w * 0.5f, sunY, w * 0.28f, Color.parseColor("#FFE7B0"), Color.argb(0, 255, 200, 120), Shader.TileMode.CLAMP));
        c.drawCircle(w * 0.5f, sunY, w * 0.28f, p);
        p.setShader(null);
        c.drawCircle(w * 0.5f, sunY, w * 0.14f, p);

        // mountains
        Random rng = new Random(seed);
        int[] mCols = {Color.parseColor("#5C2B50"), Color.parseColor("#3A1F3D"), Color.parseColor("#1E1426")};
        for (int layer = 0; layer < 3; layer++) {
            p.setColor(mCols[layer]);
            Path path = new Path();
            float base = h * (0.55f + layer * 0.07f);
            path.moveTo(0, h);
            for (float x = 0; x <= w; x += w / 24f) {
                float y = base - (float) (Math.sin(x * 0.013f + layer * 2.1f + seed % 10) * 40f + rng.nextInt(25) - 12f) - layer * 6f;
                path.lineTo(x, y);
            }
            path.lineTo(w, h);
            path.close();
            c.drawPath(path, p);
        }

        // water
        p.setShader(new LinearGradient(0, h * 0.74f, 0, h, Color.parseColor("#3B2345"), Color.parseColor("#140C1E"), Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.74f, w, h, p);
        p.setShader(null);

        // water shimmer lines
        p.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < 45; i++) {
            float yy = h * 0.75f + i * (h * 0.25f / 45f);
            int a = 40 + (i % 5) * 15;
            p.setColor(Color.argb(a, 255, 190, 130));
            p.setStrokeWidth(2f);
            Path wave = new Path();
            for (float x = 0; x <= w; x += 16f) {
                float dy = (float) Math.sin(x * 0.03f + i * 0.7f + t * 20f) * 3f;
                if (x == 0) wave.moveTo(x, yy + dy); else wave.lineTo(x, yy + dy);
            }
            c.drawPath(wave, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private static void drawNeon(Canvas c, int w, int h, String prompt, float t, long seed) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(Color.parseColor("#07030F"));

        float cx = w * 0.5f, cy = h * 0.46f;
        // radial rays
        for (int i = 0; i < 28; i++) {
            double angle = i * (Math.PI * 2 / 28) + t * 2.0;
            int col = Color.HSVToColor(new float[]{((i * 14f) + t * 120f) % 360f, 1f, 1f});
            p.setColor(Color.argb(55, Color.red(col), Color.green(col), Color.blue(col)));
            p.setStrokeWidth(6f);
            c.drawLine(cx, cy, cx + (float) Math.cos(angle) * w, cy + (float) Math.sin(angle) * w, p);
        }

        // concentric neon rings
        p.setStyle(Paint.Style.STROKE);
        for (int i = 1; i <= 10; i++) {
            float frac = ((i / 10f) - (t * 0.5f)) % 1f;
            if (frac < 0) frac += 1f;
            float r = frac * w * 0.65f;
            int col = Color.HSVToColor(new float[]{(i * 36f + t * 180f) % 360f, 0.85f, 1f});
            p.setColor(Color.argb(230, Color.red(col), Color.green(col), Color.blue(col)));
            p.setStrokeWidth(3f + (1f - frac) * 8f);
            c.drawCircle(cx, cy, r, p);
        }
        p.setStyle(Paint.Style.FILL);

        // perspective grid at bottom
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Color.parseColor("#FF2BD6"));
        p.setStrokeWidth(2f);
        float horizon = h * 0.68f;
        c.drawLine(0, horizon, w, horizon, p);
        for (int i = -12; i <= 12; i++) {
            c.drawLine(cx + i * 12f, horizon, cx + i * w * 0.22f, h, p);
        }
        for (int i = 0; i < 14; i++) {
            float prog = ((i / 14f) + (t * 0.7f)) % 1f;
            float y = horizon + (h - horizon) * prog * prog;
            c.drawLine(0, y, w, y, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    private static void drawMandala(Canvas c, int w, int h, String prompt, float t, long seed) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(Color.parseColor("#0D1321"));
        float cx = w / 2f, cy = h / 2f;
        float maxR = Math.min(w, h) * 0.44f;

        for (int ring = 6; ring >= 1; ring--) {
            float rr = maxR * (ring / 6f);
            int petals = 8 + ring * 2;
            float baseHue = ((ring * 55f + seed % 360) + t * 90f) % 360f;
            for (int k = 0; k < petals; k++) {
                double angle = (k * Math.PI * 2 / petals) + t * (ring % 2 == 0 ? 3.14 : -3.14);
                float px = cx + (float) Math.cos(angle) * rr;
                float py = cy + (float) Math.sin(angle) * rr;
                int col = Color.HSVToColor(Color.alpha(140), new float[]{baseHue, 0.85f, 0.95f});
                p.setColor(col);
                float r2 = rr * (0.38f + 0.12f * (float) Math.sin(t * 6.28f + ring));
                c.drawCircle(px, py, r2, p);
            }
        }
        p.setColor(Color.parseColor("#FFE66D"));
        c.drawCircle(cx, cy, maxR * 0.12f, p);
    }

    /** Text slide frame for video slideshow creation */
    public static Bitmap textSlide(int w, int h, String text, int slideIndex, float t) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] palettes = {
            Color.parseColor("#1B2A4A"), Color.parseColor("#2D1452"), Color.parseColor("#123F36"), Color.parseColor("#4A1D33")
        };
        int bg1 = palettes[slideIndex % palettes.length];
        int bg2 = Color.parseColor("#0D1413");
        p.setShader(new LinearGradient(0, 0, w, h, bg1, bg2, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // decorative accent bar
        p.setColor(Color.parseColor("#3DDC97"));
        c.drawRect(w * 0.08f, h * 0.2f, w * 0.12f, h * 0.8f, p);

        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        float scale = 0.92f + 0.08f * (float) Math.sin(t * Math.PI);
        p.setTextSize(Math.min(w, h) * 0.07f * scale);

        String[] words = (text == null || text.trim().isEmpty() ? "MyLocal" : text.trim()).split("\\s+");
        List<String> lines = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (String word : words) {
            if (cur.length() > 0 && p.measureText(cur.toString() + " " + word) > w * 0.78f) {
                lines.add(cur.toString()); cur = new StringBuilder(word);
            } else { if (cur.length() > 0) cur.append(" "); cur.append(word); }
        }
        if (cur.length() > 0) lines.add(cur.toString());
        if (lines.size() > 9) lines = lines.subList(0, 9);

        float totalH = lines.size() * p.getTextSize() * 1.3f;
        float y = (h - totalH) / 2f + p.getTextSize();
        for (String line : lines) { c.drawText(line, w * 0.16f, y, p); y += p.getTextSize() * 1.3f; }
        return bmp;
    }
}
