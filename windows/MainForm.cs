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
        int pages, page, rotation, cropMode;
        RectangleF cropBox = new(0, 0, 1, 1);
        bool busy, loading = true;

        // pratinjau
        readonly PictureBox preview = new() { Dock = DockStyle.Fill, BackColor = Color.FromArgb(230, 232, 232) };
        Point dragStart;
        Rectangle selection;
        bool dragging;
        Point markOffset;

        readonly ComboBox printer = Choice(), language = Choice("TSPL", "ZPL", "EPL"), size = Choice("100x120", "100x100", "100x150", "78x100", "Lain"),
            paper = Choice("Gap", "Black mark", "Kontinu"), crop = Choice("Tidak", "Otomatis", "Manual (seret di pratinjau)"),
            turn = Choice("0°", "90°", "180°", "270°"), shade = Choice("Tebal", "Bayangan", "Hilang"), marks = Choice();
        readonly NumericUpDown widthBox = Number(10, 104), heightBox = Number(10, 300), copies = Number(1, 999);
        readonly TrackBar clarity = Slider(1, 254), opacity = Slider(1, 16), markSize = Slider(10, 100), shadeLevel = Slider(1, 12);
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
            Add(Command("Buka PDF / gambar...", async (_, _) => await Browse(), 300), fileName,
                Caption("Printer"), printer, Caption("Bahasa printer"), language, Command("Cetak tes", (_, _) => TestPrint(), 300),
                Caption("Ukuran kertas (mm): pilihan, lebar, tinggi"), size, Row(widthBox, heightBox),
                Caption("Jenis kertas"), paper, Caption("Potong"), crop, Caption("Memutar"), turn,
                Caption("Kejelasan"), clarity, Caption("Tulisan abu-abu (mis. COD)"), shade, Caption("Kejelasan bayangan"), shadeLevel,
                Caption("Tanda Air Saya (seret di pratinjau untuk memindah)"), marks,
                Row(Command("+ Gambar baru...", (_, _) => AddMark()), Command("Hapus tersimpan", (_, _) => DeleteMark())),
                Caption("Ukuran tanda air"), markSize, Caption("Opasitas tanda air"), opacity);
            bottom.Controls.AddRange(new Control[] {
                Row(Command("‹", (_, _) => Turn(-1), 60), pageLabel, Command("›", (_, _) => Turn(1), 60)),
                Caption("Halaman (mis. 1-5,8; kosong = semua)"), range,
                Row(Caption("Salinan"), copies), print, status });

            foreach (string p in PrinterSettings.InstalledPrinters) printer.Items.Add(p);
            if (printer.Items.Contains(settings.Printer)) printer.SelectedItem = settings.Printer;
            else if (printer.Items.Count > 0) printer.SelectedIndex = 0;
            ShowLanguage();
            widthBox.Value = Clamp(settings.WidthMm, 10, 104);
            heightBox.Value = Clamp(settings.HeightMm, 10, 300);
            ShowSize();
            paper.SelectedIndex = Clamp(settings.Paper, 0, 2);
            crop.SelectedIndex = 0;
            turn.SelectedIndex = 0;
            clarity.Value = Clamp(settings.Threshold, 1, 254);
            shade.SelectedIndex = Clamp(settings.Shade, 0, 2);
            shadeLevel.Value = Clamp(settings.ShadeLevel, 1, 12);
            opacity.Value = Clamp(settings.Opacity, 1, 16);
            markSize.Value = settings.Mark == null ? 70 : Clamp(settings.Mark.Width * 100 / Dots.Width, 10, 100);
            ListMarks();
            loading = false;

            printer.SelectedIndexChanged += (_, _) => { if (loading) return; settings.Printer = printer.Text; ShowLanguage(); Store(); };
            language.SelectedIndexChanged += (_, _) => { if (loading) return; settings.Languages[printer.Text] = language.SelectedIndex; Store(); };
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
            crop.SelectedIndexChanged += (_, _) => { if (loading) return; cropMode = crop.SelectedIndex; if (cropMode == 2) cropBox = new RectangleF(0, 0, 1, 1); Redraw(); };
            turn.SelectedIndexChanged += (_, _) =>
            {
                if (loading) return;
                rotation = turn.SelectedIndex * 90;
                if (cropMode == 2) crop.SelectedIndex = 0;
                Redraw();
            };
            marks.SelectedIndexChanged += (_, _) => { if (!loading) UseMark(); };
            markSize.ValueChanged += (_, _) => Changed(() => { if (settings.Mark != null) settings.Mark.Width = Dots.Width * markSize.Value / 100; });
            print.Click += async (_, _) => await PrintAll();
            DragEnter += (_, e) => { if (e.Data.GetDataPresent(DataFormats.FileDrop)) e.Effect = DragDropEffects.Copy; };
            DragDrop += async (_, e) => { var f = (string[])e.Data.GetData(DataFormats.FileDrop); if (f.Length > 0) await Open(f[0]); };
            preview.MouseDown += PreviewDown;
            preview.MouseMove += PreviewMove;
            preview.MouseUp += PreviewUp;
            preview.Paint += PreviewPaint;
            preview.Resize += (_, _) => preview.Invalidate();
            FormClosing += (_, _) => Store();
        }

        // ---------- pengaturan ----------

        Size Dots => new(settings.WidthMm * 8, settings.HeightMm * 8);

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

        void ShowLanguage() => language.SelectedIndex = settings.Languages.TryGetValue(printer.Text, out int n) ? Clamp(n, 0, 2) : 0;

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
            Store();
            Redraw();
        }

        // ---------- berkas ----------

        async Task Browse()
        {
            using var d = new OpenFileDialog { Filter = "PDF dan gambar|*.pdf;*.png;*.jpg;*.jpeg;*.bmp" };
            if (d.ShowDialog(this) == DialogResult.OK) await Open(d.FileName);
        }

        public async Task Open(string path)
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
                crop.SelectedIndex = 0;
                turn.SelectedIndex = 0;
                raw = await Page(0);
                fileName.Text = Path.GetFileName(path) + " (" + pages + " halaman)";
                Redraw();
            }
            catch (Exception e) { MessageBox.Show(this, "Gagal membuka berkas: " + e.Message); }
        }

        async Task<Bitmap> Page(int index)
        {
            if (pdf == null) return image;
            using var p = pdf.GetPage((uint)index);
            double f = 1920 / Math.Max(p.Size.Width, p.Size.Height);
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

        Bitmap Rotated(Bitmap source)
        {
            var b = new Bitmap(source);
            if (rotation == 90) b.RotateFlip(RotateFlipType.Rotate90FlipNone);
            if (rotation == 180) b.RotateFlip(RotateFlipType.Rotate180FlipNone);
            if (rotation == 270) b.RotateFlip(RotateFlipType.Rotate270FlipNone);
            return b;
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
            var b = new Bitmap(w, h, PixelFormat.Format32bppArgb);
            var data = b.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.WriteOnly, PixelFormat.Format32bppArgb);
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
        int[] Compose(Bitmap source)
        {
            int w = Dots.Width, h = Dots.Height;
            using var turned = Rotated(source);
            var area = new Rectangle(0, 0, turned.Width, turned.Height);
            if (cropMode == 1) area = Content(turned);
            if (cropMode == 2)
                area = new Rectangle((int)(cropBox.X * turned.Width), (int)(cropBox.Y * turned.Height),
                    Math.Max(1, (int)(cropBox.Width * turned.Width)), Math.Max(1, (int)(cropBox.Height * turned.Height)));
            using var canvas = new Bitmap(w, h, PixelFormat.Format32bppArgb);
            using (var g = Graphics.FromImage(canvas))
            {
                g.Clear(Color.White);
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                float f = Math.Min(w / (float)area.Width, h / (float)area.Height);
                var target = new Rectangle((int)((w - area.Width * f) / 2), 0, (int)(area.Width * f), (int)(area.Height * f));
                g.DrawImage(turned, target, area, GraphicsUnit.Pixel);
            }
            var px = Pixels(canvas);
            Shade.Apply(px, w, h, settings.Shade, settings.ShadeLevel);
            for (int n = 0; n < px.Length; n++)
            {
                int c = px[n];
                int lum = ((c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114) / 1000;
                px[n] = lum < settings.Threshold ? unchecked((int)0xFF000000) : -1;
            }
            DrawMark(px, w, h);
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
            var old = preview.Image;
            if (raw == null) preview.Image = null;
            else if (cropMode == 2 && cropBox.Width >= 1 && cropBox.Height >= 1) preview.Image = Rotated(raw); // pilih area
            else preview.Image = FromPixels(Compose(raw), Dots.Width, Dots.Height);
            old?.Dispose();
            preview.SizeMode = PictureBoxSizeMode.Zoom;
            pageLabel.Text = raw == null ? "-" : (page + 1) + " / " + pages;
        }

        bool Selecting => cropMode == 2 && cropBox.Width >= 1 && cropBox.Height >= 1;

        /// Letak gambar pratinjau di dalam kotak (mode Zoom).
        RectangleF Shown()
        {
            var i = preview.Image;
            float f = Math.Min(preview.Width / (float)i.Width, preview.Height / (float)i.Height);
            return new RectangleF((preview.Width - i.Width * f) / 2, (preview.Height - i.Height * f) / 2, i.Width * f, i.Height * f);
        }

        Point ToDots(Point p)
        {
            var r = Shown();
            return new Point((int)((p.X - r.X) * preview.Image.Width / r.Width), (int)((p.Y - r.Y) * preview.Image.Height / r.Height));
        }

        void PreviewDown(object sender, MouseEventArgs e)
        {
            if (preview.Image == null || busy) return;
            dragStart = e.Location;
            if (Selecting) { dragging = true; selection = Rectangle.Empty; }
            else if (settings.Mark != null && markImage != null && MarkArea().Contains(ToDots(e.Location)))
            {
                var p = ToDots(e.Location);
                markOffset = new Point(p.X - settings.Mark.X, p.Y - settings.Mark.Y);
                dragging = true;
            }
        }

        void PreviewMove(object sender, MouseEventArgs e)
        {
            if (!dragging) return;
            if (Selecting)
            {
                selection = Rectangle.FromLTRB(Math.Min(dragStart.X, e.X), Math.Min(dragStart.Y, e.Y), Math.Max(dragStart.X, e.X), Math.Max(dragStart.Y, e.Y));
                preview.Invalidate();
            }
            else
            {
                var p = ToDots(e.Location);
                settings.Mark.X = p.X - markOffset.X;
                settings.Mark.Y = p.Y - markOffset.Y;
                Redraw();
            }
        }

        void PreviewUp(object sender, MouseEventArgs e)
        {
            if (!dragging) return;
            dragging = false;
            if (!Selecting) { Store(); return; }
            var shown = Shown();
            var r = RectangleF.Intersect(selection, shown);
            selection = Rectangle.Empty;
            if (r.Width < 20 || r.Height < 20) { preview.Invalidate(); return; }
            cropBox = new RectangleF((r.X - shown.X) / shown.Width, (r.Y - shown.Y) / shown.Height,
                Math.Min(0.999f, r.Width / shown.Width), Math.Min(0.999f, r.Height / shown.Height));
            Redraw();
        }

        void PreviewPaint(object sender, PaintEventArgs e)
        {
            if (selection.Width > 0) using (var pen = new Pen(Accent, 3)) e.Graphics.DrawRectangle(pen, selection);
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

        void UseMark()
        {
            if (marks.SelectedIndex <= 0) { settings.Mark = null; LoadMark(null); }
            else
            {
                LoadMark(marks.Text);
                int w = Dots.Width * markSize.Value / 100;
                settings.Mark = new Mark { File = marks.Text, Width = w, X = (Dots.Width - w) / 2, Y = Math.Max(0, Dots.Height - w * markImage.Height / markImage.Width - 16) };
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

        // ---------- cetak ----------

        void TestPrint()
        {
            if (busy) return;
            if (printer.Text.Length == 0) { MessageBox.Show(this, "Belum ada printer terpasang di Windows."); return; }
            using var b = new Bitmap(400, 240);
            using (var g = Graphics.FromImage(b))
            {
                g.Clear(Color.White);
                using var font = new Font("Segoe UI", 36, GraphicsUnit.Pixel);
                g.DrawString("LabelQu " + language.Text, font, Brushes.Black, 24, 40);
                g.FillRectangle(Brushes.Black, 24, 130, 352, 60);
            }
            try
            {
                using var raw_ = new RawPrinter(printer.Text);
                raw_.Write(Tspl.Job(language.SelectedIndex, Pixels(b), 400, 240, 50, 30, settings.Paper, 1));
                status.Text = "Tes terkirim.";
            }
            catch (IOException e) { MessageBox.Show(this, e.Message); }
        }

        async Task PrintAll()
        {
            if (busy) return;
            if (raw == null) { MessageBox.Show(this, "Buka PDF atau gambar dulu."); return; }
            if (printer.Text.Length == 0) { MessageBox.Show(this, "Belum ada printer terpasang di Windows."); return; }
            int[] chosen;
            try { chosen = Pages.Parse(range.Text, pages); }
            catch (FormatException) { MessageBox.Show(this, "Isi halaman antara 1 dan " + pages + "."); return; }
            busy = true;
            print.Enabled = false;
            foreach (Control c in Controls) c.Enabled = false; // pengaturan tidak boleh berubah saat mencetak
            try
            {
                using var target = new RawPrinter(printer.Text);
                for (int n = 0; n < chosen.Length; n++)
                {
                    Text = "LabelQu - mengirim halaman " + (n + 1) + " dari " + chosen.Length;
                    var source = await Page(chosen[n]);
                    var data = Tspl.Job(language.SelectedIndex, Compose(source), Dots.Width, Dots.Height,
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
