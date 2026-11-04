// Starts "Organizar PDFs" from one .exe file.
// The app folder is embedded as a zip. The first run of each build extracts it to %LOCALAPPDATA%\Organizar PDFs\<build id>.
// csc.exe of the .NET Framework only knows C# 5, so this file uses no newer syntax.

using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Windows.Forms;

static class Launcher {
	const string AppName = "Organizar PDFs";
	const string PartialMarker = ".partial-";

	[STAThread]
	static int Main(string[] args) {
		try {
			Assembly assembly = Assembly.GetExecutingAssembly();
			string buildId;
			using (StreamReader reader = new StreamReader(assembly.GetManifestResourceStream("build-id")))
				buildId = reader.ReadToEnd().Trim();

			string root = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), AppName);
			string appDir = Path.Combine(root, buildId);
			string appExe = Path.Combine(appDir, AppName + ".exe");

			if (!File.Exists(appExe)) {
				// Extract to a private folder, then rename it. A second launch never sees a half-extracted app.
				string partialDir = appDir + PartialMarker + Process.GetCurrentProcess().Id;
				using (ZipArchive archive = new ZipArchive(assembly.GetManifestResourceStream("app.zip")))
					archive.ExtractToDirectory(partialDir);
				try {
					Directory.Move(partialDir, appDir);
				} catch (IOException) {
					// Another launch finished first.
					Directory.Delete(partialDir, true);
				}
				DeleteOldBuilds(root, appDir);
			}

			ProcessStartInfo start = new ProcessStartInfo(appExe, string.Join(" ", args.Select(arg => "\"" + arg + "\"")));
			start.UseShellExecute = false;
			Process.Start(start);
			return 0;
		} catch (Exception e) {
			MessageBox.Show("No se pudo iniciar " + AppName + ".\n\n" + e.Message, AppName, MessageBoxButtons.OK, MessageBoxIcon.Error);
			return 1;
		}
	}

	static void DeleteOldBuilds(string root, string currentDir) {
		foreach (string dir in Directory.GetDirectories(root)) {
			if (dir == currentDir || dir.Contains(PartialMarker))
				continue;
			try {
				Directory.Delete(dir, true);
			} catch (Exception) {
				// That build is still open. The next update tries again.
			}
		}
	}
}
