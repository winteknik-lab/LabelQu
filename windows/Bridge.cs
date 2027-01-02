using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using Microsoft.Win32;

namespace LabelQu
{
    /// Printer "LabelQu": apa pun yang dicetak ke sana (mis. dari Chrome) menjadi PDF yang langsung dibuka aplikasi.
    /// Memakai driver bawaan Microsoft Print To PDF dengan port berupa berkas, jadi tidak ada dialog simpan.
    static class Bridge
    {
        public const string PrinterName = "LabelQu";
        static string Folder => Path.Combine(Environment.GetEnvironmentVariable("PUBLIC") ?? @"C:\Users\Public", "LabelQu");
        public static string Inbox => Path.Combine(Folder, "masuk.pdf");

        /// Meminta izin administrator sekali. Mengembalikan false bila ditolak atau gagal.
        public static bool Install()
        {
            string script = "$ErrorActionPreference='Stop'\n"
                + "$dir='" + Folder.Replace("'", "''") + "'\n"
                + "$port=\"$dir\\masuk.pdf\"\n"
                + "New-Item -ItemType Directory -Force -Path $dir | Out-Null\n"
                + "if (-not (Get-PrinterPort -Name $port -ErrorAction SilentlyContinue)) { Add-PrinterPort -Name $port }\n"
                + "if (Get-Printer -Name 'LabelQu' -ErrorAction SilentlyContinue) { Set-Printer -Name 'LabelQu' -PortName $port }\n"
                + "else { Add-Printer -Name 'LabelQu' -DriverName 'Microsoft Print To PDF' -PortName $port }\n";
            var start = new ProcessStartInfo("powershell.exe",
                "-NoProfile -ExecutionPolicy Bypass -EncodedCommand " + Convert.ToBase64String(Encoding.Unicode.GetBytes(script)))
            { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden };
            try
            {
                using var p = Process.Start(start);
                p.WaitForExit();
                return p.ExitCode == 0;
            }
            catch (System.ComponentModel.Win32Exception) { return false; } // izin ditolak
        }

        /// Aplikasi ikut menyala (tersembunyi) saat Windows dinyalakan, agar siap menerima cetakan.
        public static void StartWithWindows(string exe)
        {
            using var run = Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run");
            run.SetValue("LabelQu", "\"" + exe + "\" --tray");
        }

        /// Bila ada cetakan yang sudah selesai ditulis, pindahkan ke folder pribadi dan kembalikan jalurnya.
        public static string Take(string home)
        {
            try
            {
                if (!File.Exists(Inbox)) return null;
                using (var s = new FileStream(Inbox, FileMode.Open, FileAccess.Read, FileShare.None))
                {
                    if (s.Length < 100) return null;
                    var tail = new byte[(int)Math.Min(64, s.Length)];
                    s.Seek(-tail.Length, SeekOrigin.End);
                    s.Read(tail, 0, tail.Length);
                    if (!Encoding.ASCII.GetString(tail).Contains("%%EOF")) return null; // masih ditulis
                }
                string dir = Path.Combine(home, "masuk");
                Directory.CreateDirectory(dir);
                foreach (var old in Directory.GetFiles(dir))
                    if (File.GetLastWriteTime(old) < DateTime.Now.AddDays(-1)) File.Delete(old); // data pembeli tidak disimpan lama
                string target = Path.Combine(dir, "resi-" + DateTime.Now.ToString("HHmmss-fff") + ".pdf");
                File.Move(Inbox, target);
                return target;
            }
            catch (IOException) { return null; } // dicoba lagi sedetik kemudian
            catch (UnauthorizedAccessException) { return null; }
        }
    }
}
