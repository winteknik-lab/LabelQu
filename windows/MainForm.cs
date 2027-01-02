using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Drawing.Printing;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Web.Script.Serialization;
using System.Threading.Tasks;
using System.Windows.Forms;
using Windows.Data.Pdf;
using Windows.Storage;
using Windows.Storage.Streams;

namespace LabelQu
{
    public class Mark
    {
        public string File { get; set; }
        public int X { get; set; }
        public int Y { get; set; }
        public int Width { get; set; }
    }

    public class Settings
    {
        public string Printer { get; set; } = "";
        public Dictionary<string, int> Languages { get; set; } = new();
        public int WidthMm { get; set; } = 100;
        public int HeightMm { get; set; } = 120;
        public int Paper { get; set; }
        public int Threshold { get; set; } = 180;
        public int Shade { get; set; } = 1;
        public int ShadeLevel { get; set; } = 4;
        public int Opacity { get; set; } = 16;
        public Mark Mark { get; set; }
        public bool Landscape { get; set; }
        public int Direction { get; set; }
        public int Crop { get; set; }
        public bool Browser { get; set; }
        public float CropX { get; set; }
        public float CropY { get; set; }
        public float CropW { get; set; } = 1;
        public float CropH { get; set; } = 1;
        /// Letak tanda air per berkas dan bentuk kertas.
        public Dictionary<string, Mark> Places { get; set; } = new();
    }

    class Canvas : Panel
    {
        public Canvas() { DoubleBuffered = true; ResizeRedraw = true; }
    }

    class MainForm : Form
    {
        static readonly Color Accent = Color.FromArgb(15, 118, 110);
        static readonly int[] Bayer = { 0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5 };

        readonly string home = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "LabelQu");
        string Library => Path.Combine(home, "watermarks");
        Settings settings = new();

        // dokumen aktif
        PdfDocument pdf;
        Bitmap image, raw, markImage;
        string docPath;
        int pages, page, cropMode;
        RectangleF cropBox = new(0, 0, 1, 1);
        bool busy, loading = true;

        // pratinjau
        readonly Canvas preview = new() { Dock = DockStyle.Fill, BackColor = Color.FromArgb(185, 193, 193) };
        Bitmap view, cache, dithered; // halaman tanpa tanda air, salinan seukuran layar, tanda air berbintik
        string ditherKey;
        Point dragStart;
        Rectangle selection;
        bool dragging, resizing, selected;
        Point markOffset, anchor;
        bool anchorLeft, anchorTop;

        readonly ComboBox printer = Choice(), language = Choice("TSPL", "ZPL", "EPL"), size = Choice("100x120", "100x100", "100x150", "78x100", "Lain"),
            paper = Choice("Gap", "Black mark", "Kontinu"),
            shade = Choice("Tebal", "Bayangan", "Hilang"), marks = Choice();
        readonly RadioButton portrait = Picture("Potrait", false, false), landscape = Picture("Landscape", true, false),
            first = Picture("Arah 1", false, false), second = Picture("Arah 2", false, true);
        readonly RadioButton cropNone = CropButton("Tidak", 0), cropAuto = CropButton("Otomatis", 1), cropManual = CropButton("Manual", 2);
        readonly Button setting = new() { Width = 300, Height = 40 };
        Form settingsWindow;
        readonly NotifyIcon tray = new();
        readonly Timer inbox = new() { Interval = 700 };
        string incoming;
        bool quitting;
        int renderSide = 1920;
        string PrinterName => printer.SelectedItem?.ToString() ?? "";
        string LanguageName => language.SelectedItem?.ToString() ?? "TSPL";
        readonly NumericUpDown widthBox = Number(10, 104), heightBox = Number(10, 300), copies = Number(1, 999);
        readonly TrackBar clarity = Slider(1, 254), opacity = Slider(1, 16), shadeLevel = Slider(1, 12);
        readonly TextBox range = new() { Width = 300 };
        readonly Label fileName = Caption("Belum ada berkas"), pageLabel = Caption("-"), status = Caption("");
        readonly Button print = new() { Text = "Cetak", Width = 300, Height = 48, BackColor = Accent, ForeColor = Color.White, FlatStyle = FlatStyle.Flat };

        static int Clamp(int v, int min, int max) => Math.Max(min, Math.Min(max, v));

