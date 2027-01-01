package com.mylocal.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public class DrawView extends View {
    private Bitmap bitmap;
    private Canvas canvas;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Path path = new Path();
    private final List<Bitmap> undoStack = new ArrayList<Bitmap>();
    private int paintColor = Color.WHITE;
    private float strokeWidth = 12f;
    private int bgColor = Color.parseColor("#14211E");

    public DrawView(Context ctx) { super(ctx); init(); }
    public DrawView(Context ctx, AttributeSet attrs) { super(ctx, attrs); init(); }

    private void init() {
        paint.setColor(paintColor);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(strokeWidth);
        setBackgroundColor(Color.BLACK);
    }

    public void setPaintColor(int color) { paintColor = color; paint.setColor(color); }
    public void setBrushSize(float px) { strokeWidth = px; paint.setStrokeWidth(px); }
    public void setBgColor(int color) { bgColor = color; }

    public void clearCanvas() {
        pushUndo();
        ensureBitmap();
        canvas.drawColor(bgColor);
        invalidate();
    }

    public void undo() {
        if (!undoStack.isEmpty()) {
            Bitmap last = undoStack.remove(undoStack.size() - 1);
            if (bitmap != null) bitmap.recycle();
            bitmap = last;
            canvas = new Canvas(bitmap);
            invalidate();
        }
    }

    public Bitmap getCanvasBitmap() { ensureBitmap(); return bitmap.copy(Bitmap.Config.ARGB_8888, false); }

    public void setBitmap(Bitmap b) {
        if (b == null) return;
        ensureBitmap();
        pushUndo();
        canvas.drawColor(bgColor);
        android.graphics.Rect dst = new android.graphics.Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
        canvas.drawBitmap(b, null, dst, null);
        invalidate();
    }

    public void drawTextStamp(String text, int color) {
        ensureBitmap();
        pushUndo();
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(color);
        tp.setTextSize(bitmap.getWidth() * 0.08f);
        tp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(text, bitmap.getWidth() / 2f, bitmap.getHeight() / 2f, tp);
        invalidate();
    }

    private void pushUndo() {
        ensureBitmap();
        undoStack.add(bitmap.copy(Bitmap.Config.ARGB_8888, false));
        if (undoStack.size() > 10) {
            Bitmap old = undoStack.remove(0);
            old.recycle();
        }
    }

    private void ensureBitmap() {
        if (bitmap == null) {
            int w = Math.max(480, getWidth() > 0 ? getWidth() : 800);
            int h = Math.max(480, getHeight() > 0 ? getHeight() : 800);
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bitmap);
            canvas.drawColor(bgColor);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (bitmap == null && w > 0 && h > 0) {
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bitmap);
            canvas.drawColor(bgColor);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        ensureBitmap();
        c.drawBitmap(bitmap, 0, 0, null);
    }

    private float lastX, lastY;

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                ensureBitmap();
                pushUndo();
                path.reset();
                path.moveTo(x, y);
                lastX = x; lastY = y;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = Math.abs(x - lastX), dy = Math.abs(y - lastY);
                if (dx >= 2 || dy >= 2) {
                    path.quadTo(lastX, lastY, (x + lastX) / 2, (y + lastY) / 2);
                    canvas.drawPath(path, paint);
                    lastX = x; lastY = y;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                canvas.drawPath(path, paint);
                path.reset();
                invalidate();
                return true;
        }
        return super.onTouchEvent(event);
    }
}
