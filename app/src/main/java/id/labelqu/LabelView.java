package id.labelqu;

import android.content.Context;
import android.graphics.*;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import java.util.*;
import org.json.*;

/** Kanvas label; semua koordinat dalam dot printer. */
public class LabelView extends View {
    public static final class Item {
        String type, data;
        int x = 16, y = 16, w, h;
        Bitmap image;
        boolean locked; // halaman dokumen: tidak bisa dipilih atau digeser
        int fade; // watermark: 0 = penuh, 1 = sedang, 2 = tipis
        Item(String type, String data, int w, int h) {
            this.type = type; this.data = data; this.w = w; this.h = h;
        }
    }

    final List<Item> items = new ArrayList<>();
    Item selected;
    int widthMm = 100, heightMm = 120;
    private float scale = 1, offset, lastX, lastY;
    private boolean resizing;
    float heightFraction = 0.45f;

    void clear() { items.clear(); selected = null; requestLayout(); invalidate(); }

    public LabelView(Context c) { super(c); }

    int dotsW() { return widthMm * 8; }
    int dotsH() { return heightMm * 8; }

    void add(Item i) { items.add(i); selected = i; invalidate(); }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws);
        scale = w / (float) dotsW();
        int h = Math.round(dotsH() * scale);
        int max = Math.round(getResources().getDisplayMetrics().heightPixels * heightFraction);
        if (h > max) { h = max; scale = h / (float) dotsH(); }
        offset = (w - dotsW() * scale) / 2;
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas c) {
        c.translate(offset, 0);
        c.scale(scale, scale);
        Paint p = new Paint();
        p.setColor(Color.WHITE);
        c.drawRect(0, 0, dotsW(), dotsH(), p);
        for (Item i : items) draw(c, i);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2);
        p.setColor(Color.GRAY);
        c.drawRect(0, 0, dotsW(), dotsH(), p);
        if (selected != null) {
            p.setColor(Color.BLUE);
            c.drawRect(selected.x, selected.y, selected.x + selected.w, selected.y + selected.h, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(selected.x + selected.w, selected.y + selected.h, 22 / scale, p);
        }
    }

    Bitmap render() { return render(null, null); }

    /** Render cetak; gambar milik target bisa diganti (halaman PDF lain) tanpa mengubah editor. */
    Bitmap render(Item target, Item replacement) {
        Bitmap b = Bitmap.createBitmap(dotsW(), dotsH(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        for (Item i : items) draw(c, i == target ? replacement : i);
        return b;
    }

    /** DARKEN membuat latar putih logo tembus; pola titik mengatur ketebalannya. */
    private void drawLogo(Canvas c, Item i) {
        if (i.image == null) return;
        Rect r = new Rect(i.x, i.y, i.x + i.w, i.y + i.h);
        Paint layer = new Paint();
        layer.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DARKEN));
        c.saveLayer(new RectF(r), layer);
        Paint p = new Paint();
        p.setFilterBitmap(true);
        c.drawBitmap(i.image, null, r, p);
        if (i.fade > 0) {
            Bitmap tile = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            tile.setPixel(0, 0, Color.BLACK);
            if (i.fade == 1) tile.setPixel(1, 1, Color.BLACK);
            Paint mask = new Paint();
            mask.setShader(new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            c.drawRect(r, mask);
        }
        c.restore();
    }

    private void draw(Canvas c, Item i) {
        Paint p = new Paint();
        p.setColor(Color.BLACK);
        p.setFilterBitmap(true);
        if (i.type.equals("TEXT")) {
            p.setAntiAlias(true);
            p.setTextSize(i.h);
            i.w = Math.max(1, (int) p.measureText(i.data));
            c.drawText(i.data, i.x, i.y + i.h * 0.82f, p);
        } else if (i.type.equals("IMAGE")) {
            if (i.image != null)
                c.drawBitmap(i.image, null, new Rect(i.x, i.y, i.x + i.w, i.y + i.h), p);
        } else if (i.type.equals("LOGO")) {
            drawLogo(c, i);
        } else {
            try {
                BitMatrix m = encode(i.type, i.data);
                boolean qr = i.type.equals("QR_CODE");
                // Skala bilangan bulat agar garis barcode tajam dan bisa dipindai.
                int sx = Math.max(1, i.w / m.getWidth());
                int sy = qr ? Math.max(1, i.h / m.getHeight()) : i.h;
                if (qr) sx = sy = Math.min(sx, sy);
                for (int x = 0; x < m.getWidth(); x++)
                    for (int y = 0; y < m.getHeight(); y++)
                        if (m.get(x, y))
                            c.drawRect(i.x + x * sx, i.y + y * sy,
                                    i.x + (x + 1) * sx, i.y + (y + 1) * sy, p);
            } catch (Exception e) {
                p.setTextSize(20);
                c.drawText("Data tidak valid", i.x, i.y + 20, p);
            }
        }
    }

    static BitMatrix encode(String type, String data) throws Exception {
        Map<EncodeHintType, Object> hints = new HashMap<>();
        hints.put(EncodeHintType.MARGIN, 0);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        return new MultiFormatWriter().encode(data, BarcodeFormat.valueOf(type), 1, 1, hints);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = (e.getX() - offset) / scale, y = e.getY() / scale;
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            resizing = selected != null
                    && Math.hypot(x - selected.x - selected.w, y - selected.y - selected.h) < 40 / scale;
            if (!resizing) {
                selected = null;
                for (Item i : items)
                    if (!i.locked && x >= i.x && x <= i.x + i.w && y >= i.y && y <= i.y + i.h) selected = i;
            }
            getParent().requestDisallowInterceptTouchEvent(selected != null);
        } else if (e.getAction() == MotionEvent.ACTION_MOVE && selected != null) {
            if (resizing) resize(selected, x - selected.x, y - selected.y);
            else {
                selected.x += Math.round(x - lastX);
                selected.y += Math.round(y - lastY);
            }
        }
        lastX = x; lastY = y;
        invalidate();
        return true;
    }

    private void resize(Item i, float w, float h) {
        if (i.type.equals("TEXT")) i.h = Math.max(16, Math.round(h));
        else if (i.image != null) { // gambar: proporsi tetap
            i.w = Math.max(24, Math.round(w));
            i.h = Math.max(1, Math.round(i.w * i.image.getHeight() / (float) i.image.getWidth()));
        } else {
            i.w = Math.max(24, Math.round(w));
            i.h = Math.max(24, Math.round(h));
        }
    }

    String toJson() throws JSONException {
        JSONArray a = new JSONArray();
        for (Item i : items)
            a.put(new JSONObject().put("t", i.type).put("d", i.data)
                    .put("x", i.x).put("y", i.y).put("w", i.w).put("h", i.h).put("f", i.fade));
        return new JSONObject().put("w", widthMm).put("h", heightMm).put("items", a).toString();
    }

    void load(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        widthMm = o.getInt("w");
        heightMm = o.getInt("h");
        items.clear();
        selected = null;
        JSONArray a = o.getJSONArray("items");
        for (int n = 0; n < a.length(); n++) {
            JSONObject j = a.getJSONObject(n);
            Item i = new Item(j.getString("t"), j.getString("d"), j.getInt("w"), j.getInt("h"));
            i.x = j.getInt("x");
            i.y = j.getInt("y");
            i.fade = j.optInt("f", 0);
            if (i.type.equals("IMAGE") || i.type.equals("LOGO")) {
                byte[] bytes = Base64.decode(i.data, Base64.DEFAULT);
                i.image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            }
            items.add(i);
        }
        requestLayout();
        invalidate();
    }
}
