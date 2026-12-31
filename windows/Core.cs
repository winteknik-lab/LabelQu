using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace LabelQu
{
    /// Penyusun perintah printer; piksel ARGB, 1 piksel = 1 dot (203 dpi = 8 dot/mm).
    static class Tspl
    {
        const int Band = 64;

        static bool Dark(int c)
        {
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            return (r * 299 + g * 587 + b * 114) / 1000 < 128;
        }

        static byte[] Pack(int[] px, int w, int h)
        {
            int row = (w + 7) / 8;
            var bits = new byte[row * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    if (Dark(px[y * w + x])) bits[y * row + x / 8] |= (byte)(0x80 >> (x % 8));
            return bits;
        }

        static void Text(Stream s, string t)
        {
            var b = Encoding.ASCII.GetBytes(t);
            s.Write(b, 0, b.Length);
        }

        static bool Columns(byte[] bits, int row, int y, int rows, out int first, out int last)
        {
            first = row; last = -1;
            for (int r = y; r < y + rows; r++)
                for (int x = 0; x < row; x++)
                    if (bits[r * row + x] != 0) { first = Math.Min(first, x); last = Math.Max(last, x); }
            return last >= 0;
        }

        /// language: 0 = TSPL, 1 = ZPL, 2 = EPL. paper: 0 = gap, 1 = black mark, 2 = kontinu.
        public static byte[] Job(int language, int[] px, int w, int h, int widthMm, int heightMm, int paper, int copies)
        {
            var o = new MemoryStream();
            int row = (w + 7) / 8;
            var bits = Pack(px, w, h);
            if (language == 1)
            {
                Text(o, "^XA^PW" + w + "^LL" + h + "^LH0,0^MN" + (paper == 1 ? "M" : paper == 2 ? "N" : "Y"));
            }
            else if (language == 2)
            {
                Text(o, "\nN\nq" + w + "\n");
                Text(o, paper == 2 ? "Q" + h + ",0\n" : paper == 1 ? "Q" + h + ",B16\n" : "Q" + h + ",16\n");
            }
            else
            {
                Text(o, "SIZE " + widthMm + " mm," + heightMm + " mm\r\n");
                Text(o, paper == 1 ? "BLINE 2 mm,0 mm\r\n" : paper == 2 ? "GAP 0 mm,0 mm\r\n" : "GAP 2 mm,0 mm\r\n");
                Text(o, "DENSITY 8\r\nDIRECTION 1\r\nCLS\r\n");
            }
            for (int y = 0; y < h; y += Band)
            {
                int rows = Math.Min(Band, h - y);
                if (!Columns(bits, row, y, rows, out int first, out int last)) continue;
                if (language == 1)
                {
                    int total = rows * row;
                    Text(o, "^FO0," + y + "^GFA," + total + "," + total + "," + row + ",");
                    string previous = null;
                    for (int r = y; r < y + rows; r++)
                    {
                        string line = BitConverter.ToString(bits, r * row, row).Replace("-", "");
                        Text(o, line == previous ? ":" : Compress(line));
                        previous = line;
                    }
                    Text(o, "^FS\r\n");
                    continue;
                }
                int width = last - first + 1;
                Text(o, language == 2 ? "GW" + first * 8 + "," + y + "," + width + "," + rows + ","
                                      : "BITMAP " + first * 8 + "," + y + "," + width + "," + rows + ",0,");
                for (int r = y; r < y + rows; r++)
                    for (int x = first; x <= last; x++) o.WriteByte((byte)~bits[r * row + x]);
                Text(o, language == 2 ? "\n" : "\r\n");
            }
            Text(o, language == 1 ? "^PQ" + copies + "^XZ\r\n" : language == 2 ? "P" + copies + "\n" : "PRINT 1," + copies + "\r\n");
            return o.ToArray();
        }

        /// Kompresi ASCII bawaan ZPL.
        public static string Compress(string line)
        {
            int end = line.Length;
            string tail = "";
            char lastChar = line[end - 1];
            if (lastChar == '0' || lastChar == 'F')
            {
                while (end > 0 && line[end - 1] == lastChar) end--;
                tail = lastChar == '0' ? "," : "!";
            }
            var o = new StringBuilder();
            for (int i = 0; i < end;)
            {
                char c = line[i];
                int run = 1;
                while (i + run < end && line[i + run] == c) run++;
                i += run;
                if (run > 1)
                {
                    for (; run >= 400; run -= 400) o.Append('z');
                    if (run >= 20) o.Append((char)('g' + run / 20 - 1));
                    if (run % 20 > 0) o.Append((char)('G' + run % 20 - 1));
                }
                o.Append(c);
            }
            return o.Append(tail).ToString();
        }
    }

    /// Area abu-abu yang luas (mis. tulisan "COD"): 0 = tebal, 1 = bayangan, 2 = hilang.
    static class Shade
    {
        static readonly int[] Bayer = { 0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5 };

        public static void Apply(int[] px, int w, int h, int mode, int level)
        {
            if (mode == 0) return;
            var lum = new int[w * h];
            for (int n = 0; n < lum.Length; n++)
            {
                int c = px[n];
                lum[n] = (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000;
            }
            var near = new bool[w * h];
            for (int y = 1; y < h - 1; y++)
                for (int x = 1; x < w - 1; x++)
                {
                    int min = 255, max = 0;
                    for (int dy = -1; dy <= 1; dy++)
                        for (int dx = -1; dx <= 1; dx++)
                        {
                            int v = lum[(y + dy) * w + x + dx];
                            min = Math.Min(min, v);
                            max = Math.Max(max, v);
                        }
                    if (min < 70 || max >= 235 || max - min > 30) continue;
                    for (int ny = Math.Max(0, y - 3); ny <= Math.Min(h - 1, y + 3); ny++)
                        for (int nx = Math.Max(0, x - 3); nx <= Math.Min(w - 1, x + 3); nx++)
                            near[ny * w + nx] = true;
                }
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                {
                    int n = y * w + x;
                    if (!near[n] || lum[n] < 70) continue;
                    bool dot = mode == 1 && lum[n] < 235 && Bayer[(y & 3) * 4 + (x & 3)] < level;
                    px[n] = dot ? unchecked((int)0xFF000000) : -1;
                }
        }
    }

    static class Pages
    {
        public static int[] Parse(string text, int total)
        {
            var list = new List<int>();
            if (text.Trim().Length == 0)
            {
                for (int p = 0; p < total; p++) list.Add(p);
                return list.ToArray();
            }
            foreach (var part in text.Split(','))
            {
                var ends = part.Split('-');
                if (ends.Length > 2 || !int.TryParse(ends[0].Trim(), out int from)) throw new FormatException(part);
                int to = from;
                if (ends.Length == 2 && !int.TryParse(ends[1].Trim(), out to)) throw new FormatException(part);
                if (from < 1 || to < from || to > total) throw new FormatException(part);
                for (int p = from; p <= to; p++) list.Add(p - 1);
            }
            return list.ToArray();
        }
    }

    /// Mengirim data mentah ke antrean printer Windows, melewati pengolahan driver.
    sealed class RawPrinter : IDisposable
    {
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct DocInfo { public string Name; public string Output; public string DataType; }

        [DllImport("winspool.drv", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern bool OpenPrinter(string name, out IntPtr handle, IntPtr defaults);
        [DllImport("winspool.drv", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern int StartDocPrinter(IntPtr handle, int level, ref DocInfo info);
        [DllImport("winspool.drv", SetLastError = true)] static extern bool StartPagePrinter(IntPtr h);
        [DllImport("winspool.drv", SetLastError = true)] static extern bool WritePrinter(IntPtr h, byte[] data, int length, out int written);
        [DllImport("winspool.drv", SetLastError = true)] static extern bool EndPagePrinter(IntPtr h);
        [DllImport("winspool.drv", SetLastError = true)] static extern bool EndDocPrinter(IntPtr h);
        [DllImport("winspool.drv", SetLastError = true)] static extern bool ClosePrinter(IntPtr h);

        IntPtr handle;

        public RawPrinter(string name)
        {
            if (!OpenPrinter(name, out handle, IntPtr.Zero)) throw Fail("Printer tidak bisa dibuka");
            var info = new DocInfo { Name = "LabelQu", DataType = "RAW" };
            if (StartDocPrinter(handle, 1, ref info) == 0)
            {
                var error = Fail("Cetakan tidak bisa dimulai");
                ClosePrinter(handle);
                throw error;
            }
        }

        static IOException Fail(string what) =>
            new IOException(what + " (kode " + Marshal.GetLastWin32Error() + ")");

        public void Write(byte[] data)
        {
            if (!StartPagePrinter(handle) || !WritePrinter(handle, data, data.Length, out int n) || n != data.Length
                || !EndPagePrinter(handle))
                throw Fail("Pengiriman ke printer gagal");
        }

        public void Dispose()
        {
            EndDocPrinter(handle);
            ClosePrinter(handle);
        }
    }
}
