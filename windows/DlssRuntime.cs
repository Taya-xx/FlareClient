using System.IO;

namespace Hub;

internal static class DlssRuntime
{
    // NVIDIA Streamline SDK v2.14.16, x64 production binaries.
    private static readonly (string File, string Hash)[] Plugins =
    [
        ("sl.interposer.dll", "B1D7395AEBD7B9722841D64DCF7433680020B6A8E421F851C16D5BA0C2182EDF"),
        ("sl.common.dll", "38EEA3B4209AFC455636EA372B5933D65FCC13BECEC6C84D101DCFC4D8648F75"),
        ("sl.reflex.dll", "443577E869352436FF7EC8F4D9C90418D3E95368436CE219261E0F4F07A38122"),
        ("sl.pcl.dll", "5698C38E722318681F215C9FE68E45B9BEDD51378ACC699D8EEE26E961E57770"),
        ("sl.dlss_g.dll", "3ED9538DF724993BEA8A050195A6A78B9C8C8A566D5B05ADE477AAB3C390E90F"),
        ("nvngx_dlssg.dll", "8D59D49B36410DD6B62FEF2503A5871D347415BD85D943FA0848563A95DD50C7")
    ];

    internal static string? Find(string root)
    {
        if (!File.Exists(Path.Combine(root, "FlareDlss.dll"))) return null;
        var directory = Path.Combine(root, "dlss");
        if (!Directory.Exists(directory)) return null;
        try
        {
            foreach (var (file, hash) in Plugins)
            {
                string path = Path.Combine(directory, file);
                if (!File.Exists(path) || SourceBuilder.HashFile(path) != hash) return null;
            }
            return directory;
        }
        catch (IOException) { return null; }
        catch (UnauthorizedAccessException) { return null; }
    }
}
