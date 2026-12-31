package id.labelqu;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

/** Pratinjau gambar dengan kotak crop; geser sudut terdekat. */
public class CropView extends View {
    private final Bitmap image;
    private final RectF box;   // dalam piksel gambar
    private float scale = 1, left = 0;
    private boolean moveLeft, moveTop, moveRight, moveBottom;
    private float lastX, lastY;

    public CropView(Context c, Bitmap image) {
        super(c);
        this.image = image;
        box = new RectF(0, 0, image.getWidth(), image.getHeight());
    }

    Rect selection() {
        int l = Math.min((int) box.left, image.getWidth() - 1);
        int t = Math.min((int) box.top, image.getHeight() - 1);
        return new Rect(l, t,
                Math.max(l + 1, Math.min(image.getWidth(), Math.round(box.right))),
                Math.max(t + 1, Math.min(image.getHeight(), Math.round(box.bottom))));
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws);
        int max = getResources().getDisplayMetrics().heightPixels / 2;
        scale = Math.min((w - 80) / (float) image.getWidth(), (max - 80) / (float) image.getHeight());
        left = (w - image.getWidth() * scale) / 2;
        setMeasuredDimension(w, Math.round(image.getHeight() * scale) + 80);
    }

    @Override protected void onDraw(Canvas c) {
        c.translate(left, 40);
        c.drawBitmap(image, null, new RectF(0, 0, image.getWidth() * scale, image.getHeight() * scale),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        RectF r = new RectF(box.left * scale, box.top * scale, box.right * scale, box.bottom * scale);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLUE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5);
        c.drawRect(r, p);
        p.setStyle(Paint.Style.FILL);
        for (float x : new float[]{r.left, r.centerX(), r.right})
            for (float y : new float[]{r.top, r.centerY(), r.bottom})
                if (x != r.centerX() || y != r.centerY()) c.drawCircle(x, y, 22, p);
    }

    /** Sudut atau sisi mengubah ukuran kotak; bagian tengah memindahkannya. */
    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = (e.getX() - left) / scale, y = (e.getY() - 40) / scale;
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            float near = 48 / scale;
            moveLeft = Math.abs(x - box.left) < near && Math.abs(x - box.left) <= Math.abs(x - box.right);
            moveRight = !moveLeft && Math.abs(x - box.right) < near;
            moveTop = Math.abs(y - box.top) < near && Math.abs(y - box.top) <= Math.abs(y - box.bottom);
            moveBottom = !moveTop && Math.abs(y - box.bottom) < near;
            getParent().requestDisallowInterceptTouchEvent(true);
        } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
            float min = 48 / scale;
            if (moveLeft) box.left = Math.max(0, Math.min(x, box.right - min));
            if (moveRight) box.right = Math.min(image.getWidth(), Math.max(x, box.left + min));
            if (moveTop) box.top = Math.max(0, Math.min(y, box.bottom - min));
            if (moveBottom) box.bottom = Math.min(image.getHeight(), Math.max(y, box.top + min));
            if (!moveLeft && !moveRight && !moveTop && !moveBottom)
                box.offset(Math.max(-box.left, Math.min(x - lastX, image.getWidth() - box.right)),
                        Math.max(-box.top, Math.min(y - lastY, image.getHeight() - box.bottom)));
        }
        lastX = x;
        lastY = y;
        invalidate();
        return true;
    }
}
