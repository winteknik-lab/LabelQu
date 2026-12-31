package id.labelqu;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.function.UnaryOperator;

public class MainActivity extends Activity {
    private static final String USB_PERMISSION = "id.labelqu.USB_PERMISSION";
    private LabelView label;
    private byte[] pendingJob;
    // PDF aktif: setiap halaman dicetak dengan posisi dan suntingan yang sama.
    private Uri pdfUri;
    private LabelView.Item pdfItem;
    private int pdfPages;
    private final List<UnaryOperator<Bitmap>> pdfEdits = new ArrayList<>();

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            boolean ok = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            if (ok && d != null && pendingJob != null) sendUsb(d, pendingJob);
            else toast("Izin USB ditolak");
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        label = new LabelView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);
        root.addView(label);
        section(root, "Resi & gambar");
        row(root, button("Cetak PDF", v -> pick("application/pdf", 2)),
                  button("+ Gambar", v -> pick("image/*", 1)),
                  button("Watermark", v -> watermarks()));
        row(root, button("Crop", v -> crop()),
                  button("Potong otomatis", v -> edit(MainActivity::trim)),
                  button("Putar 90°", v -> edit(MainActivity::rotate)));
        section(root, "Buat label");
        row(root, button("+ Teks", v -> ask("Isi teks", "Teks", t -> add("TEXT", t, 100, 32))),
                  button("+ Barcode", v -> chooseBarcode()),
                  button("+ QR", v -> ask("Isi QR", "", t -> add("QR_CODE", t, 160, 160))));
        row(root, button("Edit isi", v -> editSelected()),
                  button("Perbesar", v -> resize(1.1f)),
                  button("Perkecil", v -> resize(1 / 1.1f)));
        row(root, button("Hapus", v -> { label.items.remove(label.selected); label.selected = null; label.invalidate(); }),
                  button("Simpan", v -> ask("Nama template", "", this::save)),
                  button("Buka", v -> open()));
        section(root, "Cetak");
        row(root, button("Ukuran label", v -> askSize()),
                  button("Kejelasan", v -> askThreshold()),
                  button("Jenis kertas", v -> askPaper()));
        row(root, button("Cetak USB (OTG)", v -> askCopies(this::printUsb)),
                  button("Bluetooth", v -> askCopies(this::printBluetooth)));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, filter);
    }

    @Override protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        super.onDestroy();
    }

    // ---------- Editor ----------

    private void add(String type, String data, int w, int h) {
        if (!data.isEmpty()) label.add(new LabelView.Item(type, data, w, h));
    }

    private void chooseBarcode() {
        String[] types = {"CODE_128", "EAN_13", "CODE_39", "UPC_A"};
        new AlertDialog.Builder(this).setTitle("Jenis barcode").setItems(types, (d, n) ->
                ask("Data " + types[n], "", s -> add(types[n], s, label.dotsW() - 32, 80))).show();
    }

    private void editSelected() {
        LabelView.Item i = label.selected;
        if (i == null || i.type.equals("IMAGE")) { toast("Pilih teks atau kode dulu"); return; }
        ask("Ubah isi", i.data, s -> { if (!s.isEmpty()) i.data = s; label.invalidate(); });
    }

    private void resize(float f) {
        LabelView.Item i = label.selected;
        if (i == null) { toast("Pilih elemen dulu"); return; }
        i.w = Math.max(16, Math.round(i.w * f));
        i.h = Math.max(16, Math.round(i.h * f));
        label.invalidate();
    }

    private void crop() {
        LabelView.Item i = label.selected;
        if (i == null || i.image == null) { toast("Pilih gambar dulu"); return; }
        CropView view = new CropView(this, i.image);
        new AlertDialog.Builder(this).setTitle("Geser sudut kotak").setView(view)
                .setPositiveButton("Potong", (d, w) -> {
                    Rect r = view.selection();
                    float dotsPerPixel = i.w / (float) i.image.getWidth();
                    setImage(i, Bitmap.createBitmap(i.image, r.left, r.top, r.width(), r.height()));
                    i.w = Math.max(1, Math.round(r.width() * dotsPerPixel));
                    i.h = Math.max(1, Math.round(r.height() * dotsPerPixel));
                    label.invalidate();
                })
                .setNegativeButton("Batal", null).show();
    }

    private static void setImage(LabelView.Item i, Bitmap b) {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, png);
        i.data = Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP);
        i.image = b;
    }

    private void askSize() {
        String[] options = {"100 x 120 mm", "100 x 100 mm", "100 x 150 mm", "50 x 30 mm", "Ukuran lain"};
        int[][] sizes = {{100, 120}, {100, 100}, {100, 150}, {50, 30}};
        new AlertDialog.Builder(this).setTitle("Ukuran label").setItems(options, (d, n) -> {
            if (n < sizes.length) setSize(sizes[n][0], sizes[n][1]);
            else ask("Lebar x tinggi (mm)", label.widthMm + "x" + label.heightMm, s -> {
                try {
                    String[] p = s.toLowerCase(Locale.ROOT).split("x");
                    setSize(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()));
                } catch (RuntimeException e) { toast("Contoh: 50x30"); }
            });
        }).show();
    }

    private void setSize(int w, int h) {
        if (w < 10 || w > 104 || h < 10 || h > 300) { toast("Lebar 10-104, tinggi 10-300"); return; }
        label.widthMm = w;
        label.heightMm = h;
        if (pdfItem != null) fit(pdfItem);
        label.requestLayout();
        label.invalidate();
    }

    private void fit(LabelView.Item i) {
        float f = Math.min(label.dotsW() / (float) i.image.getWidth(), label.dotsH() / (float) i.image.getHeight());
        i.w = Math.max(1, Math.round(i.image.getWidth() * f));
        i.h = Math.max(1, Math.round(i.image.getHeight() * f));
        i.x = (label.dotsW() - i.w) / 2;
        i.y = 0;
    }

    private void askThreshold() {
        SharedPreferences prefs = getSharedPreferences("print", 0);
        SeekBar bar = new SeekBar(this);
        bar.setMax(254);
        bar.setProgress(prefs.getInt("threshold", 180));
        bar.setPadding(48, 32, 48, 32);
        new AlertDialog.Builder(this).setTitle("Kejelasan (geser kanan = lebih tebal)").setView(bar)
                .setPositiveButton("OK", (d, w) ->
                        prefs.edit().putInt("threshold", Math.max(1, bar.getProgress())).apply())
                .setNegativeButton("Batal", null).show();
    }

    private void askPaper() {
        SharedPreferences prefs = getSharedPreferences("print", 0);
        new AlertDialog.Builder(this).setTitle("Jenis kertas")
                .setSingleChoiceItems(new String[]{"Gap", "Black mark", "Kontinu"}, prefs.getInt("paper", 0),
                        (d, n) -> { prefs.edit().putInt("paper", n).apply(); d.dismiss(); }).show();
    }

    // ---------- Gambar: crop, putar, potong otomatis ----------

    private void edit(UnaryOperator<Bitmap> op) {
        LabelView.Item i = label.selected;
        if (i == null || i.image == null) { toast("Pilih gambar dulu"); return; }
        int oldW = i.image.getWidth();
        float dotsPerPixel = i.w / (float) oldW;
        setImage(i, op.apply(i.image));
        if (i == pdfItem) { pdfEdits.add(op); fit(i); }
        else {
            i.w = Math.max(1, Math.round(i.image.getWidth() * dotsPerPixel));
            i.h = Math.max(1, Math.round(i.image.getHeight() * dotsPerPixel));
            if (i.w > label.dotsW() || i.h > label.dotsH()) fit(i);
        }
        label.invalidate();
    }

    private void crop() {
        LabelView.Item i = label.selected;
        if (i == null || i.image == null) { toast("Pilih gambar dulu"); return; }
        CropView view = new CropView(this, i.image);
        new AlertDialog.Builder(this).setTitle("Geser sudut kotak").setView(view)
                .setPositiveButton("Potong", (d, w) -> {
                    Rect r = view.selection();
                    // Disimpan sebagai pecahan agar berlaku untuk semua halaman PDF.
                    float iw = i.image.getWidth(), ih = i.image.getHeight();
                    float l = r.left / iw, t = r.top / ih, cw = r.width() / iw, ch = r.height() / ih;
                    edit(b -> {
                        int x = Math.min(b.getWidth() - 1, Math.round(l * b.getWidth()));
                        int y = Math.min(b.getHeight() - 1, Math.round(t * b.getHeight()));
                        return Bitmap.createBitmap(b, x, y,
                                Math.max(1, Math.min(b.getWidth() - x, Math.round(cw * b.getWidth()))),
                                Math.max(1, Math.min(b.getHeight() - y, Math.round(ch * b.getHeight()))));
                    });
                })
                .setNegativeButton("Batal", null).show();
    }

    private static Bitmap rotate(Bitmap b) {
        Matrix m = new Matrix();
        m.postRotate(90);
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    /** Membuang tepi putih di sekeliling resi. */
    private static Bitmap trim(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int left = w, top = h, right = -1, bottom = -1;
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++)
                if (Tspl.isDark(row[x], 230)) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = y;
                }
        }
        if (right < 0) return b;
        return Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1);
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

    // ---------- Watermark gambar ----------

    private void watermarks() {
        SharedPreferences prefs = getSharedPreferences("watermarks", 0);
        String[] keys = prefs.getAll().keySet().toArray(new String[0]);
        Arrays.sort(keys);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(32, 16, 32, 16);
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
            preview.setMaxHeight(240);
            preview.setOnClickListener(v -> { dialog.dismiss(); chooseFade(b, data); });
            preview.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this).setTitle("Hapus watermark ini?")
                        .setPositiveButton("Hapus", (d, w) -> { prefs.edit().remove(key).apply(); dialog.dismiss(); })
                        .setNegativeButton("Batal", null).show();
                return true;
            });
            box.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        }
        TextView help = new TextView(this);
        help.setText(box.getChildCount() == 0 ? "Belum ada. Tekan + Gambar baru."
                : "Ketuk untuk memakai, tahan untuk menghapus.");
        box.addView(help);
        dialog.show();
    }

    private void chooseFade(Bitmap b, String data) {
        new AlertDialog.Builder(this).setTitle("Ketebalan")
                .setItems(new String[]{"Penuh", "Sedang", "Tipis"}, (d, n) -> {
                    int w = Math.round(label.dotsW() * 0.7f);
                    int h = Math.max(1, Math.round(w * b.getHeight() / (float) b.getWidth()));
                    if (h > label.dotsH() / 3) {
                        h = label.dotsH() / 3;
                        w = Math.max(1, Math.round(h * b.getWidth() / (float) b.getHeight()));
                    }
                    LabelView.Item i = new LabelView.Item("LOGO", data, w, h);
                    i.image = b;
                    i.fade = n;
                    i.x = (label.dotsW() - w) / 2;
                    i.y = label.dotsH() - h - 16;
                    label.add(i);
                }).show();
    }

    private void save(String name) {
        if (name.isEmpty()) return;
        try {
            getSharedPreferences("templates", 0).edit().putString(name, label.toJson()).apply();
            toast("Tersimpan");
        } catch (Exception e) { toast(e.getMessage()); }
    }

    private void open() {
        SharedPreferences prefs = getSharedPreferences("templates", 0);
        String[] names = prefs.getAll().keySet().toArray(new String[0]);
        Arrays.sort(names);
        if (names.length == 0) { toast("Belum ada template"); return; }
        new AlertDialog.Builder(this).setTitle("Buka template").setItems(names, (d, n) -> {
            try { label.load(prefs.getString(names[n], "")); }
            catch (Exception e) { toast("Template rusak"); }
        }).show();
    }

    private void pick(String mime, int request) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(mime), request);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        try {
            Uri uri = data.getData();
            if (request == 3) {
                Bitmap b = scaleDown(readImage(uri), 1200);
                String png = encodePng(b);
                getSharedPreferences("watermarks", 0).edit()
                        .putString(String.valueOf(System.currentTimeMillis()), png).apply();
                chooseFade(b, png);
                return;
            }
            boolean isPdf = request == 2;
            int pages = isPdf ? pageCount(uri) : 0;
            Bitmap b = isPdf ? pdfPage(uri, 0) : scaleDown(readImage(uri), 1600);
            LabelView.Item i = new LabelView.Item("IMAGE", "", 1, 1);
            setImage(i, b);
            fit(i);
            if (isPdf) {
                label.items.remove(pdfItem); // ganti PDF lama, watermark tetap
                pdfItem = i;
                pdfUri = uri;
                pdfPages = pages;
                pdfEdits.clear();
                label.items.add(0, i);
                label.selected = i;
                label.invalidate();
                toast(pages + " halaman, semuanya akan dicetak");
            } else label.add(i);
        } catch (Exception e) { toast("Gagal membuka berkas: " + e.getMessage()); }
    }

    private static Bitmap scaleDown(Bitmap b, int max) {
        float f = Math.min(1f, max / (float) Math.max(b.getWidth(), b.getHeight()));
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * f)),
                Math.max(1, Math.round(b.getHeight() * f)), true);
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
        try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "r");
             PdfRenderer pdf = new PdfRenderer(fd);
             PdfRenderer.Page page = pdf.openPage(index)) {
            // Dua kali resolusi cetak supaya barcode tetap tajam.
            float f = 2f * Math.max(label.dotsW(), label.dotsH()) / Math.max(page.getWidth(), page.getHeight());
            Bitmap b = Bitmap.createBitmap(Math.round(page.getWidth() * f),
                    Math.round(page.getHeight() * f), Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
            return b;
        }
    }

    // ---------- Cetak ----------

    private interface Printer { void print(byte[] job); }

    private void askCopies(Printer printer) {
        ask("Jumlah salinan", "1", s -> {
            int n;
            try { n = Integer.parseInt(s.trim()); } catch (NumberFormatException e) { n = 0; }
            if (n < 1 || n > 999) { toast("Isi 1-999"); return; }
            SharedPreferences prefs = getSharedPreferences("print", 0);
            int paper = prefs.getInt("paper", 0), threshold = prefs.getInt("threshold", 180);
            boolean pdf = pdfItem != null && label.items.contains(pdfItem);
            toast("Menyiapkan cetakan...");
            new Thread(() -> {
                try {
                    ByteArrayOutputStream job = new ByteArrayOutputStream();
                    int pages = pdf ? pdfPages : 1;
                    for (int page = 0; page < pages; page++) {
                        Bitmap b = pdf ? label.render(pdfItem, pageItem(page)) : label.render();
                        int w = b.getWidth(), h = b.getHeight();
                        int[] px = new int[w * h];
                        b.getPixels(px, 0, w, 0, 0, w, h);
                        job.write(Tspl.job(px, w, h, label.widthMm, label.heightMm, paper, 8, n, threshold));
                    }
                    runOnUiThread(() -> printer.print(job.toByteArray()));
                } catch (Exception | OutOfMemoryError e) { toast("Gagal menyiapkan: " + e.getMessage()); }
            }).start();
        });
    }

    private LabelView.Item pageItem(int page) throws IOException {
        if (page == 0) return pdfItem;
        Bitmap b = pdfPage(pdfUri, page);
        for (UnaryOperator<Bitmap> op : pdfEdits) b = op.apply(b);
        LabelView.Item i = new LabelView.Item("IMAGE", "", 1, 1);
        i.image = b;
        fit(i);
        i.x = pdfItem.x;
        i.y = pdfItem.y;
        float f = Math.min(pdfItem.w / (float) i.w, pdfItem.h / (float) i.h);
        i.w = Math.max(1, Math.round(i.w * f));
        i.h = Math.max(1, Math.round(i.h * f));
        return i;
    }

    private static UsbInterface printerInterface(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++)
            if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_PRINTER)
                return d.getInterface(i);
        for (int i = 0; i < d.getInterfaceCount(); i++)
            if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_VENDOR_SPEC)
                return d.getInterface(i);
        return null;
    }

    private void printUsb(byte[] job) {
        UsbManager m = (UsbManager) getSystemService(USB_SERVICE);
        for (UsbDevice d : m.getDeviceList().values()) {
            if (printerInterface(d) == null) continue;
            pendingJob = job;
            if (m.hasPermission(d)) sendUsb(d, job);
            else {
                int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                m.requestPermission(d, PendingIntent.getBroadcast(this, 0,
                        new Intent(USB_PERMISSION).setPackage(getPackageName()), flags));
            }
            return;
        }
        toast("Printer USB tidak ditemukan. Cek kabel OTG dan daya printer.");
    }

    private void sendUsb(UsbDevice d, byte[] job) {
        pendingJob = null;
        new Thread(() -> {
            UsbManager m = (UsbManager) getSystemService(USB_SERVICE);
            UsbInterface face = printerInterface(d);
            UsbEndpoint out = null;
            for (int i = 0; face != null && i < face.getEndpointCount(); i++) {
                UsbEndpoint e = face.getEndpoint(i);
                if (e.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK
                        && e.getDirection() == UsbConstants.USB_DIR_OUT) out = e;
            }
            UsbDeviceConnection c = out == null ? null : m.openDevice(d);
            if (c == null) { toast("Tidak bisa membuka printer"); return; }
            try {
                if (!c.claimInterface(face, true)) { toast("Printer sedang dipakai"); return; }
                int sent = 0;
                while (sent < job.length) {
                    int n = c.bulkTransfer(out, job, sent, Math.min(4096, job.length - sent), 30000);
                    if (n <= 0) { toast("Pengiriman USB gagal"); return; }
                    sent += n;
                }
                toast("Data terkirim ke printer");
            } finally {
                c.releaseInterface(face);
                c.close();
            }
        }).start();
    }

    @SuppressWarnings("MissingPermission")
    private void printBluetooth(byte[] job) {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1);
            toast("Setelah mengizinkan, tekan Cetak lagi");
            return;
        }
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) { toast("Aktifkan Bluetooth"); return; }
        List<BluetoothDevice> list = new ArrayList<>(a.getBondedDevices());
        if (list.isEmpty()) { toast("Pairing printer dulu di Pengaturan"); return; }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = list.get(i).getName();
        new AlertDialog.Builder(this).setTitle("Pilih printer").setItems(names, (d, n) -> new Thread(() -> {
            UUID spp = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
            try (BluetoothSocket s = list.get(n).createRfcommSocketToServiceRecord(spp)) {
                s.connect();
                s.getOutputStream().write(job);
                s.getOutputStream().flush();
                SystemClock.sleep(1500); // beri waktu buffer terkirim sebelum ditutup
                toast("Data terkirim ke printer");
            } catch (IOException e) { toast("Bluetooth gagal: " + e.getMessage()); }
        }).start()).show();
    }

    // ---------- Bantuan UI ----------

    private interface Answer { void ok(String s); }

    private void ask(String title, String initial, Answer answer) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(initial);
        input.selectAll();
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setPositiveButton("OK", (d, w) -> answer.ok(input.getText().toString()))
                .setNegativeButton("Batal", null).show();
    }

    private void section(LinearLayout root, String title) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(8, 24, 8, 4);
        root.addView(t);
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private void row(LinearLayout root, Button... buttons) {
        LinearLayout r = new LinearLayout(this);
        for (Button b : buttons) r.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(r);
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }
}
