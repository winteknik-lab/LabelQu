package id.labelqu;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final String USB_PERMISSION = "id.labelqu.USB_PERMISSION";
    private static final int ACCENT = 0xFF0F766E, SOFT = 0xFFE6F2F0, BG = 0xFFF4F6F6, PAPER_BACK = 0xFFB9C1C1;
    private static final int HOME = 0, EDITOR = 1, DOC = 2, PRINT = 3, TEMPLATES = 4, MINE = 5, CONNECT = 6;
    private static final String[] LANGUAGES = {"TSPL", "ZPL", "EPL"};

    private int screen = HOME, backTo = HOME;
    private LabelView editor, doc, active;
    private Runnable pendingPrint; // dijalankan setelah izin USB diberikan
    private final AtomicBoolean printing = new AtomicBoolean();
    private BluetoothSocket socket; // dibiarkan terbuka agar cetakan berikutnya langsung jalan
    private String socketAddress;

    // Dokumen yang sedang dicetak (PDF atau gambar)
    private Uri docUri;
    private String docName = "";
    private boolean docPdf;
    private String pageRange = ""; // kosong = semua halaman
    private int docPages = 1, cropMode = 0; // 0 tidak, 1 otomatis, 2 manual
    private RectF cropBox = new RectF(0, 0, 1, 1);
    private Bitmap raw; // halaman pertama sebelum disunting
    private LabelView.Item docItem;

    // Pengaturan cetak
    private int previewPage, copies = 1;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            boolean ok = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            Runnable next = pendingPrint;
            pendingPrint = null;
            if (!ok) toast("Izin USB ditolak");
            else if (next != null) next.run();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getActionBar() != null) getActionBar().hide();
        getWindow().setStatusBarColor(ACCENT);
        editor = new LabelView(this);
        doc = new LabelView(this);
        doc.heightFraction = 0.42f;
        doc.turned = editor.turned = landscape();
        doc.setBackgroundColor(PAPER_BACK);
        editor.setBackgroundColor(PAPER_BACK);
        restoreLayout();
        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, filter);
        IntentFilter links = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        links.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        links.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(linkReceiver, links, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(linkReceiver, links);
        showHome();
        handleShared(getIntent());
    }

    @Override protected void onPause() {
        saveLayout();
        super.onPause();
    }

    /** Menyimpan ukuran kertas serta posisi tanda air pada layar cetak (tanpa halaman resi). */
    private void saveLayout() {
        rememberLogos(doc);
        rememberLogos(editor);
        List<LabelView.Item> all = new ArrayList<>(doc.items);
        for (Iterator<LabelView.Item> it = doc.items.iterator(); it.hasNext(); )
            if (!it.next().type.equals("LOGO")) it.remove();
        try { getSharedPreferences("layout", 0).edit().putString("doc", doc.toJson()).apply(); }
        catch (Exception e) { toast("Tanda air gagal disimpan"); }
        doc.items.clear();
        doc.items.addAll(all);
    }

    // Ukuran dan posisi tiap tanda air diingat terpisah untuk tiap ukuran media.
    private static String placeKey(LabelView view, LabelView.Item i) {
        return view.dotsW() / 8 + "x" + view.dotsH() / 8 + "|" + i.data.hashCode() + "_" + i.data.length();
    }

    private void rememberLogos(LabelView view) {
        SharedPreferences.Editor save = getSharedPreferences("places", 0).edit();
        for (LabelView.Item i : view.items)
            if (i.type.equals("LOGO")) save.putString(placeKey(view, i), i.x + "," + i.y + "," + i.w + "," + i.h);
        save.apply();
    }

    private void restoreLogo(LabelView view, LabelView.Item i) {
        String place = getSharedPreferences("places", 0).getString(placeKey(view, i), null);
        if (place == null) return; // belum pernah diatur untuk media ini
        String[] p = place.split(",");
        i.x = Integer.parseInt(p[0]);
        i.y = Integer.parseInt(p[1]);
        i.w = Integer.parseInt(p[2]);
        i.h = Integer.parseInt(p[3]);
    }

    private void restoreLayout() {
        String json = getSharedPreferences("layout", 0).getString("doc", null);
        if (json == null) return;
        try { doc.load(json); }
        catch (Exception e) { toast("Tanda air tersimpan tidak bisa dibuka"); }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShared(intent);
        if (screen == HOME) showHome(); // perbarui status printer
    }

    /** PDF yang dibuka atau dibagikan dari aplikasi lain. */
    private void handleShared(Intent i) {
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) uri = i.getData();
        else if (Intent.ACTION_SEND.equals(i.getAction())) uri = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (uri != null) openDocument(uri, true);
    }

    @Override protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        unregisterReceiver(linkReceiver);
        if (!printing.get()) closeSocket();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (screen == PRINT) { if (backTo == DOC) showDoc(); else showEditor(); }
        else if (screen == CONNECT && connectFromPrint) showPrint(backTo);
        else if (screen != HOME) showHome();
        else super.onBackPressed();
    }

    // ================= Beranda =================

    private void showHome() {
        screen = HOME;
        LinearLayout page = column();

        LinearLayout header = new LinearLayout(this);
        header.setPadding(dp(20), dp(20), dp(20), dp(20));
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(ACCENT);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        header.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = text("LabelQu", 24, Color.WHITE, true);
        title.setPadding(dp(12), 0, 0, 0);
        title.setOnClickListener(v -> about());
        logo.setOnClickListener(v -> about());
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(printerChip(), new LinearLayout.LayoutParams(-2, dp(44)));
        page.addView(header);

        LinearLayout body = column();
        body.setPadding(dp(8), dp(8), dp(8), dp(8));
        tileRow(body, tile("🏷", "Templat baru", v -> { editor.clear(); showEditor(); }),
                      tile("⚡", "Label cepat", v -> quickLabel()));
        // Ikon ditanam di dalam teks agar posisinya sejajar dengan ikon kartu lain.
        TextView pdf = tile("#", "Cetak PDF", v -> pick("application/pdf", 2));
        android.graphics.drawable.Drawable sheet = getDrawable(R.drawable.ic_pdf);
        sheet.setBounds(0, 0, dp(56), dp(56));
        android.text.SpannableString words = new android.text.SpannableString("#\nCetak PDF");
        words.setSpan(new android.text.style.ImageSpan(sheet), 0, 1, 0);
        pdf.setText(words);
        pdf.setTextColor(0xFFD32F2F);
        pdf.setTypeface(Typeface.DEFAULT_BOLD);
        tileRow(body, pdf, tile("🖼", "Cetak gambar", v -> pick("image/*", 1)));
        finishTab(page, body);
    }

    private void about() {
        String version = "?";
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            version = info.versionName + " (build " + info.versionCode + ")";
        } catch (PackageManager.NameNotFoundException ignored) { } // paket sendiri selalu ada
        new AlertDialog.Builder(this).setTitle("LabelQu")
                .setMessage("Versi " + version + "\nCetak label dan resi ke printer thermal.")
                .setPositiveButton("OK", null).show();
    }

    // ================= Koneksi printer =================

    private int language() {
        int n = settings().getInt("lang", 0);
        return n >= 0 && n < LANGUAGES.length ? n : 0;
    }

    private boolean useBluetooth() { return settings().getInt("conn", 0) == 1; }

    private String printerStatus() {
        String language = LANGUAGES[language()];
        if (useBluetooth()) return settings().getString("btName", "Bluetooth belum dipilih") + " · " + language;
        return (usbPrinter() != null ? "USB siap" : "USB tidak terhubung") + " · " + language;
    }

    /** Benar bila layar koneksi dibuka dari Pengaturan cetak, agar OK kembali ke sana. */
    private boolean connectFromPrint;

    private void showConnection() {
        if (screen != CONNECT) connectFromPrint = screen == PRINT;
        screen = CONNECT;
        LinearLayout page = column();
        page.addView(bar("Setting printer", this::onBackPressed));
        LinearLayout body = column();
        body.setPadding(dp(12), dp(12), dp(12), dp(12));
        body.addView(heading("Sambungan"));
        body.addView(segment(new String[]{"Kabel USB OTG", "Bluetooth"}, useBluetooth() ? 1 : 0, n -> {
            settings().edit().putInt("conn", n).apply();
            showConnection();
        }));
        if (useBluetooth()) body.addView(button("Pilih printer: " + settings().getString("btName", "-"),
                v -> chooseBluetooth()));
        body.addView(heading("Bahasa printer"));
        body.addView(segment(LANGUAGES, language(), n -> {
            SharedPreferences.Editor save = settings().edit().putInt("lang", n);
            String address = settings().getString("btAddress", null);
            if (useBluetooth() && address != null) save.putInt("lang_" + address, n);
            save.apply();
            showConnection();
        }));
        body.addView(text("Kassen: TSPL. iWare: ZPL.",
                14, Color.DKGRAY, false));
        body.addView(heading("Kecepatan cetak (inci/detik)"));
        int[] speeds = {0, 3, 4, 5, 6};
        int selectedSpeed = 0;
        for (int s = 0; s < speeds.length; s++) if (speeds[s] == settings().getInt("speed", 5)) selectedSpeed = s;
        body.addView(segment(new String[]{"Bawaan", "3", "4", "5", "6"}, selectedSpeed, n -> {
            settings().edit().putInt("speed", speeds[n]).apply();
            showConnection();
        }));

        body.addView(heading("Orientasi kertas"));
        body.addView(pictures(new String[]{"Potrait", "Landscape"},
                new int[]{R.drawable.ic_dir1, R.drawable.ic_landscape}, landscape() ? 1 : 0, n -> {
            setLandscape(n == 1);
            showConnection();
        }));

        body.addView(heading("Arah cetak"));
        body.addView(pictures(new String[]{"Arah 1", "Arah 2"},
                new int[]{R.drawable.ic_dir1, R.drawable.ic_dir2}, settings().getInt("direction", 0), n -> {
            settings().edit().putInt("direction", n).apply();
            showConnection();
        }));

        body.addView(heading("Status: " + printerStatus()));
        body.addView(button("Cetak tes", v -> testPrint()));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (connectFromPrint) page.addView(button("OK", v -> onBackPressed()));
        setContentView(page);
    }

    private void testPrint() {
        Bitmap b = Bitmap.createBitmap(400, 240, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(48);
        c.drawText("LabelQu " + LANGUAGES[language()], 24, 90, p);
        c.drawRect(24, 130, 376, 190, p);
        print(1, p2 -> job(b, 50, 30, 1));
    }

    private byte[] job(Bitmap b, int widthMm, int heightMm, int n) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        if (settings().getInt("direction", 0) == 1) // arah 2: diputar 180 derajat
            for (int a = 0, z = px.length - 1; a < z; a++, z--) {
                int swap = px[a];
                px[a] = px[z];
                px[z] = swap;
            }
        int paper = settings().getInt("paper", 0), threshold = settings().getInt("threshold", 180);
        int language = language();
        if (language == 1) return withSpeed("^XA^PR", "^XZ\r\n", Tspl.zpl(px, w, h, paper, n, threshold));
        if (language == 2) return Tspl.epl(px, w, h, paper, n, threshold);
        return withSpeed("SPEED ", "\r\n", Tspl.job(px, w, h, widthMm, heightMm, paper, 8, n, threshold));
    }

    /** Mengatur kecepatan mesin (inci/detik); 0 = memakai bawaan printer. */
    private byte[] withSpeed(String before, String after, byte[] job) {
        int speed = settings().getInt("speed", 5);
        if (speed == 0) return job;
        byte[] head = (before + speed + after).getBytes();
        byte[] all = Arrays.copyOf(head, head.length + job.length);
        System.arraycopy(job, 0, all, head.length, job.length);
        return all;
    }

    private void showTemplates() {
        screen = TEMPLATES;
        LinearLayout page = column();
        page.addView(bar("Templat", null));
        LinearLayout body = column();
        body.setPadding(dp(12), dp(12), dp(12), dp(12));
        SharedPreferences prefs = getSharedPreferences("templates", 0);
        String[] names = prefs.getAll().keySet().toArray(new String[0]);
        Arrays.sort(names);
        if (names.length == 0) body.addView(text("Belum ada templat. Buat lewat Templat baru, lalu Simpan.", 15, Color.GRAY, false));
        for (String name : names) {
            Button b = button(name, v -> {
                try { editor.load(prefs.getString(name, "")); showEditor(); }
                catch (Exception e) { toast("Templat rusak"); }
            });
            b.setOnLongClickListener(v -> {
                confirm("Hapus templat " + name + "?", () -> { prefs.edit().remove(name).apply(); showTemplates(); });
                return true;
            });
            body.addView(b);
        }
        finishTab(page, body);
    }

    private void showMine() {
        screen = MINE;
        LinearLayout page = column();
        page.addView(bar("Milikku", null));
        LinearLayout body = column();
        body.setPadding(dp(12), dp(12), dp(12), dp(12));
        body.addView(button("Tanda Air Saya", v -> watermarks()));
        finishTab(page, body);
    }

    private void finishTab(LinearLayout page, LinearLayout body) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.setBackgroundColor(Color.WHITE);
        String[] labels = {"🏠\nRumah", "📋\nTemplat", "👤\nMilikku"};
        Runnable[] go = {this::showHome, this::showTemplates, this::showMine};
        int[] ids = {HOME, TEMPLATES, MINE};
        for (int n = 0; n < 3; n++) {
            Runnable action = go[n];
            TextView t = text(labels[n], 13, ids[n] == screen ? ACCENT : Color.DKGRAY, ids[n] == screen);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(8), 0, dp(8));
            t.setOnClickListener(v -> action.run());
            nav.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        }
        page.addView(nav);
        setContentView(page);
    }

    // ================= Editor label =================

    private void quickLabel() {
        ask("Teks label", "", s -> {
            if (s.isEmpty()) return;
            editor.clear();
            LabelView.Item i = new LabelView.Item("TEXT", s, 100, 80);
            i.y = editor.dotsH() / 2 - 40;
            editor.add(i);
            showEditor();
        });
    }

    private void showEditor() {
        screen = EDITOR;
        active = editor;
        LinearLayout page = column();
        page.addView(bar("Edit label", this::showHome));
        detach(editor);
        page.addView(editor);
        LinearLayout tools = column();
        tools.setPadding(dp(8), dp(8), dp(8), dp(8));
        row(tools, button("+ Teks", v -> ask("Isi teks", "Teks", s -> add("TEXT", s, 100, 48))),
                   button("+ Barcode", v -> chooseBarcode()),
                   button("+ QR", v -> ask("Isi QR", "", s -> add("QR_CODE", s, 240, 240))));
        row(tools, button("Opasitas tanda air", v -> askOpacity()));
        row(tools, button("+ Gambar", v -> pick("image/*", 4)),
                   button("Tanda air", v -> watermarks()),
                   button("✂ Crop", v -> cropSelected()));
        row(tools, button("Edit isi", v -> editSelected()),
                   button("Putar", v -> rotateSelected()),
                   button("Hapus", v -> removeSelected()));
        row(tools, button("Ukuran label", v -> askSize()),
                   button("Simpan", v -> ask("Nama templat", "", this::save)));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(tools);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(primary("Selanjutnya", v -> {
            if (editor.items.isEmpty()) toast("Label masih kosong");
            else showPrint(EDITOR);
        }));
        setContentView(page);
    }

    private void add(String type, String data, int w, int h) {
        if (!data.isEmpty()) editor.add(new LabelView.Item(type, data, w, h));
    }

    private void chooseBarcode() {
        String[] types = {"CODE_128", "EAN_13", "CODE_39", "UPC_A"};
        new AlertDialog.Builder(this).setTitle("Jenis barcode").setItems(types, (d, n) ->
                ask("Data " + types[n], "", s -> add(types[n], s, editor.dotsW() - 64, 100))).show();
    }

    private void editSelected() {
        LabelView.Item i = editor.selected;
        if (i == null || i.image != null) { toast("Pilih teks atau kode dulu"); return; }
        ask("Ubah isi", i.data, s -> { if (!s.isEmpty()) i.data = s; editor.invalidate(); });
    }

    private void removeSelected() {
        rememberLogos(active); // agar ukurannya kembali saat dipakai lagi
        if (active.selected == null) { toast("Ketuk elemen yang mau dihapus"); return; }
        active.items.remove(active.selected);
        active.selected = null;
        active.invalidate();
    }

    private void rotateSelected() {
        LabelView.Item i = editor.selected;
        if (i == null || i.image == null) { toast("Pilih gambar dulu"); return; }
        setImage(i, rotate(i.image, 90));
        int w = i.w;
        i.w = i.h;
        i.h = w;
        editor.invalidate();
    }

    private void cropSelected() {
        LabelView.Item i = editor.selected;
        if (i == null || i.image == null) { toast("Pilih gambar dulu"); return; }
        cropDialog(i.image, box -> {
            float dotsPerPixel = i.w / (float) i.image.getWidth();
            setImage(i, cut(i.image, box));
            i.w = Math.max(1, Math.round(i.image.getWidth() * dotsPerPixel));
            i.h = Math.max(1, Math.round(i.image.getHeight() * dotsPerPixel));
            editor.invalidate();
        });
    }

    private void save(String name) {
        if (name.isEmpty()) return;
        try {
            getSharedPreferences("templates", 0).edit().putString(name, editor.toJson()).apply();
            toast("Tersimpan");
        } catch (Exception e) { toast(e.getMessage()); }
    }

    // ================= Cetak PDF / gambar =================

    private void openDocument(Uri uri, boolean maybePdf) {
        try {
            String type = getContentResolver().getType(uri);
            String name = displayName(uri);
            boolean pdf = "application/pdf".equals(type) || name.toLowerCase(Locale.ROOT).endsWith(".pdf")
                    || (type == null && maybePdf);
            int pages = pdf ? pageCount(uri) : 1;
            Bitmap first = pdf ? pdfPage(uri, 0) : scaleDown(readImage(uri), 1600);
            docUri = uri;
            docPdf = pdf;
            docName = name;
            docPages = pages;
            pageRange = "";
            raw = first;
            cropMode = 0;
            doc.items.remove(docItem); // tanda air tetap dipakai untuk berkas berikutnya
            docItem = new LabelView.Item("IMAGE", "", 1, 1);
            docItem.locked = true;
            doc.items.add(0, docItem);
            doc.selected = null;
            applyEdits();
            showDoc();
        } catch (Exception e) { toast("Gagal membuka berkas: " + e.getMessage()); }
    }

    private boolean landscape() { return settings().getBoolean("landscape", false); }

    /** Memutar kertas, bukan resi: resi tetap tegak, tanda air tetap di tempat yang sama pada resi. */
    private void setLandscape(boolean on) {
        if (landscape() == on) return;
        rememberLogos(doc);
        rememberLogos(editor);
        settings().edit().putBoolean("landscape", on).apply();
        boolean page = docItem != null && docItem.image != null;
        int oldX = page ? docItem.x : 0, oldY = page ? docItem.y : 0, oldW = page ? docItem.w : 0;
        doc.turned = editor.turned = on;
        if (page) fit(doc, docItem);
        for (LabelView view : new LabelView[]{doc, editor}) {
            for (LabelView.Item i : view.items) {
                if (i.locked) continue;
                if (i.type.equals("LOGO")) {
                    if (view == doc && page) { // posisi relatif terhadap resi
                        float f = docItem.w / (float) oldW;
                        i.x = docItem.x + Math.round((i.x - oldX) * f);
                        i.y = docItem.y + Math.round((i.y - oldY) * f);
                        i.w = Math.max(1, Math.round(i.w * f));
                        i.h = Math.max(1, Math.round(i.h * f));
                    }
                    restoreLogo(view, i); // ukuran yang pernah diatur lebih diutamakan
                }
                i.x = Math.max(0, Math.min(i.x, view.dotsW() - i.w));
                i.y = Math.max(0, Math.min(i.y, view.dotsH() - i.h));
            }
            view.requestLayout();
            view.invalidate();
        }
    }

    private Bitmap transform(Bitmap b) {
        if (cropMode == 1) b = trim(b);
        else if (cropMode == 2) b = cut(b, cropBox);
        return b;
    }

    private void applyEdits() {
        docItem.image = transform(raw);
        fit(doc, docItem);
        doc.invalidate();
    }

    private static void fit(LabelView view, LabelView.Item i) {
        float f = Math.min(view.dotsW() / (float) i.image.getWidth(), view.dotsH() / (float) i.image.getHeight());
        i.w = Math.max(1, Math.round(i.image.getWidth() * f));
        i.h = Math.max(1, Math.round(i.image.getHeight() * f));
        i.x = (view.dotsW() - i.w) / 2;
        i.y = 0;
    }

    private void showDoc() {
        screen = DOC;
        active = doc;
        LinearLayout page = column();
        page.addView(bar((docPdf ? "Cetak PDF" : "Cetak gambar") + "\n" + docName, this::showHome));
        detach(doc);
        doc.previewThreshold = settings().getInt("threshold", 180);
        page.addView(doc);

        LinearLayout body = column();
        body.setPadding(dp(8), dp(8), dp(8), dp(8));

        String[] sizes = {"100x120", "100x100", "100x150", "78x100", "Lain"};
        int[][] mm = {{100, 120}, {100, 100}, {100, 150}, {78, 100}};
        int current = sizes.length - 1;
        for (int n = 0; n < mm.length; n++)
            if (mm[n][0] == doc.widthMm && mm[n][1] == doc.heightMm) current = n;
        body.addView(heading("Ukuran kertas (mm): " + doc.widthMm + " x " + doc.heightMm));
        body.addView(segment(sizes, current, n -> {
            if (n < mm.length) setSize(mm[n][0], mm[n][1]); else askSize();
        }));

        body.addView(heading("Potong"));
        body.addView(segment(new String[]{"Tidak", "Otomatis", "✂ Manual"}, cropMode, n -> {
            if (n < 2) { cropMode = n; applyEdits(); showDoc(); }
            else cropDialog(raw, box -> {
                cropBox = box;
                cropMode = 2;
                applyEdits();
                showDoc();
            });
        }));

        int threshold = settings().getInt("threshold", 180);
        TextView value = heading("Kejelasan: " + threshold);
        body.addView(value);
        SeekBar bar = new SeekBar(this);
        bar.setMax(254);
        bar.setProgress(threshold);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                value.setText("Kejelasan: " + Math.max(1, p));
                settings().edit().putInt("threshold", Math.max(1, p)).apply();
                doc.previewThreshold = Math.max(1, p);
                doc.invalidate();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        body.addView(bar);

        body.addView(heading("Tulisan abu-abu (mis. COD) - lihat hasilnya di Selanjutnya"));
        body.addView(segment(new String[]{"Tebal", "Bayangan", "Hilang"}, shadeMode(), n -> {
            settings().edit().putInt("shade", n).apply();
            showDoc();
        }));

        if (shadeMode() == Shade.SHADOW) {
            TextView level = heading("Kejelasan bayangan: " + shadeLevel() + " / 12");
            SeekBar slider = new SeekBar(this);
            slider.setMax(11);
            slider.setProgress(shadeLevel() - 1);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                    level.setText("Kejelasan bayangan: " + (p + 1) + " / 12");
                    settings().edit().putInt("shadeLevel", p + 1).apply();
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            body.addView(level);
            body.addView(slider);
        }

        body.addView(heading("Tanda Air (seret untuk memindah, tarik titik biru untuk ukuran)"));
        row(body, button("+ Tambah", v -> watermarks()), button("Hapus", v -> removeSelected()));
        body.addView(opacityControl(doc));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(primary("Selanjutnya", v -> showPrint(DOC)));
        setContentView(page);
    }

    private View opacityControl(LabelView view) {
        int current = settings().getInt("opacity", 16);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView value = heading("Opasitas tanda air: " + current + " / 16");
        SeekBar bar = new SeekBar(this);
        bar.setMax(15);
        bar.setProgress(current - 1);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                value.setText("Opasitas tanda air: " + (p + 1) + " / 16");
                settings().edit().putInt("opacity", p + 1).apply();
                for (LabelView.Item i : view.items) if (i.type.equals("LOGO")) i.fade = p + 1;
                view.invalidate();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(value);
        box.addView(bar);
        return box;
    }

    private void askOpacity() {
        new AlertDialog.Builder(this).setView(opacityControl(editor)).setPositiveButton("OK", null).show();
    }

    private void setSize(int w, int h) {
        if (w < 10 || w > 104 || h < 10 || h > 300) { toast("Lebar 10-104, tinggi 10-300"); return; }
        rememberLogos(active); // simpan dulu untuk media lama
        active.widthMm = w;
        active.heightMm = h;
        for (LabelView.Item i : active.items) if (i.type.equals("LOGO")) restoreLogo(active, i);
        if (active == doc && docItem != null) fit(doc, docItem);
        active.requestLayout();
        active.invalidate();
        if (screen == DOC) showDoc();
    }

    private void askSize() {
        ask("Lebar x tinggi (mm)", active.widthMm + "x" + active.heightMm, s -> {
            try {
                String[] p = s.toLowerCase(Locale.ROOT).split("x");
                setSize(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()));
            } catch (RuntimeException e) { toast("Contoh: 100x120"); }
        });
    }

    // ================= Pengaturan cetak =================

    private void showPrint(int from) {
        saveLayout();
        if (screen != PRINT && screen != CONNECT) previewPage = 0;
        backTo = from;
        screen = PRINT;
        LabelView view = from == DOC ? doc : editor;
        view.selected = null;
        int pages = from == DOC ? docPages : 1;

        LinearLayout page = column();
        page.addView(bar("Pengaturan cetak\n" + view.widthMm + " x " + view.heightMm + " mm",
                () -> onBackPressed(), printerChip()));
        LinearLayout body = column();
        body.setPadding(dp(12), dp(12), dp(12), dp(12));

        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setMaxHeight(getResources().getDisplayMetrics().heightPixels * 2 / 5);
        preview.setBackgroundColor(PAPER_BACK);
        preview.setPadding(dp(8), dp(8), dp(8), dp(8));
        try {
            preview.setImageBitmap(monochrome(from == DOC ? soften(doc.render(docItem, pageItem(previewPage))) : view.render()));
        } catch (IOException e) { toast("Halaman gagal dibuka"); }
        body.addView(preview);

        if (pages > 1) {
            TextView number = text((previewPage + 1) + " / " + pages, 16, Color.BLACK, false);
            number.setGravity(Gravity.CENTER);
            row(body, button("‹", v -> { if (previewPage > 0) { previewPage--; showPrint(from); } }),
                      number,
                      button("›", v -> { if (previewPage < pages - 1) { previewPage++; showPrint(from); } }));
        }

        if (pages > 1) {
            body.addView(heading("Halaman yang dicetak"));
            body.addView(button(pageRange.isEmpty() ? "Semua (1-" + pages + ")" : pageRange,
                    v -> askRange(pages, s -> {
                        try {
                            int[] chosen = Pages.parse(s, pages);
                            pageRange = s.trim();
                            previewPage = chosen[0];
                            showPrint(from);
                        } catch (IllegalArgumentException e) { toast("Isi halaman antara 1 dan " + pages); }
                    })));
        }

        body.addView(heading("Jumlah salinan"));
        TextView count = text(String.valueOf(copies), 20, Color.BLACK, true);
        count.setGravity(Gravity.CENTER);
        row(body, button("−", v -> { copies = Math.max(1, copies - 1); count.setText(String.valueOf(copies)); }),
                  count,
                  button("+", v -> { copies = Math.min(999, copies + 1); count.setText(String.valueOf(copies)); }));

        body.addView(heading("Jenis kertas"));
        body.addView(segment(new String[]{"Gap", "Black", "Conti"}, settings().getInt("paper", 0), n -> {
            settings().edit().putInt("paper", n).apply();
            showPrint(from);
        }));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(primary("Mulai mencetak", v -> startPrint(view, pages)));
        setContentView(page);
    }

    private void askRange(int pages, Answer answer) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(pageRange);
        input.selectAll();
        TextView total = text("", 16, ACCENT, true);
        total.setPadding(dp(4), dp(8), 0, 0);
        Runnable count = () -> {
            String n;
            try { n = String.valueOf(Pages.parse(input.getText().toString(), pages).length); }
            catch (IllegalArgumentException e) { n = "-"; } // belum selesai diketik atau di luar batas
            total.setText("Total Hal : " + n);
        };
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) { count.run(); }
        });
        count.run();
        LinearLayout box = column();
        box.setPadding(dp(20), 0, dp(20), 0);
        box.addView(input);
        box.addView(total);
        new AlertDialog.Builder(this).setTitle("Contoh: 1-5 atau 1-3,7 (kosong = semua)").setView(box)
                .setPositiveButton("OK", (d, w) -> answer.ok(input.getText().toString()))
                .setNegativeButton("Batal", null).show();
    }

    private LabelView.Item pageItem(int page) throws IOException {
        if (page == 0) return docItem;
        LabelView.Item i = new LabelView.Item("IMAGE", "", 1, 1);
        i.image = transform(pdfPage(docUri, page));
        fit(doc, i);
        return i;
    }

    private static final Object PDF_LOCK = new Object();

    private int printSide() {
        int dots = Math.max(doc.dotsW(), doc.dotsH());
        if (cropMode == 1) return dots * 7 / 5;
        if (cropMode == 2) return Math.min(2400, Math.round(dots / Math.max(0.25f, Math.min(cropBox.width(), cropBox.height()))));
        return dots;
    }

    private LabelView.Item printItem(int page, int side) throws IOException {
        if (!docPdf) return docItem;
        Bitmap source;
        synchronized (PDF_LOCK) { source = pdfPage(docUri, page, side); }
        LabelView.Item i = new LabelView.Item("IMAGE", "", 1, 1);
        i.image = transform(source);
        fit(doc, i);
        return i;
    }

    private static Bitmap upright(LabelView view, Bitmap b) {
        return view.turned ? rotate(b, 90) : b;
    }

    private void startPrint(LabelView view, int pages) {
        boolean isDoc = view == doc;
        int n = copies;
        int[] chosen = Pages.parse(isDoc ? pageRange : "", pages);
        int side = printSide();
        print(chosen.length, p -> job(upright(view, isDoc ? soften(doc.render(docItem, printItem(chosen[p], side))) : view.render()),
                view.widthMm, view.heightMm, n));
    }

    private int shadeLevel() { return settings().getInt("shadeLevel", 4); }

    private int shadeMode() { return settings().getInt("shade", Shade.SHADOW); }

    private Bitmap soften(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        Shade.apply(px, w, h, shadeMode(), shadeLevel());
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    private Bitmap monochrome(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(), threshold = settings().getInt("threshold", 180);
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int n = 0; n < px.length; n++) px[n] = Tspl.isDark(px[n], threshold) ? Color.BLACK : Color.WHITE;
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    // ================= Tanda air gambar =================

    private void watermarks() {
        SharedPreferences prefs = getSharedPreferences("watermarks", 0);
        String[] keys = prefs.getAll().keySet().toArray(new String[0]);
        Arrays.sort(keys);
        LinearLayout box = column();
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Tanda Air Saya").setView(scroll)
                .setPositiveButton("+ Gambar baru", (d, w) -> pick("image/*", 3))
                .setNegativeButton("Tutup", null).create();
        for (String key : keys) {
            String data = prefs.getString(key, "");
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (b == null) continue;
            ImageView preview = new ImageView(this);
            preview.setImageBitmap(b);
            preview.setAdjustViewBounds(true);
            preview.setMaxHeight(dp(90));
            preview.setPadding(0, dp(8), 0, dp(8));
            preview.setOnClickListener(v -> { dialog.dismiss(); placeWatermark(b, data); });
            preview.setOnLongClickListener(v -> {
                confirm("Hapus tanda air ini?", () -> { prefs.edit().remove(key).apply(); dialog.dismiss(); });
                return true;
            });
            box.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        }
        box.addView(text(box.getChildCount() == 0 ? "Belum ada. Tekan + Gambar baru."
                : "Ketuk untuk memakai, tahan untuk menghapus.", 13, Color.GRAY, false));
        dialog.show();
    }

    private void placeWatermark(Bitmap b, String data) {
        if (screen != EDITOR && screen != DOC) { toast("Tersimpan. Pakai saat mencetak."); return; }
        float f = Math.min(active.dotsW() * 0.7f / b.getWidth(), active.dotsH() / 3f / b.getHeight());
        LabelView.Item i = new LabelView.Item("LOGO", data,
                Math.max(1, Math.round(b.getWidth() * f)), Math.max(1, Math.round(b.getHeight() * f)));
        i.image = b;
        i.fade = settings().getInt("opacity", 16);
        i.x = (active.dotsW() - i.w) / 2;
        i.y = active.dotsH() - i.h - 16;
        restoreLogo(active, i);
        active.add(i);
    }

    // ================= Berkas & gambar =================

    private void pick(String mime, int request) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(mime), request);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (request == 1 || request == 2) {
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException ignored) { } // penyedia berkas tidak mengizinkan akses tetap
            openDocument(uri, request == 2);
            return;
        }
        try {
            Bitmap b = scaleDown(readImage(uri), 1200);
            if (request == 3) {
                String png = encodePng(b);
                getSharedPreferences("watermarks", 0).edit()
                        .putString(String.valueOf(System.currentTimeMillis()), png).apply();
                placeWatermark(b, png);
            } else {
                LabelView.Item i = new LabelView.Item("IMAGE", "", 1, 1);
                setImage(i, b);
                fit(editor, i);
                editor.add(i);
            }
        } catch (Exception e) { toast("Gagal membuka gambar: " + e.getMessage()); }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { } // nama hanya untuk tampilan
        String last = uri.getLastPathSegment();
        return last == null ? "berkas" : last;
    }

    private Bitmap readImage(Uri uri) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        o.inSampleSize = Math.max(1, Math.max(o.outWidth, o.outHeight) / 2400);
        o.inJustDecodeBounds = false;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            Bitmap b = BitmapFactory.decodeStream(in, null, o);
            if (b == null) throw new IOException("bukan gambar");
            return b;
        }
    }

    private int pageCount(Uri uri) throws IOException {
        try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "r");
             PdfRenderer pdf = new PdfRenderer(fd)) {
            return pdf.getPageCount();
        }
    }

    private Bitmap pdfPage(Uri uri, int index) throws IOException {
        synchronized (PDF_LOCK) { return pdfPage(uri, index, 1920); } // dua kali resolusi cetak
    }

    private Bitmap pdfPage(Uri uri, int index, int side) throws IOException {
        try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "r");
             PdfRenderer pdf = new PdfRenderer(fd);
             PdfRenderer.Page p = pdf.openPage(index)) {
            float f = (float) side / Math.max(p.getWidth(), p.getHeight());
            Bitmap b = Bitmap.createBitmap(Math.round(p.getWidth() * f), Math.round(p.getHeight() * f),
                    Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
            return b;
        }
    }

    private static Bitmap scaleDown(Bitmap b, int max) {
        float f = Math.min(1f, max / (float) Math.max(b.getWidth(), b.getHeight()));
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * f)),
                Math.max(1, Math.round(b.getHeight() * f)), true);
    }

    private static Bitmap rotate(Bitmap b, int degrees) {
        Matrix m = new Matrix();
        m.postRotate(degrees);
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    /** box berisi pecahan 0..1 agar berlaku untuk semua halaman. */
    private static Bitmap cut(Bitmap b, RectF box) {
        int x = Math.max(0, Math.min(b.getWidth() - 1, Math.round(box.left * b.getWidth())));
        int y = Math.max(0, Math.min(b.getHeight() - 1, Math.round(box.top * b.getHeight())));
        int w = Math.max(1, Math.min(b.getWidth() - x, Math.round(box.width() * b.getWidth())));
        int h = Math.max(1, Math.min(b.getHeight() - y, Math.round(box.height() * b.getHeight())));
        return Bitmap.createBitmap(b, x, y, w, h);
    }

    /** Membuang tepi putih di sekeliling resi. */
    private static Bitmap trim(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int left = w, top = h, right = -1, bottom = -1;
        int[] line = new int[w];
        for (int y = 0; y < h; y++) {
            b.getPixels(line, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++)
                if (Tspl.isDark(line[x], 230)) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = y;
                }
        }
        if (right < 0) return b;
        return Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1);
    }

    private interface BoxAnswer { void ok(RectF box); }

    private void cropDialog(Bitmap b, BoxAnswer answer) {
        CropView view = new CropView(this, b);
        new AlertDialog.Builder(this).setTitle("Geser sudut atau sisi kotak").setView(view)
                .setPositiveButton("Potong", (d, w) -> {
                    Rect r = view.selection();
                    float bw = b.getWidth(), bh = b.getHeight();
                    answer.ok(new RectF(r.left / bw, r.top / bh, r.right / bw, r.bottom / bh));
                })
                .setNegativeButton("Batal", null).show();
    }

    private static void setImage(LabelView.Item i, Bitmap b) {
        i.data = encodePng(b);
        i.image = b;
    }

    private static String encodePng(Bitmap b) {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, png);
        return Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP);
    }

    // ================= Printer =================

    private static UsbInterface printerInterface(UsbDevice d) {
        for (int wanted : new int[]{UsbConstants.USB_CLASS_PRINTER, UsbConstants.USB_CLASS_VENDOR_SPEC})
            for (int i = 0; i < d.getInterfaceCount(); i++)
                if (d.getInterface(i).getInterfaceClass() == wanted) return d.getInterface(i);
        return null;
    }

    private UsbDevice usbPrinter() {
        UsbManager m = (UsbManager) getSystemService(USB_SERVICE);
        for (UsbDevice d : m.getDeviceList().values())
            if (printerInterface(d) != null) return d;
        return null;
    }

    private interface Source { byte[] page(int p) throws Exception; }
    private interface Sink extends Closeable { void write(byte[] data) throws IOException; }

    /** Halaman berikutnya disiapkan sambil halaman sekarang dikirim. */
    @SuppressWarnings("MissingPermission")
    private void print(int pages, Source source) {
        UsbDevice usb = null;
        BluetoothAdapter adapter = null;
        String address = settings().getString("btAddress", null);
        if (useBluetooth()) {
            adapter = bluetoothReady();
            if (adapter == null) return;
            if (address == null) { toast("Pilih printer dulu di Koneksi printer"); return; }
        } else {
            UsbManager m = (UsbManager) getSystemService(USB_SERVICE);
            usb = usbPrinter();
            if (usb == null) { toast("Printer USB tidak ditemukan. Cek kabel OTG dan daya printer."); return; }
            if (!m.hasPermission(usb)) {
                pendingPrint = () -> print(pages, source);
                int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                m.requestPermission(usb, PendingIntent.getBroadcast(this, 0,
                        new Intent(USB_PERMISSION).setPackage(getPackageName()), flags));
                return;
            }
        }
        if (!printing.compareAndSet(false, true)) { toast("Masih mencetak"); return; }

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        cancelled = false;
        AtomicBoolean stop = new AtomicBoolean();
        AlertDialog progress = new AlertDialog.Builder(this).setTitle("Mengirim resi ke printer")
                .setMessage("Menyiapkan... Boleh pindah aplikasi atau matikan layar.").setCancelable(false)
                .setNegativeButton("Batal", null).show();
        Button close = progress.getButton(AlertDialog.BUTTON_NEGATIVE);
        close.setOnClickListener(v -> { // dipasang ulang agar kotak tidak langsung tertutup
            stop.set(true);
            cancelled = true;
            if (useBluetooth()) closeSocket(); // membebaskan kiriman yang sedang tertahan
            close.setEnabled(false);
            progress.setMessage("Membatalkan...");
        });
        Context app = getApplicationContext();
        PrintService.start(app);

        // Beberapa halaman diolah sekaligus agar printer tidak menunggu.
        int workers = Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        BlockingQueue<Future<byte[]>> ready = new ArrayBlockingQueue<>(workers + 3);
        new Thread(() -> {
            try {
                for (int p = 0; p < pages && !stop.get(); p++) {
                    int index = p;
                    Future<byte[]> next = pool.submit(() -> source.page(index));
                    while (!stop.get() && !ready.offer(next, 200, TimeUnit.MILLISECONDS)) { }
                }
            } catch (InterruptedException | RejectedExecutionException ignored) { } // cetak dibatalkan
        }).start();

        Handler ui = new Handler(Looper.getMainLooper());
        UsbDevice device = usb;
        BluetoothAdapter bt = adapter;
        new Thread(() -> {
            long start = SystemClock.elapsedRealtime(), waiting = 0, sending = 0;
            int done = 0, bytes = 0;
            String result, title;
            try (Sink sink = bt != null ? bluetoothSink(bt, address) : usbSink(device, stop)) {
                while (done < pages && !stop.get()) {
                    long t = SystemClock.elapsedRealtime();
                    Future<byte[]> next = ready.poll(200, TimeUnit.MILLISECONDS);
                    byte[] data = next == null ? null : next.get();
                    waiting += SystemClock.elapsedRealtime() - t;
                    if (data == null) continue;
                    String message = "Mengirim halaman " + (done + 1) + " dari " + pages;
                    runOnUiThread(() -> { if (!stop.get()) progress.setMessage(message); });
                    PrintService.progress(app, message);
                    t = SystemClock.elapsedRealtime();
                    Runnable notice = () -> { // printer menahan data: kertas habis, tutup terbuka, atau jeda
                        if (stop.get() || !progress.isShowing()) return;
                        String wait = message + "\nMenunggu printer siap. Pasang kertas atau tutup printer.";
                        progress.setMessage(wait);
                        PrintService.progress(app, "Menunggu printer siap");
                    };
                    ui.postDelayed(notice, 8000);
                    try { sink.write(data); }
                    finally { ui.removeCallbacks(notice); }
                    runOnUiThread(() -> { if (!stop.get()) progress.setMessage(message); });
                    sending += SystemClock.elapsedRealtime() - t;
                    bytes += data.length;
                    done++;
                }
                title = done < pages ? "Dibatalkan" : "Selesai";
                result = String.format(Locale.US, "%d halaman, %d KB, %.1f dtk (olah %.1f, kirim %.1f)", done, bytes / 1024,
                        (SystemClock.elapsedRealtime() - start) / 1000f, waiting / 1000f, sending / 1000f);
            } catch (IOException | InterruptedException | ExecutionException e) {
                closeSocket();
                title = cancelled ? "Dibatalkan" : "Gagal";
                result = (cancelled ? "Dibatalkan setelah " : "Gagal setelah ") + done + " halaman" + (cancelled ? "" : ": " + e.getMessage());
            } finally {
                stop.set(true);
                printing.set(false);
                pool.shutdownNow();
            }
            String message = result;
            String heading = title;
            PrintService.finish(app, heading + ": " + message);
            runOnUiThread(() -> {
                refreshChip();
                if (isDestroyed() || !progress.isShowing()) return;
                progress.setTitle(heading);
                progress.setMessage(message);
                close.setText("OK");
                close.setEnabled(true);
                close.setOnClickListener(v -> progress.dismiss());
            });
        }).start();
    }

    private Sink usbSink(UsbDevice d, AtomicBoolean stop) throws IOException {
        UsbManager m = (UsbManager) getSystemService(USB_SERVICE);
        UsbInterface face = printerInterface(d);
        UsbEndpoint found = null;
        for (int i = 0; face != null && i < face.getEndpointCount(); i++) {
            UsbEndpoint e = face.getEndpoint(i);
            if (e.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK
                    && e.getDirection() == UsbConstants.USB_DIR_OUT) found = e;
        }
        UsbEndpoint out = found;
        UsbDeviceConnection c = out == null ? null : m.openDevice(d);
        if (c == null) throw new IOException("Tidak bisa membuka printer");
        if (!c.claimInterface(face, true)) {
            c.close();
            throw new IOException("Printer sedang dipakai");
        }
        return new Sink() {
            @Override public void write(byte[] data) throws IOException {
                int sent = 0;
                while (sent < data.length) {
                    int size = Math.min(16384, data.length - sent);
                    int n = Build.VERSION.SDK_INT >= 26 ? queued(data, sent, size)
                            : c.bulkTransfer(out, data, sent, size, 0); // 0 = tunggu tanpa batas
                    if (n <= 0) throw new IOException("Pengiriman USB terputus. Cek kabel dan daya printer.");
                    sent += n;
                }
            }
            /** Potongan tetap antre selama printer menunggu, jadi tidak ada data hilang atau dobel. */
            @android.annotation.TargetApi(26)
            private int queued(byte[] data, int from, int size) throws IOException {
                UsbRequest request = new UsbRequest();
                if (!request.initialize(c, out)) return -1;
                try {
                    ByteBuffer buffer = ByteBuffer.allocateDirect(size);
                    buffer.put(data, from, size);
                    buffer.flip();
                    if (!request.queue(buffer)) return -1;
                    while (true) {
                        try { return c.requestWait(500) == request ? buffer.position() : -1; }
                        catch (TimeoutException waiting) {
                            if (!stop.get()) continue;
                            request.cancel();
                            try { c.requestWait(1000); }
                            catch (TimeoutException ignored) { } // sambungan segera ditutup
                            throw new IOException("Dibatalkan");
                        }
                    }
                } finally { request.close(); }
            }
            @Override public void close() {
                SystemClock.sleep(300);
                c.releaseInterface(face);
                c.close();
            }
        };
    }

    @SuppressWarnings("MissingPermission")
    private synchronized OutputStream connect(BluetoothAdapter a, String address) throws IOException {
        if (socket == null || !socket.isConnected() || !address.equals(socketAddress)) {
            closeSocket();
            socket = a.getRemoteDevice(address).createRfcommSocketToServiceRecord(
                    UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"));
            socketAddress = address;
            socket.connect();
            btLinked = address;
        }
        return socket.getOutputStream();
    }

    private synchronized void closeSocket() {
        btLinked = null;
        if (socket == null) return;
        try { socket.close(); }
        catch (IOException ignored) { } // sambungan memang akan dibuang
        socket = null;
    }

    private volatile boolean cancelled;

    private Sink bluetoothSink(BluetoothAdapter a, String address) throws IOException {
        connect(a, address);
        return new Sink() {
            private boolean first = true;
            @Override public void write(byte[] data) throws IOException {
                try { send(connect(a, address), data); }
                catch (IOException e) {
                    if (!first || !printing.get() || cancelled) throw e;
                    closeSocket(); // sambungan lama sudah putus: sambungkan ulang sekali
                    send(connect(a, address), data);
                }
                first = false;
            }
            private void send(OutputStream out, byte[] data) throws IOException {
                out.write(data);
                out.flush();
            }
            @Override public void close() { } // socket tetap terbuka
        };
    }

    private BluetoothAdapter bluetoothReady() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1);
            toast("Setelah mengizinkan, tekan sekali lagi");
            return null;
        }
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) { toast("Aktifkan Bluetooth"); return null; }
        return a;
    }

    @SuppressWarnings("MissingPermission")
    private void chooseBluetooth() {
        BluetoothAdapter a = bluetoothReady();
        if (a == null) return;
        List<BluetoothDevice> list = new ArrayList<>(a.getBondedDevices());
        if (list.isEmpty()) { toast("Pairing printer dulu di Pengaturan HP"); return; }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = String.valueOf(list.get(i).getName());
        new AlertDialog.Builder(this).setTitle("Pilih printer").setItems(names, (d, n) -> {
            String address = list.get(n).getAddress();
            settings().edit().putString("btAddress", address).putString("btName", names[n])
                    .putInt("lang", settings().getInt("lang_" + address, language())).apply();
            showConnection();
        }).show();
    }

    // ================= Tombol printer =================

    private LinearLayout chip;
    private String btLinked; // alamat printer Bluetooth yang benar-benar tersambung
    private volatile boolean linking;

    private View printerChip() {
        chip = new LinearLayout(this);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(10), 0, dp(10), 0);
        chip.setOnClickListener(v -> showConnection());
        refreshChip();
        linkBluetooth();
        return chip;
    }

    /** Ikon Bluetooth/USB, lalu nama printer bila tersambung atau ikon printer bila belum. */
    private void refreshChip() {
        if (chip == null) return;
        String name = null;
        if (useBluetooth()) {
            String address = settings().getString("btAddress", null);
            if (address != null && address.equals(btLinked)) name = settings().getString("btName", "Printer");
        } else {
            UsbDevice d = usbPrinter();
            if (d != null) name = d.getProductName() == null ? "Printer USB" : d.getProductName().trim();
        }
        chip.removeAllViews();
        chip.setBackground(round(name == null ? BG : SOFT, 22));
        chip.setContentDescription("Setting printer");
        chip.addView(icon(useBluetooth() ? R.drawable.ic_bluetooth : R.drawable.ic_usb, 18));
        if (name == null) chip.addView(icon(R.drawable.ic_printer, 24));
        else {
            TextView t = text(name, 13, ACCENT, true);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setMaxWidth(dp(96));
            t.setPadding(dp(4), 0, 0, 0);
            chip.addView(t);
        }
    }

    private View icon(int resource, int size) {
        ImageView i = new ImageView(this);
        i.setImageResource(resource);
        i.setColorFilter(ACCENT);
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return i;
    }

    /** Menyambung printer Bluetooth terpilih di latar, tanpa meminta izin atau menampilkan galat. */
    private void linkBluetooth() {
        String address = settings().getString("btAddress", null);
        if (!useBluetooth() || address == null || address.equals(btLinked) || linking || printing.get()) return;
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) return;
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) return;
        linking = true;
        new Thread(() -> {
            try { connect(a, address); }
            catch (IOException e) { closeSocket(); } // printer mati atau di luar jangkauan
            finally {
                linking = false;
                runOnUiThread(this::refreshChip);
            }
        }).start();
    }

    private final BroadcastReceiver linkReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) {
                BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || !d.getAddress().equals(btLinked)) return;
                btLinked = null;
                if (!printing.get()) closeSocket();
            }
            refreshChip();
        }
    };

    // ================= Bantuan tampilan =================

    private interface Answer { void ok(String s); }
    private interface Choice { void pick(int n); }

    private void ask(String title, String initial, Answer answer) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(initial);
        input.selectAll();
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setPositiveButton("OK", (d, w) -> answer.ok(input.getText().toString()))
                .setNegativeButton("Batal", null).show();
    }

    private void confirm(String title, Runnable yes) {
        new AlertDialog.Builder(this).setTitle(title)
                .setPositiveButton("Ya", (d, w) -> yes.run())
                .setNegativeButton("Batal", null).show();
    }

    private SharedPreferences settings() { return getSharedPreferences("print", 0); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static void detach(View v) {
        if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(BG);
        return l;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView heading(String s) {
        TextView t = text(s, 15, Color.BLACK, true);
        t.setPadding(dp(4), dp(14), dp(4), dp(6));
        return t;
    }

    private View bar(String title, Runnable back) { return bar(title, back, null); }

    private View bar(String title, Runnable back, View right) {
        LinearLayout l = new LinearLayout(this);
        l.setBackgroundColor(Color.WHITE);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setElevation(dp(2));
        TextView arrow = text(back == null ? "" : "‹", 32, Color.BLACK, false);
        arrow.setGravity(Gravity.CENTER);
        if (back != null) arrow.setOnClickListener(v -> back.run());
        l.addView(arrow, new LinearLayout.LayoutParams(dp(52), dp(60)));
        TextView t = text(title, 17, Color.BLACK, true);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (right == null) l.addView(new View(this), new LinearLayout.LayoutParams(dp(52), 1));
        else l.addView(right, new LinearLayout.LayoutParams(-2, dp(44)));
        return l;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setBackground(round(Color.WHITE, 12));
        b.setOnClickListener(l);
        return b;
    }

    private View primary(String s, View.OnClickListener l) {
        Button b = button(s, l);
        b.setTextColor(Color.WHITE);
        b.setTextSize(18);
        b.setBackground(round(ACCENT, 32));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(56));
        lp.setMargins(dp(16), dp(8), dp(16), dp(12));
        b.setLayoutParams(lp);
        return b;
    }

    private void tileRow(LinearLayout root, View left, View right) {
        LinearLayout r = new LinearLayout(this);
        for (View v : new View[]{left, right}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
            lp.setMargins(dp(6), dp(6), dp(6), dp(6));
            r.addView(v, lp);
        }
        root.addView(r, new LinearLayout.LayoutParams(-1, 0, 1)); // mengisi sisa layar
    }

    private TextView tile(String icon, String label, View.OnClickListener l) {
        android.text.SpannableString s = new android.text.SpannableString(icon + "\n" + label);
        s.setSpan(new android.text.style.RelativeSizeSpan(2.4f), 0, icon.length(), 0);
        TextView t = text("", 18, Color.DKGRAY, false);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(Color.WHITE, 16));
        t.setPadding(dp(8), dp(8), dp(8), dp(8));
        t.setMinHeight(dp(140));
        t.setOnClickListener(l);
        return t;
    }

    /** Pilihan bergambar berdampingan; yang terpilih diberi warna. */
    private View pictures(String[] labels, int[] icons, int selected, Choice choice) {
        LinearLayout l = new LinearLayout(this);
        for (int n = 0; n < labels.length; n++) {
            int index = n;
            boolean on = n == selected;
            TextView t = text(labels[n], 14, on ? Color.WHITE : Color.BLACK, on);
            android.graphics.drawable.Drawable picture = getDrawable(icons[n]).mutate();
            picture.setTint(on ? Color.WHITE : Color.DKGRAY);
            picture.setBounds(0, 0, dp(56), dp(56));
            t.setCompoundDrawables(null, picture, null, null);
            t.setCompoundDrawablePadding(dp(6));
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(8), dp(12), dp(8), dp(12));
            t.setBackground(round(on ? ACCENT : Color.WHITE, 12));
            t.setOnClickListener(v -> choice.pick(index));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            l.addView(t, lp);
        }
        return l;
    }

    private View segment(String[] options, int selected, Choice choice) {
        LinearLayout l = new LinearLayout(this);
        l.setBackground(round(SOFT, 12));
        for (int n = 0; n < options.length; n++) {
            int index = n;
            TextView t = text(options[n], 13, n == selected ? Color.WHITE : Color.BLACK, n == selected);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(2), dp(12), dp(2), dp(12));
            if (n == selected) t.setBackground(round(ACCENT, 12));
            t.setOnClickListener(v -> choice.pick(index));
            l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return l;
    }

    private void row(LinearLayout root, View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        for (View v : views) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            r.addView(v, lp);
        }
        root.addView(r);
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }
}