        static ComboBox Choice(params string[] items)
        {
            var c = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Width = 300 };
            c.Items.AddRange(items);
            return c;
        }
        /// Tombol pilihan bergambar: lembar kertas dengan sketsa gunung.
        static RadioButton Picture(string text, bool wide, bool upsideDown)
        {
            var art = new Bitmap(48, 48);
            using (var g = Graphics.FromImage(art))
            using (var pen = new Pen(Color.FromArgb(40, 40, 40), 2.5f) { LineJoin = LineJoin.Round })
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                var sheet = wide ? new Rectangle(3, 10, 42, 28) : new Rectangle(10, 3, 28, 42);
                g.DrawRectangle(pen, sheet);
                int l = sheet.Left, b = sheet.Bottom, w = sheet.Width;
                g.DrawPolygon(pen, new[] { new Point(l + 4, b - 7), new Point(l + w * 2 / 5, b - 19), new Point(l + w * 3 / 5, b - 12),
                    new Point(l + w * 7 / 10, b - 15), new Point(l + w - 4, b - 7) });
                g.DrawEllipse(pen, sheet.Right - 11, sheet.Top + 5, 6, 6);
            }
            if (upsideDown) art.RotateFlip(RotateFlipType.Rotate180FlipNone);
            return new RadioButton
            {
                Text = text, Image = art, Appearance = Appearance.Button, Width = 147, Height = 86,
                TextAlign = ContentAlignment.BottomCenter, ImageAlign = ContentAlignment.TopCenter,
                TextImageRelation = TextImageRelation.ImageAboveText
            };
        }

        static RadioButton CropButton(string text, int kind)
        {
            var art = new Bitmap(40, 40);
            using (var g = Graphics.FromImage(art))
            using (var pen = new Pen(Color.FromArgb(40, 40, 40), 2))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.DrawRectangle(pen, 8, 3, 24, 34);
                if (kind == 1)
                    using (var dash = new Pen(Accent, 2) { DashStyle = DashStyle.Dash }) g.DrawRectangle(dash, 12, 8, 16, 20);
                if (kind == 2)
                {
                    g.DrawEllipse(pen, 13, 25, 6, 6);
                    g.DrawEllipse(pen, 22, 25, 6, 6);
                    g.DrawLine(pen, 18, 26, 27, 9);
                    g.DrawLine(pen, 23, 26, 14, 9);
                }
            }
            return new RadioButton
            {
                Text = text, Image = art, Appearance = Appearance.Button, Width = 96, Height = 74, AutoCheck = false,
                TextAlign = ContentAlignment.BottomCenter, ImageAlign = ContentAlignment.TopCenter,
                TextImageRelation = TextImageRelation.ImageAboveText
            };
        }

        /// Tombol buka berkas: dokumen merah bertulisan PDF, atau gambar.
        static Button OpenButton(string text, bool isPdf, EventHandler action)
        {
            var art = new Bitmap(48, 48);
            using (var g = Graphics.FromImage(art))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.AntiAliasGridFit;
                var ink = isPdf ? Color.FromArgb(211, 47, 47) : Accent;
                using var pen = new Pen(ink, 2.5f) { LineJoin = LineJoin.Round };
                if (isPdf)
                {
                    g.DrawPolygon(pen, new[] { new Point(9, 3), new Point(30, 3), new Point(40, 13), new Point(40, 45), new Point(9, 45) });
                    g.DrawLines(pen, new[] { new Point(30, 3), new Point(30, 13), new Point(40, 13) });
                    using var font = new Font("Segoe UI", 12, FontStyle.Bold, GraphicsUnit.Pixel);
                    using var brush = new SolidBrush(ink);
                    using var centered = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center };
                    g.DrawString("PDF", font, brush, new RectangleF(9, 17, 31, 22), centered);
                }
                else
                {
                    g.DrawRectangle(pen, 5, 9, 38, 30);
                    g.DrawPolygon(pen, new[] { new Point(9, 34), new Point(19, 20), new Point(26, 28), new Point(30, 24), new Point(39, 34) });
                    g.DrawEllipse(pen, 31, 14, 6, 6);
                }
            }
            var b = new Button
            {
                Text = text, Image = art, Width = 147, Height = 86, TextAlign = ContentAlignment.BottomCenter,
                ImageAlign = ContentAlignment.TopCenter, TextImageRelation = TextImageRelation.ImageAboveText
            };
            b.Click += action;
            return b;
        }

        static NumericUpDown Number(int min, int max) => new() { Minimum = min, Maximum = max, Value = min, Width = 90 };
        static TrackBar Slider(int min, int max) => new() { Minimum = min, Maximum = max, Value = max, Width = 300, TickStyle = TickStyle.None };
        static Label Caption(string text) => new() { Text = text, AutoSize = true, MaximumSize = new Size(300, 0), Margin = new Padding(3, 10, 3, 2) };

        static Button Command(string text, EventHandler action, int width = 148)
        {
            var b = new Button { Text = text, Width = width, Height = 32 };
            b.Click += action;
            return b;
        }

        static FlowLayoutPanel Row(params Control[] controls)
        {
            var row = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0) };
            row.Controls.AddRange(controls);
            return row;
        }

        public MainForm()
        {
            Text = "LabelQu";
            Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            Font = new Font("Segoe UI", 9.5f);
            AutoScaleDimensions = new SizeF(96, 96);
            AutoScaleMode = AutoScaleMode.Dpi;
            ClientSize = new Size(1000, 720);
            AllowDrop = true;
            Directory.CreateDirectory(Library);
            Load_();

            var side = new FlowLayoutPanel { Dock = DockStyle.Right, Width = 340, FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true, Padding = new Padding(10) };
            var bottom = new FlowLayoutPanel { Dock = DockStyle.Bottom, AutoSize = true, FlowDirection = FlowDirection.TopDown, WrapContents = false, Padding = new Padding(10) };
            var right = new Panel { Dock = DockStyle.Right, Width = 340 };
            side.Dock = DockStyle.Fill;
            right.Controls.Add(side);
            right.Controls.Add(bottom);
            Controls.Add(preview);
            Controls.Add(right);

            void Add(params Control[] c) => side.Controls.AddRange(c);
            var logo = new PictureBox { Image = new Icon(Icon, 48, 48).ToBitmap(), Size = new Size(40, 40), SizeMode = PictureBoxSizeMode.Zoom, Cursor = Cursors.Hand };
            var title = new Label { Text = "LabelQu", AutoSize = true, Font = new Font("Segoe UI", 16, FontStyle.Bold), ForeColor = Accent, Cursor = Cursors.Hand, Margin = new Padding(6, 5, 3, 3) };
            logo.Click += (_, _) => About();
            title.Click += (_, _) => About();
            setting.Click += (_, _) => ShowSettings();
            Add(Row(logo, title),
                Row(OpenButton("Buka PDF", true, async (_, _) => await Browse("PDF|*.pdf")),
                    OpenButton("Buka gambar", false, async (_, _) => await Browse("Gambar|*.png;*.jpg;*.jpeg;*.bmp"))),
                fileName, setting,
                Caption("Ukuran kertas (mm): pilihan, lebar, tinggi"), size, Row(widthBox, heightBox),
                Caption("Jenis kertas"), paper, Caption("Potong"), Row(cropNone, cropAuto, cropManual),
                Caption("Kejelasan"), clarity, Caption("Tulisan abu-abu (mis. COD)"), shade, Caption("Kejelasan bayangan"), shadeLevel,
                Caption("Tanda Air Saya (klik logonya, seret untuk memindah, tarik sudut untuk ukuran)"), marks,
                Row(Command("+ Gambar baru...", (_, _) => AddMark()), Command("Hapus tersimpan", (_, _) => DeleteMark())),
                Caption("Opasitas tanda air"), opacity);
            bottom.Controls.AddRange(new Control[] {
                Row(Command("‹", (_, _) => Turn(-1), 60), pageLabel, Command("›", (_, _) => Turn(1), 60)),
                Caption("Halaman (mis. 1-5,8; kosong = semua)"), range,
                Row(Caption("Salinan"), copies), print, status });

            foreach (string p in PrinterSettings.InstalledPrinters)
                if (p != Bridge.PrinterName) printer.Items.Add(p); // printer penerima, bukan printer cetak
            if (printer.Items.Contains(settings.Printer)) printer.SelectedItem = settings.Printer;
            else if (printer.Items.Count > 0) printer.SelectedIndex = 0;
            ShowLanguage();
            widthBox.Value = Clamp(settings.WidthMm, 10, 104);
            heightBox.Value = Clamp(settings.HeightMm, 10, 300);
            ShowSize();
            paper.SelectedIndex = Clamp(settings.Paper, 0, 2);
            cropMode = Clamp(settings.Crop, 0, 2);
            cropBox = new RectangleF(settings.CropX, settings.CropY, settings.CropW, settings.CropH);
            ShowCrop();
            (settings.Landscape ? landscape : portrait).Checked = true;
            (settings.Direction == 1 ? second : first).Checked = true;
            clarity.Value = Clamp(settings.Threshold, 1, 254);
            shade.SelectedIndex = Clamp(settings.Shade, 0, 2);
            shadeLevel.Value = Clamp(settings.ShadeLevel, 1, 12);
            opacity.Value = Clamp(settings.Opacity, 1, 16);
            ListMarks();
            loading = false;
            ShowSettingButton();

            printer.SelectedIndexChanged += (_, _) => { if (loading) return; settings.Printer = PrinterName; ShowLanguage(); ShowSettingButton(); Store(); };
            language.SelectedIndexChanged += (_, _) => { if (loading) return; settings.Languages[PrinterName] = language.SelectedIndex; ShowSettingButton(); Store(); };
            size.SelectedIndexChanged += (_, _) =>
            {
                if (loading || size.SelectedIndex == 4) return;
                var p = size.Text.Split('x');
                loading = true;
                widthBox.Value = int.Parse(p[0]);
                heightBox.Value = int.Parse(p[1]);
                loading = false;
                SizeChanged_();
            };
            widthBox.ValueChanged += (_, _) => SizeChanged_();
            heightBox.ValueChanged += (_, _) => SizeChanged_();
            paper.SelectedIndexChanged += (_, _) => Changed(() => settings.Paper = paper.SelectedIndex);
            clarity.ValueChanged += (_, _) => Changed(() => settings.Threshold = clarity.Value);
            shade.SelectedIndexChanged += (_, _) => Changed(() => settings.Shade = shade.SelectedIndex);
            shadeLevel.ValueChanged += (_, _) => Changed(() => settings.ShadeLevel = shadeLevel.Value);
            opacity.ValueChanged += (_, _) => Changed(() => settings.Opacity = opacity.Value);
            cropNone.Click += (_, _) => SetCrop(0);
            cropAuto.Click += (_, _) => SetCrop(1);
            cropManual.Click += (_, _) => SetCrop(2); // klik lagi untuk memilih ulang area
            landscape.CheckedChanged += (_, _) => SetLandscape(landscape.Checked);
            second.CheckedChanged += (_, _) => { if (loading) return; settings.Direction = second.Checked ? 1 : 0; Store(); };
            marks.SelectedIndexChanged += (_, _) => { if (!loading) UseMark(); };
            print.Click += async (_, _) => await PrintAll();
            DragEnter += (_, e) => { if (e.Data.GetDataPresent(DataFormats.FileDrop)) e.Effect = DragDropEffects.Copy; };
            DragDrop += async (_, e) => { var f = (string[])e.Data.GetData(DataFormats.FileDrop); if (f.Length > 0) await Open(f[0]); };
            preview.MouseDown += PreviewDown;
            preview.MouseMove += PreviewMove;
            preview.MouseUp += PreviewUp;
            preview.Paint += PreviewPaint;
            tray.Icon = Icon;
            tray.Text = "LabelQu";
            tray.ContextMenuStrip = new ContextMenuStrip();
            tray.ContextMenuStrip.Items.Add("Buka LabelQu", null, (_, _) => Restore());
            tray.ContextMenuStrip.Items.Add("Keluar", null, (_, _) => { quitting = true; Close(); });
            tray.DoubleClick += (_, _) => Restore();
            tray.Visible = settings.Browser;
            inbox.Tick += async (_, _) => await Receive();
            inbox.Enabled = settings.Browser;
            FormClosing += (_, e) =>
            {
                Store();
                // Tombol X hanya menyembunyikan, agar tetap siap menerima cetakan dari browser.
                if (settings.Browser && !quitting && e.CloseReason == CloseReason.UserClosing) { e.Cancel = true; Hide(); }
            };
            FormClosed += (_, _) => tray.Dispose();
        }

        // ---------- pengaturan ----------

        /// Ukuran kanvas yang dilihat; pada landscape kertasnya diputar, resinya tetap tegak.
        Size Dots => settings.Landscape
            ? new(settings.HeightMm * 8, settings.WidthMm * 8)
            : new(settings.WidthMm * 8, settings.HeightMm * 8);

        string PlaceKey => settings.Mark.File + "|" + Dots.Width + "x" + Dots.Height;

        void SetLandscape(bool on)
        {
            if (loading || settings.Landscape == on) return;
            if (settings.Mark != null) settings.Places[PlaceKey] = Copy(settings.Mark);
            settings.Landscape = on;
            if (settings.Mark != null && markImage != null)
            {
                if (settings.Places.TryGetValue(PlaceKey, out var saved)) settings.Mark = Copy(saved);
                else
                {
                    var m = settings.Mark;
                    m.Width = Math.Min(m.Width, Dots.Width);
                    m.X = (Dots.Width - m.Width) / 2;
                    m.Y = Math.Max(0, Dots.Height - m.Width * markImage.Height / markImage.Width - 16);
                }
            }
            Store();
            Redraw();
        }

        static Mark Copy(Mark m) => new() { File = m.File, X = m.X, Y = m.Y, Width = m.Width };

        void Load_()
        {
            string path = Path.Combine(home, "settings.json");
            if (!System.IO.File.Exists(path)) return;
            try { settings = new JavaScriptSerializer().Deserialize<Settings>(System.IO.File.ReadAllText(path)) ?? new Settings(); }
            catch (Exception e) when (e is ArgumentException || e is InvalidOperationException) { MessageBox.Show("Pengaturan lama rusak, memakai bawaan."); }
        }

        void Store() => System.IO.File.WriteAllText(Path.Combine(home, "settings.json"), new JavaScriptSerializer().Serialize(settings));

        void Changed(Action apply)
        {
            if (loading) return;
            apply();
            Store();
            Redraw();
        }

        void ShowLanguage() => language.SelectedIndex = settings.Languages.TryGetValue(PrinterName, out int n) ? Clamp(n, 0, 2) : 0;

        void ShowSize()
        {
            int n = size.Items.IndexOf(settings.WidthMm + "x" + settings.HeightMm);
            size.SelectedIndex = n < 0 ? 4 : n;
        }

        void SizeChanged_()
        {
            if (loading) return;
            settings.WidthMm = (int)widthBox.Value;
            settings.HeightMm = (int)heightBox.Value;
            loading = true;
            ShowSize();
            loading = false;
            FitMark();
            Store();
            Redraw();
        }

        // ---------- setting, versi, potong ----------

        void ShowSettingButton() => setting.Text = "\u2699 Setting: " + (PrinterName.Length == 0 ? "belum ada printer" : PrinterName + " \u00B7 " + LanguageName);

        public Form SettingsWindow()
        {
            if (settingsWindow != null) return settingsWindow;
            var panel = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true, Padding = new Padding(12) };
            var ok = new Button { Text = "OK", Width = 300, Height = 40, DialogResult = DialogResult.OK, BackColor = Accent, ForeColor = Color.White, FlatStyle = FlatStyle.Flat };
            panel.Controls.AddRange(new Control[] {
                Caption("Printer"), printer, Caption("Bahasa printer"), language,
                Caption("Orientasi kertas"), Row(portrait, landscape), Caption("Arah cetak"), Row(first, second),
                Command("Cetak tes", (_, _) => TestPrint(), 300),
                Caption("Cetak langsung dari browser (mis. Shopee): pilih printer LabelQu di jendela cetak Chrome."),
                Command("Pasang printer LabelQu", (_, _) => EnableBrowser(), 300), ok });
            settingsWindow = new Form
            {
                Text = "Setting", Font = Font, Icon = Icon, ClientSize = new Size(348, 590), AcceptButton = ok,
                FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false,
                ShowInTaskbar = false, StartPosition = FormStartPosition.CenterParent,
                AutoScaleDimensions = new SizeF(96, 96), AutoScaleMode = AutoScaleMode.Dpi
            };
            settingsWindow.Controls.Add(panel);
            return settingsWindow;
        }

        void ShowSettings() => SettingsWindow().ShowDialog(this);

        void About() => MessageBox.Show(this, "Versi " + Application.ProductVersion.Split('+')[0] + "\nCetak label dan resi ke printer thermal.", "LabelQu");

        void ShowCrop()
        {
            cropNone.Checked = cropMode == 0;
            cropAuto.Checked = cropMode == 1;
            cropManual.Checked = cropMode == 2;
        }

        void SetCrop(int mode)
        {
            if (busy) return;
            cropMode = mode;
            if (mode == 2) cropBox = new RectangleF(0, 0, 1, 1);
            ShowCrop();
            StoreCrop();
            Redraw();
        }

        void StoreCrop()
        {
            settings.Crop = cropMode;
            settings.CropX = cropBox.X;
            settings.CropY = cropBox.Y;
            settings.CropW = cropBox.Width;
            settings.CropH = cropBox.Height;
            Store();
        }

        // ---------- cetak dari browser ----------

        public void Restore()
        {
            Show();
            ShowInTaskbar = true;
            if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
            TopMost = true;
            TopMost = false;
            Activate();
        }

        void EnableBrowser()
        {
            if (!Bridge.Install())
            {
                MessageBox.Show(this, "Printer LabelQu belum terpasang. Klik Yes saat Windows meminta izin, lalu coba lagi.", "LabelQu");
                return;
            }
            AcceptBrowser();
            MessageBox.Show(this, "Printer LabelQu terpasang.\nDi jendela cetak Chrome, pilih tujuan \"LabelQu\" lalu klik Print.", "LabelQu");
        }

        public void AcceptBrowser()
        {
            settings.Browser = true;
            Store();
            Bridge.StartWithWindows(Application.ExecutablePath);
            tray.Visible = true;
            inbox.Enabled = true;
        }

        public string CurrentFile => docPath;

        async Task Receive()
        {
            incoming = Bridge.Take(home) ?? incoming;
            if (incoming == null || busy) return;
            string path = incoming;
            incoming = null;
            Restore();
            await Open(path, true);
        }

        // ---------- berkas ----------

        async Task Browse(string filter)
        {
            using var d = new OpenFileDialog { Filter = filter };
            if (d.ShowDialog(this) == DialogResult.OK) await Open(d.FileName);
        }

        public async Task Open(string path, bool fromBrowser = false)
        {
            if (busy) return;
            try
            {
                if (path.EndsWith(".pdf", StringComparison.OrdinalIgnoreCase))
                {
                    var file = await StorageFile.GetFileFromPathAsync(Path.GetFullPath(path));
                    pdf = await PdfDocument.LoadFromFileAsync(file);
                    image = null;
                    pages = (int)pdf.PageCount;
                }
                else
                {
                    using var source = new Bitmap(path);
                    image = new Bitmap(source);
                    pdf = null;
                    pages = 1;
                }
                docPath = path;
                page = 0;
                range.Text = "";
                renderSide = fromBrowser ? 3000 : 1920; // halaman dari browser sering lebih besar dari resinya
                cropMode = Clamp(settings.Crop, 0, 2);
                cropBox = new RectangleF(settings.CropX, settings.CropY, settings.CropW, settings.CropH);
                if (fromBrowser && cropMode == 0) cropMode = 1; // buang tepi putih tanpa mengubah setelan tersimpan
                ShowCrop();
                raw = await Page(0);
                fileName.Text = (fromBrowser ? "Dari browser" : Path.GetFileName(path)) + " (" + pages + " halaman)";
                Redraw();
            }
            catch (Exception e) { MessageBox.Show(this, "Gagal membuka berkas: " + e.Message); }
        }

        async Task<Bitmap> Page(int index)
        {
            if (pdf == null) return image;
            using var p = pdf.GetPage((uint)index);
            double f = renderSide / Math.Max(p.Size.Width, p.Size.Height);
            using var stream = new InMemoryRandomAccessStream();
            await p.RenderToStreamAsync(stream, new PdfPageRenderOptions
            {
                DestinationWidth = (uint)(p.Size.Width * f),
                DestinationHeight = (uint)(p.Size.Height * f)
            });
            using var rendered = new Bitmap(stream.AsStream());
            return new Bitmap(rendered);
        }

        async void Turn(int step)
        {
            if (busy || raw == null || page + step < 0 || page + step >= pages) return;
            try
            {
                page += step;
                raw = await Page(page);
                Redraw();
            }
            catch (Exception e) { MessageBox.Show(this, "Halaman gagal dibuka: " + e.Message); }
        }

        // ---------- gambar ----------

        /// Memutar 90 derajat searah jarum jam; hasilnya selebar h dan setinggi w.
        public static int[] Clockwise(int[] px, int w, int h)
        {
            var turned = new int[px.Length];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    turned[x * h + (h - 1 - y)] = px[y * w + x];
            return turned;
        }

        static int[] Pixels(Bitmap b)
        {
            var data = b.LockBits(new Rectangle(0, 0, b.Width, b.Height), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
            var px = new int[b.Width * b.Height];
            Marshal.Copy(data.Scan0, px, 0, px.Length);
            b.UnlockBits(data);
            return px;
        }

        static Bitmap FromPixels(int[] px, int w, int h)
        {
            var b = new Bitmap(w, h, PixelFormat.Format32bppPArgb); // hanya hitam, putih, atau transparan
            var data = b.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.WriteOnly, PixelFormat.Format32bppPArgb);
            Marshal.Copy(px, 0, data.Scan0, px.Length);
            b.UnlockBits(data);
            return b;
        }

        static Rectangle Content(Bitmap b)
        {
            var px = Pixels(b);
            int left = b.Width, top = b.Height, right = -1, bottom = -1;
            for (int y = 0; y < b.Height; y++)
                for (int x = 0; x < b.Width; x++)
                {
                    int c = px[y * b.Width + x];
                    if ((c >> 24 & 255) > 127 && ((c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114) / 1000 < 230)
                    {
                        left = Math.Min(left, x); right = Math.Max(right, x);
                        top = Math.Min(top, y); bottom = y;
                    }
                }
            return right < 0 ? new Rectangle(0, 0, b.Width, b.Height) : Rectangle.FromLTRB(left, top, right + 1, bottom + 1);
        }

        /// Hasil akhir hitam putih, sama persis dengan yang dikirim ke printer.
        int[] Compose(Bitmap source, bool withMark = true)
        {
            int w = Dots.Width, h = Dots.Height;
            var area = new Rectangle(0, 0, source.Width, source.Height);
            if (cropMode == 1) area = Content(source);
            if (cropMode == 2)
                area = new Rectangle((int)(cropBox.X * source.Width), (int)(cropBox.Y * source.Height),
                    Math.Max(1, (int)(cropBox.Width * source.Width)), Math.Max(1, (int)(cropBox.Height * source.Height)));
            using var canvas = new Bitmap(w, h, PixelFormat.Format32bppArgb);
            using (var g = Graphics.FromImage(canvas))
            {
                g.Clear(Color.White);
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                float f = Math.Min(w / (float)area.Width, h / (float)area.Height);
                var target = new Rectangle((int)((w - area.Width * f) / 2), 0, (int)(area.Width * f), (int)(area.Height * f));
                g.DrawImage(source, target, area, GraphicsUnit.Pixel);
            }
            var px = Pixels(canvas);
            Shade.Apply(px, w, h, settings.Shade, settings.ShadeLevel);
            for (int n = 0; n < px.Length; n++)
            {
                int c = px[n];
                int lum = ((c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114) / 1000;
                px[n] = lum < settings.Threshold ? unchecked((int)0xFF000000) : -1;
            }
            if (withMark) DrawMark(px, w, h);
            return px;
        }

        Rectangle MarkArea()
        {
            var m = settings.Mark;
            return new Rectangle(m.X, m.Y, Math.Max(1, m.Width), Math.Max(1, m.Width * markImage.Height / markImage.Width));
        }

        void DrawMark(int[] px, int w, int h)
        {
            if (settings.Mark == null || markImage == null) return;
            var r = MarkArea();
            using var scaled = new Bitmap(markImage, r.Width, r.Height);
            var logo = Pixels(scaled);
            for (int y = 0; y < r.Height; y++)
                for (int x = 0; x < r.Width; x++)
                {
                    int tx = r.X + x, ty = r.Y + y, c = logo[y * r.Width + x];
                    if (tx < 0 || ty < 0 || tx >= w || ty >= h || (c >> 24 & 255) <= 127) continue;
                    int lum = ((c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114) / 1000;
                    if (lum < 200 && Bayer[(y & 3) * 4 + (x & 3)] < settings.Opacity) px[ty * w + tx] = unchecked((int)0xFF000000);
                }
        }

        void Redraw()
        {
            if (loading) return;
            view?.Dispose();
            view = null;
            cache?.Dispose();
            cache = null;
            if (raw != null) view = Selecting ? new Bitmap(raw) : FromPixels(Compose(raw, false), Dots.Width, Dots.Height);
            pageLabel.Text = raw == null ? "-" : (page + 1) + " / " + pages;
            preview.Invalidate();
        }

        bool Selecting => cropMode == 2 && cropBox.Width >= 1 && cropBox.Height >= 1;

        /// Letak gambar pratinjau di dalam kotak, dengan sedikit tepi abu-abu.
        RectangleF Shown()
        {
            float f = Math.Max(0.01f, Math.Min((preview.Width - 20) / (float)view.Width, (preview.Height - 20) / (float)view.Height));
            return new RectangleF((int)((preview.Width - view.Width * f) / 2), (int)((preview.Height - view.Height * f) / 2),
                (int)(view.Width * f), (int)(view.Height * f));
        }

        Point ToDots(Point p)
        {
            var r = Shown();
            return new Point((int)((p.X - r.X) * view.Width / r.Width), (int)((p.Y - r.Y) * view.Height / r.Height));
        }

        bool HasMark => !Selecting && settings.Mark != null && markImage != null;

        RectangleF MarkOnScreen()
        {
            var r = Shown();
            var m = MarkArea();
            float f = r.Width / view.Width;
            return new RectangleF(r.X + m.X * f, r.Y + m.Y * f, m.Width * f, m.Height * f);
        }

        /// Sudut kotak: 0 kiri atas, 1 kanan atas, 2 kiri bawah, 3 kanan bawah; -1 bila tidak kena.
        int Corner(Point p)
        {
            if (!HasMark || !selected) return -1;
            var r = MarkOnScreen();
            for (int n = 0; n < 4; n++)
                if (Math.Abs(p.X - (n % 2 == 0 ? r.Left : r.Right)) <= 12 && Math.Abs(p.Y - (n < 2 ? r.Top : r.Bottom)) <= 12)
                    return n;
            return -1;
        }

        void PreviewDown(object sender, MouseEventArgs e)
        {
            if (view == null || busy || e.Button != MouseButtons.Left) return;
            dragStart = e.Location;
            if (Selecting) { dragging = true; selection = Rectangle.Empty; return; }
            int corner = Corner(e.Location);
            if (corner >= 0)
            {
                var m = MarkArea();
                anchorLeft = corner % 2 == 1; // sudut seberang tidak bergerak
                anchorTop = corner >= 2;
                anchor = new Point(anchorLeft ? m.Left : m.Right, anchorTop ? m.Top : m.Bottom);
                resizing = dragging = true;
            }
            else
            {
                var p = ToDots(e.Location);
                selected = HasMark && MarkArea().Contains(p);
                if (selected)
                {
                    markOffset = new Point(p.X - settings.Mark.X, p.Y - settings.Mark.Y);
                    dragging = true;
                }
            }
            preview.Invalidate();
        }

        void PreviewMove(object sender, MouseEventArgs e)
        {
            if (view == null) return;
            if (!dragging)
            {
                int corner = Corner(e.Location);
                preview.Cursor = corner == 0 || corner == 3 ? Cursors.SizeNWSE : corner > 0 ? Cursors.SizeNESW
                    : HasMark && MarkOnScreen().Contains(e.Location) ? Cursors.SizeAll
                    : Selecting ? Cursors.Cross : Cursors.Default;
                return;
            }
            if (Selecting)
                selection = Rectangle.FromLTRB(Math.Min(dragStart.X, e.X), Math.Min(dragStart.Y, e.Y), Math.Max(dragStart.X, e.X), Math.Max(dragStart.Y, e.Y));
            else if (resizing)
            {
                var p = ToDots(e.Location);
                float ratio = markImage.Width / (float)markImage.Height;
                int w = Clamp((int)Math.Max(Math.Abs(p.X - anchor.X), Math.Abs(p.Y - anchor.Y) * ratio), 24, Dots.Width);
                int h = Math.Max(1, w * markImage.Height / markImage.Width);
                settings.Mark.Width = w;
                settings.Mark.X = anchorLeft ? anchor.X : anchor.X - w;
                settings.Mark.Y = anchorTop ? anchor.Y : anchor.Y - h;
            }
            else
            {
                var p = ToDots(e.Location);
                settings.Mark.X = p.X - markOffset.X;
                settings.Mark.Y = p.Y - markOffset.Y;
            }
            preview.Invalidate(); // hanya lapisan tanda air yang digambar ulang
            preview.Update();
        }

        void PreviewUp(object sender, MouseEventArgs e)
        {
            if (!dragging) return;
            bool selectingArea = Selecting;
            dragging = resizing = false;
            if (!selectingArea)
            {
                if (settings.Mark != null) settings.Places[PlaceKey] = Copy(settings.Mark);
                Store();
                return;
            }
            var shown = Shown();
            var r = RectangleF.Intersect(selection, shown);
            selection = Rectangle.Empty;
            if (r.Width < 20 || r.Height < 20) { preview.Invalidate(); return; }
            cropBox = new RectangleF((r.X - shown.X) / shown.Width, (r.Y - shown.Y) / shown.Height,
                Math.Min(0.999f, r.Width / shown.Width), Math.Min(0.999f, r.Height / shown.Height));
            StoreCrop();
            Redraw();
        }

        /// Tanda air berbintik seperti hasil cetak; dibuat ulang hanya bila ukuran atau opasitas berubah.
        Bitmap Dithered(Size s)
        {
            string key = settings.Mark.File + "|" + s.Width + "x" + s.Height + "|" + settings.Opacity;
            if (key == ditherKey && dithered != null) return dithered;
            using var scaled = new Bitmap(markImage, s.Width, s.Height);
            var px = Pixels(scaled);
            for (int n = 0; n < px.Length; n++)
            {
                int c = px[n], x = n % s.Width, y = n / s.Width;
                int lum = ((c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114) / 1000;
                px[n] = (c >> 24 & 255) > 127 && lum < 200 && Bayer[(y & 3) * 4 + (x & 3)] < settings.Opacity
                    ? unchecked((int)0xFF000000) : 0;
            }
            dithered?.Dispose();
            ditherKey = key;
            return dithered = FromPixels(px, s.Width, s.Height);
        }

        void PreviewPaint(object sender, PaintEventArgs e)
        {
            if (view == null) return;
            var g = e.Graphics;
            var r = Shown();
            if (cache == null || cache.Width != (int)r.Width || cache.Height != (int)r.Height)
            {
                cache?.Dispose();
                cache = new Bitmap(Math.Max(1, (int)r.Width), Math.Max(1, (int)r.Height), PixelFormat.Format32bppPArgb);
                using var c = Graphics.FromImage(cache);
                c.InterpolationMode = InterpolationMode.HighQualityBilinear;
                c.DrawImage(view, 0, 0, cache.Width, cache.Height);
            }
            g.DrawImageUnscaled(cache, (int)r.X, (int)r.Y);
            if (HasMark)
            {
                var box = MarkOnScreen();
                g.InterpolationMode = InterpolationMode.Bilinear;
                g.SetClip(r);
                g.DrawImage(Dithered(MarkArea().Size), box);
                g.ResetClip();
                if (selected)
                {
                    using var pen = new Pen(Color.Blue, 1.5f) { DashStyle = DashStyle.Dash };
                    g.DrawRectangle(pen, box.X, box.Y, box.Width, box.Height);
                    for (int n = 0; n < 4; n++)
                        g.FillRectangle(Brushes.Blue, (n % 2 == 0 ? box.Left : box.Right) - 5, (n < 2 ? box.Top : box.Bottom) - 5, 10, 10);
                }
            }
            if (selection.Width > 0) using (var pen = new Pen(Accent, 3)) g.DrawRectangle(pen, selection);
        }

        // ---------- tanda air ----------

        void ListMarks()
        {
            bool was = loading;
            loading = true;
            marks.Items.Clear();
            marks.Items.Add("(tanpa tanda air)");
            foreach (var f in Directory.GetFiles(Library, "*.png").OrderBy(f => f)) marks.Items.Add(Path.GetFileName(f));
            int n = settings.Mark == null ? -1 : marks.Items.IndexOf(settings.Mark.File);
            marks.SelectedIndex = Math.Max(0, n);
            loading = was;
            LoadMark(n > 0 ? settings.Mark.File : null);
            if (n <= 0) settings.Mark = null;
        }

        void LoadMark(string file)
        {
            markImage?.Dispose();
            markImage = null;
            if (file == null) return;
            using var source = new Bitmap(Path.Combine(Library, file));
            markImage = new Bitmap(source);
        }

        /// Memakai letak yang pernah diatur untuk kertas ini, atau menjaga tanda air tetap di dalam kertas.
        void FitMark()
        {
            if (settings.Mark == null || markImage == null) return;
            if (settings.Places.TryGetValue(PlaceKey, out var saved)) { settings.Mark = Copy(saved); return; }
            var m = settings.Mark;
            m.Width = Math.Min(m.Width, Dots.Width);
            m.X = Clamp(m.X, 0, Dots.Width - m.Width);
            m.Y = Clamp(m.Y, 0, Math.Max(0, Dots.Height - m.Width * markImage.Height / markImage.Width));
        }

        void UseMark()
        {
            if (marks.SelectedIndex <= 0) { settings.Mark = null; LoadMark(null); selected = false; }
            else
            {
                LoadMark(marks.Text);
                int w = Dots.Width * 7 / 10;
                settings.Mark = new Mark { File = marks.Text, Width = w, X = (Dots.Width - w) / 2, Y = Math.Max(0, Dots.Height - w * markImage.Height / markImage.Width - 16) };
                FitMark();
                selected = true;
            }
            Store();
            Redraw();
        }

        void AddMark()
        {
            using var d = new OpenFileDialog { Filter = "Gambar|*.png;*.jpg;*.jpeg;*.bmp" };
            if (d.ShowDialog(this) != DialogResult.OK) return;
            try
            {
                string name = Path.GetFileNameWithoutExtension(d.FileName) + ".png";
                using (var source = new Bitmap(d.FileName)) source.Save(Path.Combine(Library, name), ImageFormat.Png);
                settings.Mark = null;
                ListMarks();
                marks.SelectedIndex = marks.Items.IndexOf(name);
            }
            catch (Exception e) { MessageBox.Show(this, "Gambar gagal disimpan: " + e.Message); }
        }

        void DeleteMark()
        {
            if (marks.SelectedIndex <= 0) return;
            if (MessageBox.Show(this, "Hapus " + marks.Text + "?", "LabelQu", MessageBoxButtons.YesNo) != DialogResult.Yes) return;
            string file = marks.Text;
            LoadMark(null);
            System.IO.File.Delete(Path.Combine(Library, file));
            settings.Mark = null;
            ListMarks();
            Store();
            Redraw();
        }

        /// Uji mandiri: pasang tanda air lalu tarik sudut kanan bawahnya dengan tetikus tiruan.
        public void DemoMark(string png)
        {
            System.IO.File.Copy(png, Path.Combine(Library, "uji.png"), true);
            settings.Mark = null;
            ListMarks();
            marks.SelectedIndex = marks.Items.IndexOf("uji.png");
            int before = settings.Mark.Width;
            var box = MarkOnScreen();
            var corner = new Point((int)box.Right, (int)box.Bottom);
            PreviewDown(preview, new MouseEventArgs(MouseButtons.Left, 1, corner.X, corner.Y, 0));
            PreviewMove(preview, new MouseEventArgs(MouseButtons.Left, 0, corner.X - 60, corner.Y - 30, 0));
            PreviewUp(preview, new MouseEventArgs(MouseButtons.Left, 1, corner.X - 60, corner.Y - 30, 0));
            if (settings.Mark.Width >= before) throw new Exception("Tarik sudut tidak mengubah ukuran");
        }

        // ---------- cetak ----------

        void TestPrint()
        {
            if (busy) return;
            if (PrinterName.Length == 0) { MessageBox.Show(this, "Belum ada printer terpasang di Windows."); return; }
            using var b = new Bitmap(400, 240);
            using (var g = Graphics.FromImage(b))
            {
                g.Clear(Color.White);
                using var font = new Font("Segoe UI", 36, GraphicsUnit.Pixel);
                g.DrawString("LabelQu " + LanguageName, font, Brushes.Black, 24, 40);
                g.FillRectangle(Brushes.Black, 24, 130, 352, 60);
            }
            try
            {
                using var raw_ = new RawPrinter(PrinterName);
                var test = Pixels(b);
                if (settings.Direction == 1) Array.Reverse(test);
                raw_.Write(Tspl.Job(language.SelectedIndex, test, 400, 240, 50, 30, settings.Paper, 1));
                status.Text = "Tes terkirim.";
            }
            catch (IOException e) { MessageBox.Show(this, e.Message); }
        }

        async Task PrintAll()
        {
            if (busy) return;
            if (raw == null) { MessageBox.Show(this, "Buka PDF atau gambar dulu."); return; }
            if (PrinterName.Length == 0) { MessageBox.Show(this, "Belum ada printer terpasang di Windows."); return; }
            int[] chosen;
            try { chosen = Pages.Parse(range.Text, pages); }
            catch (FormatException) { MessageBox.Show(this, "Isi halaman antara 1 dan " + pages + "."); return; }
            busy = true;
            print.Enabled = false;
            foreach (Control c in Controls) c.Enabled = false; // pengaturan tidak boleh berubah saat mencetak
            try
            {
                using var target = new RawPrinter(PrinterName);
                for (int n = 0; n < chosen.Length; n++)
                {
                    Text = "LabelQu - mengirim halaman " + (n + 1) + " dari " + chosen.Length;
                    var source = await Page(chosen[n]);
                    var px = Compose(source);
                    if (settings.Landscape) px = Clockwise(px, Dots.Width, Dots.Height); // sesuaikan dengan kertas di printer
                    if (settings.Direction == 1) Array.Reverse(px); // arah 2: putar 180 derajat
                    var data = Tspl.Job(language.SelectedIndex, px, settings.WidthMm * 8, settings.HeightMm * 8,
                        settings.WidthMm, settings.HeightMm, settings.Paper, (int)copies.Value);
                    await Task.Run(() => target.Write(data));
                }
                status.Text = chosen.Length + " halaman terkirim.";
            }
            catch (Exception e) { MessageBox.Show(this, "Gagal mencetak: " + e.Message); }
            finally
            {
                busy = false;
                print.Enabled = true;
                foreach (Control c in Controls) c.Enabled = true;
                Text = "LabelQu";
            }
        }
    }
}
