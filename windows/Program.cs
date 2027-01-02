using System;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LabelQu
{
    static class Program
    {
        [STAThread]
        static int Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            if (args.Length == 2 && args[0] == "--selftest") return SelfTest(args[1]);
            bool hidden = args.Length == 1 && args[0] == "--tray";
            string file = args.Length == 1 && !hidden ? Path.GetFullPath(args[0]) : null;
            string handoff = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "LabelQu", "buka.txt");
            using var single = new Mutex(true, "LabelQu.Tunggal", out bool first);
            using var signal = new EventWaitHandle(false, EventResetMode.AutoReset, "LabelQu.Tampilkan");
            if (!first) // sudah berjalan (mungkin tersembunyi): tampilkan yang itu
            {
                if (file != null) File.WriteAllText(handoff, file);
                if (!hidden) signal.Set();
                return 0;
            }
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Application.ThreadException += (_, e) => Report(e.Exception);
            try
            {
                var form = new MainForm();
                if (hidden) { form.WindowState = FormWindowState.Minimized; form.ShowInTaskbar = false; }
                form.Shown += async (_, _) =>
                {
                    if (hidden) form.Hide();
                    var watch = new System.Windows.Forms.Timer { Interval = 300 };
                    watch.Tick += async (_, _) =>
                    {
                        if (!signal.WaitOne(0)) return;
                        form.Restore();
                        if (!File.Exists(handoff)) return;
                        string next = File.ReadAllText(handoff);
                        File.Delete(handoff);
                        await form.Open(next);
                    };
                    watch.Start();
                    if (file != null) await form.Open(file);
                };
                Application.Run(form);
                return 0;
            }
            catch (Exception e)
            {
                Report(e);
                return 1;
            }
        }

        /// Menampilkan galat dan menyimpannya di Desktop agar bisa dikirim.
        static void Report(Exception e)
        {
            string path = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "LabelQu-galat.txt");
            try { File.WriteAllText(path, e.ToString()); }
            catch (IOException) { path = "(tidak bisa disimpan)"; }
            catch (UnauthorizedAccessException) { path = "(tidak bisa disimpan)"; }
            MessageBox.Show(e.Message + "\n\nRincian: " + path, "LabelQu gagal");
        }

        static void Check(bool ok, string what)
        {
            if (!ok) throw new Exception("Uji gagal: " + what);
        }

        /// Dipakai saat build: menguji encoder, membuka PDF contoh, dan memotret tampilan.
        static int SelfTest(string folder)
        {
            try
            {
                var px = Enumerable.Repeat(-1, 8).ToArray();
                px[0] = unchecked((int)0xFF000000);
                string Latin(byte[] b) => Encoding.GetEncoding(28591).GetString(b);
                Check(Latin(Tspl.Job(1, px, 8, 1, 50, 30, 0, 2)).Contains("^GFA,1,1,1,8,^FS\r\n^PQ2^XZ"), "ZPL");
                Check(Latin(Tspl.Job(0, px, 8, 1, 50, 30, 0, 1)).Contains("BITMAP 0,0,1,1,0,\u007f\r\nPRINT 1,1"), "TSPL");
                Check(Latin(Tspl.Job(2, px, 8, 1, 50, 30, 0, 1)).Contains("GW0,0,1,1,\u007f\nP1"), "EPL");
                Check(MainForm.Clockwise(new[] { 1, 2, 3, 4, 5, 6 }, 3, 2).SequenceEqual(new[] { 4, 1, 5, 2, 6, 3 }), "putar");
                Check(Pages.Parse("2-4,7", 9).SequenceEqual(new[] { 1, 2, 3, 6 }), "halaman");

                string pdf = Path.Combine(folder, "contoh.pdf");
                File.WriteAllBytes(pdf, SamplePdf());
                var form = new MainForm();
                Exception failure = null;
                form.Shown += async (_, _) =>
                {
                    try
                    {
                        await form.Open(pdf);
                        await Task.Delay(1000);
                        using var shot = new Bitmap(form.Width, form.Height);
                        form.DrawToBitmap(shot, new Rectangle(0, 0, form.Width, form.Height));
                        string png = Path.Combine(folder, "tanda.png");
                        using (var mark = new Bitmap(400, 120))
                        {
                            using (var g = Graphics.FromImage(mark))
                            using (var font = new Font("Segoe UI", 56, FontStyle.Bold, GraphicsUnit.Pixel))
                            {
                                g.Clear(Color.Transparent);
                                g.DrawString("WATERMARK", font, Brushes.Black, 4, 20);
                            }
                            mark.Save(png);
                        }
                        form.DemoMark(png);
                        await Task.Delay(300);
                        using var second = new Bitmap(form.Width, form.Height);
                        form.DrawToBitmap(second, new Rectangle(0, 0, form.Width, form.Height));
                        second.Save(Path.Combine(folder, "tampilan.png"));
                        var window = form.SettingsWindow();
                        window.Show(form);
                        await Task.Delay(300);
                        using var third = new Bitmap(window.Width, window.Height);
                        window.DrawToBitmap(third, new Rectangle(0, 0, window.Width, window.Height));
                        third.Save(Path.Combine(folder, "setting.png"));
                        window.Close();
                        if (!Bridge.Install()) throw new Exception("Printer LabelQu gagal dipasang");
                        form.AcceptBrowser();
                        using (var doc = new System.Drawing.Printing.PrintDocument())
                        using (var font = new Font("Segoe UI", 20))
                        {
                            doc.PrinterSettings.PrinterName = Bridge.PrinterName;
                            doc.PrintController = new System.Drawing.Printing.StandardPrintController();
                            doc.PrintPage += (_, page) =>
                            {
                                page.Graphics.DrawRectangle(Pens.Black, 60, 60, 300, 360);
                                page.Graphics.DrawString("RESI DARI BROWSER", font, Brushes.Black, 70, 80);
                            };
                            doc.Print();
                        }
                        for (int n = 0; n < 60 && !(form.CurrentFile ?? "").Contains("resi-"); n++) await Task.Delay(500);
                        if (!(form.CurrentFile ?? "").Contains("resi-")) throw new Exception("Cetakan ke printer LabelQu tidak diterima");
                        await Task.Delay(1000);
                        using var fourth = new Bitmap(form.Width, form.Height);
                        form.DrawToBitmap(fourth, new Rectangle(0, 0, form.Width, form.Height));
                        fourth.Save(Path.Combine(folder, "browser.png"));
                    }
                    catch (Exception e) { failure = e; }
                    form.Dispose();
                    Application.ExitThread();
                };
                Application.Run(form);
                if (failure != null) throw failure;
                return 0;
            }
            catch (Exception e)
            {
                File.WriteAllText(Path.Combine(folder, "selftest.log"), e.ToString());
                return 1;
            }
        }

        static byte[] SamplePdf()
        {
            string draw = "0 g 20 300 200 100 re f BT /F1 28 Tf 20 250 Td (Contoh resi LabelQu) Tj ET";
            string[] objects = {
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 420] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
                "<< /Length " + draw.Length + " >>\nstream\n" + draw + "\nendstream",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>" };
            var s = new StringBuilder("%PDF-1.4\n");
            var offsets = new int[objects.Length];
            for (int n = 0; n < objects.Length; n++)
            {
                offsets[n] = s.Length;
                s.Append(n + 1).Append(" 0 obj\n").Append(objects[n]).Append("\nendobj\n");
            }
            int xref = s.Length;
            s.Append("xref\n0 " + (objects.Length + 1) + "\n0000000000 65535 f \n");
            foreach (int o in offsets) s.Append(o.ToString("D10") + " 00000 n \n");
            s.Append("trailer\n<< /Size " + (objects.Length + 1) + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF");
            return Encoding.ASCII.GetBytes(s.ToString());
        }
    }
}
