using System.ComponentModel;
using Microsoft.Win32.SafeHandles;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

record Entry(string Path, string Sha256);
record Manifest(Entry[] Files, string PluginSha256, string ProfileCanonicalPath, string[] Origins, string InstallId);

static class Program
{
    const string Admin = "S-1-5-32-544", SystemSid = "S-1-5-18";
    const string TrustedInstaller = "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464";
    static readonly HashSet<string> Trusted = [Admin, SystemSid, TrustedInstaller];
    static readonly Regex HashPattern = new("^[a-f0-9]{64}$");
    const FileSystemRights Dangerous = FileSystemRights.WriteData | FileSystemRights.AppendData |
        FileSystemRights.WriteAttributes | FileSystemRights.WriteExtendedAttributes | FileSystemRights.Delete |
        FileSystemRights.DeleteSubdirectoriesAndFiles | FileSystemRights.ChangePermissions | FileSystemRights.TakeOwnership;

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern bool ConvertStringSecurityDescriptorToSecurityDescriptor(string s, uint revision, out IntPtr sd, out uint size);
    [StructLayout(LayoutKind.Sequential)]
    struct SecurityAttributes { public int Length; public IntPtr Descriptor; public bool Inherit; }
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern bool CreateDirectory(string path, ref SecurityAttributes attributes);
    [DllImport("kernel32.dll")] static extern IntPtr LocalFree(IntPtr p);
    [DllImport("userenv.dll", CharSet = CharSet.Unicode)]
    static extern int CreateAppContainerProfile(string name, string display, string description,
        IntPtr capabilities, uint count, out IntPtr sid);
    [DllImport("userenv.dll", CharSet = CharSet.Unicode)]
    static extern int DeriveAppContainerSidFromAppContainerName(string name, out IntPtr sid);
    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern bool ConvertSidToStringSid(IntPtr sid, out IntPtr text);
    [DllImport("advapi32.dll")] static extern IntPtr FreeSid(IntPtr sid);

    static void Require(bool value, string message) { if (!value) throw new InvalidOperationException(message); }
    static string Hash(Stream input) => Convert.ToHexStringLower(SHA256.HashData(input));
    static string HashText(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));
    static string ReadHash(string path) { using var stream = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.Read); return Hash(stream); }

    static void CheckRelative(string path)
    {
        Require(!string.IsNullOrWhiteSpace(path) && !Path.IsPathRooted(path) &&
            !path.Contains(':') && !path.Contains('\\') && path.Split('/').All(p =>
                p.Length > 0 && p != "." && p != ".." && !p.EndsWith('.') && !p.EndsWith(' ') &&
                p.IndexOfAny(Path.GetInvalidFileNameChars()) < 0 &&
                !Regex.IsMatch(p, @"^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\.|$)", RegexOptions.IgnoreCase)),
            "Invalid inventory path");
    }

    // Reject redirections in source paths. Hash verification is repeated while copying.
    static void CheckSourcePath(string path)
    {
        for (string? current = Path.GetFullPath(path); current != null; current = Directory.GetParent(current)?.FullName)
            Require((File.GetAttributes(current) & FileAttributes.ReparsePoint) == 0, "Redirected source");
    }
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern SafeFileHandle CreateFile(string path, uint access, uint share, IntPtr security,
        uint creation, uint flags, IntPtr template);
    [StructLayout(LayoutKind.Sequential)]
    struct AttributeTag { public uint Attributes, Tag; }
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool GetFileInformationByHandleEx(SafeFileHandle handle, int infoClass,
        out AttributeTag info, uint size);
    sealed class PinnedDirectories : IDisposable
    {
        internal readonly List<SafeFileHandle> Handles = [];
        public void Dispose() { foreach (var handle in Handles.AsEnumerable().Reverse()) handle.Dispose(); }
    }
    static PinnedDirectories PinTrustedDirectory(string path)
    {
        var result = new PinnedDirectories();
        try
        {
            var components = new Stack<string>();
            for (DirectoryInfo? d = new(Path.GetFullPath(path)); d != null; d = d.Parent) components.Push(d.FullName);
            while (components.Count != 0)
            {
                var component = components.Pop();
                // No delete sharing. Open the component itself without following a reparse point.
                var handle = CreateFile(component, 0x20080, 3, IntPtr.Zero, 3, 0x02200000, IntPtr.Zero);
                result.Handles.Add(handle);
                Require(!handle.IsInvalid && GetFileInformationByHandleEx(handle, 9, out var info, 8)
                    && (info.Attributes & 0x400) == 0, "Cannot pin installation ancestor");
            }
            CheckTrustedDirectory(path);
            return result;
        }
        catch { result.Dispose(); throw; }
    }

    static void CheckTrustedDirectory(string path)
    {
        for (var d = new DirectoryInfo(Path.GetFullPath(path)); d != null; d = d.Parent)
        {
            Require(d.Exists && (d.Attributes & FileAttributes.ReparsePoint) == 0, "Redirected installation parent");
            var acl = d.GetAccessControl(AccessControlSections.Owner | AccessControlSections.Access);
            Require(Trusted.Contains(acl.GetOwner(typeof(SecurityIdentifier))?.Value ?? ""), "Untrusted installation parent owner");
            foreach (FileSystemAccessRule rule in acl.GetAccessRules(true, true, typeof(SecurityIdentifier)))
            {
                if (rule.AccessControlType != AccessControlType.Allow ||
                    (rule.PropagationFlags & PropagationFlags.InheritOnly) != 0) continue;
                var rights = rule.FileSystemRights & Dangerous;
                if (d.Parent == null) rights &= ~FileSystemRights.AppendData;
                Require(rights == 0 || Trusted.Contains(rule.IdentityReference.Value), "Writable installation parent");
            }
        }
    }

    static void CreateProtectedDirectory(string path, string hostSid, string packageSid, bool data = false)
    {
        // Protected DACL. Only the data directory grants package write access.
        var packageRules = data
            ? $"(A;;0x1200af;;;{packageSid})(A;OICIIO;0x1301bf;;;{packageSid})"
            : $"(A;OICI;0x1200a9;;;{packageSid})";
        var sddl = $"O:BAG:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;{hostSid}){packageRules}";
        if (!ConvertStringSecurityDescriptorToSecurityDescriptor(sddl, 1, out var descriptor, out _))
            throw new Win32Exception();
        try
        {
            var attributes = new SecurityAttributes { Length = Marshal.SizeOf<SecurityAttributes>(), Descriptor = descriptor };
            if (!CreateDirectory(path, ref attributes)) throw new Win32Exception();
        }
        finally { LocalFree(descriptor); }
    }

    static string CreatePackage(string name)
    {
        int hr = CreateAppContainerProfile(name, name, "Orbit strict worker", IntPtr.Zero, 0, out var sid);
        if (hr == unchecked((int)0x800700B7)) hr = DeriveAppContainerSidFromAppContainerName(name, out sid);
        if (hr < 0) Marshal.ThrowExceptionForHR(hr);
        try
        {
            if (!ConvertSidToStringSid(sid, out var text)) throw new Win32Exception();
            try { return Marshal.PtrToStringUni(text)!; } finally { LocalFree(text); }
        }
        finally { FreeSid(sid); }
    }

    static void CopyVerified(string source, string destination, string expected)
    {
        CheckSourcePath(source);
        using var input = File.Open(source, FileMode.Open, FileAccess.Read, FileShare.Read);
        using var output = File.Open(destination, FileMode.CreateNew, FileAccess.Write, FileShare.None);
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        byte[] buffer = new byte[65536];
        int n;
        while ((n = input.Read(buffer)) != 0) { hash.AppendData(buffer, 0, n); output.Write(buffer, 0, n); }
        Require(Convert.ToHexStringLower(hash.GetHashAndReset()) == expected, "Copy hash mismatch");
        output.Flush(true);
        output.Dispose();
        var acl = new FileInfo(destination).GetAccessControl();
        acl.SetOwner(new SecurityIdentifier(Admin));
        new FileInfo(destination).SetAccessControl(acl);
    }

    static int Main(string[] args)
    {
        try
        {
            Require(args.Length == 6 && (args[0] == "validate" || args[0] == "install"),
                "Usage: validate|install manifest.json manifest-sha256 runtime-source plugin.cs3 host-user-sid");
            var manifestPath = Path.GetFullPath(args[1]);
            using var manifestStream = File.Open(manifestPath, FileMode.Open, FileAccess.Read, FileShare.Read);
            Require(manifestStream.Length is > 0 and <= 16777216, "Manifest size invalid");
            byte[] manifestBytes = new byte[manifestStream.Length];
            manifestStream.ReadExactly(manifestBytes);
            Require(HashPattern.IsMatch(args[2]) && Convert.ToHexStringLower(SHA256.HashData(manifestBytes)) == args[2], "Manifest digest mismatch");
            var manifest = JsonSerializer.Deserialize<Manifest>(manifestBytes)!;
            Require(manifest.Files is { Length: > 0 and <= 20000 } && HashPattern.IsMatch(manifest.PluginSha256)
                && Path.IsPathFullyQualified(manifest.ProfileCanonicalPath)
                && Guid.TryParseExact(manifest.InstallId, "N", out _) && manifest.InstallId == manifest.InstallId.ToLowerInvariant(), "Invalid manifest");
            var host = new SecurityIdentifier(args[5]);
            Require(host.Value.StartsWith("S-1-5-21-", StringComparison.Ordinal), "Expected a Windows user SID");
            Require(manifest.Origins is { Length: > 0 and <= 64 } &&
                manifest.Origins.Distinct(StringComparer.Ordinal).Count() == manifest.Origins.Length &&
                manifest.Origins.All(o => Regex.IsMatch(o, @"^https://[a-z0-9.-]+(:[1-9][0-9]{0,4})?$") &&
                    Uri.TryCreate(o, UriKind.Absolute, out var u) && u.Scheme == "https" &&
                    u.Host.Length > 0 && u.GetLeftPart(UriPartial.Authority) == o && u.Port > 0),
                "Invalid canonical HTTPS origins");
            var source = Path.GetFullPath(args[3]);
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var e in manifest.Files)
            {
                CheckRelative(e.Path);
                Require(seen.Add(e.Path) && HashPattern.IsMatch(e.Sha256), "Duplicate or invalid inventory entry");
                var file = Path.Combine(source, e.Path.Replace('/', Path.DirectorySeparatorChar));
                CheckSourcePath(file);
                Require(ReadHash(file) == e.Sha256, "Runtime digest mismatch: " + e.Path);
            }
            Require(new[] { "Auras-Orbit.exe", "app/Auras-Orbit.cfg", "runtime/bin/server/jvm.dll",
                "runtime/lib/jvm.cfg", "app/resources/plugin-browser/OrbitWorkerHost.exe",
                "app/resources/plugin-browser/OrbitInlineBrowserHost.exe",
                "app/resources/plugin-browser/WebView2Loader.dll" }.All(seen.Contains),
                "Inventory must contain the packaged application, runtime and native hosts");
            var config = Path.Combine(source, "app", "Auras-Orbit.cfg");
            var classPaths = File.ReadLines(config).Where(line => line.StartsWith("app.classpath=", StringComparison.Ordinal)).ToArray();
            Require(classPaths.Length > 0, "Packaged classpath is missing");
            foreach (var line in classPaths)
            {
                const string prefix = @"app.classpath=$APPDIR\";
                Require(line.StartsWith(prefix, StringComparison.Ordinal), "External classpath is forbidden");
                var relative = line[prefix.Length..].Replace('\\', '/');
                CheckRelative(relative);
                Require(seen.Contains("app/" + relative), "Packaged classpath entry missing from inventory");
            }
            var plugin = Path.GetFullPath(args[4]);
            CheckSourcePath(plugin);
            Require(new FileInfo(plugin).Length is > 0 and <= 67108864 && ReadHash(plugin) == manifest.PluginSha256,
                "Plugin digest or size mismatch");
            if (args[0] == "validate") { Console.WriteLine("Validated inventory and plugin. No machine changes."); return 0; }

            using var identity = WindowsIdentity.GetCurrent();
            Require(new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator), "Elevated administrator required");
            var parent = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
            using var pins = PinTrustedDirectory(parent);
            var profileId = HashText(manifest.ProfileCanonicalPath);
            var installId = manifest.InstallId;
            var packageName = "Orbit.Strict." + HashText(manifest.PluginSha256 + profileId + installId)[..40];
            var sid = CreatePackage(packageName);
            Require(new SecurityIdentifier(sid).Value.StartsWith("S-1-15-2-", StringComparison.Ordinal), "Invalid package SID");
            var root = Path.Combine(parent, "OrbitStrict-" + installId);
            CreateProtectedDirectory(root, host.Value, sid);
            var application = Path.Combine(root, "application");
            CreateProtectedDirectory(application, host.Value, sid);
            foreach (var entry in manifest.Files)
            {
                var dest = Path.Combine(application, entry.Path.Replace('/', Path.DirectorySeparatorChar));
                var dir = Path.GetDirectoryName(dest)!;
                // All ancestors are newly created inside the protected root.
                var missing = new Stack<string>();
                for (var d = dir; !Directory.Exists(d); d = Path.GetDirectoryName(d)!) missing.Push(d);
                while (missing.Count > 0) CreateProtectedDirectory(missing.Pop(), host.Value, sid);
                CopyVerified(Path.Combine(source, entry.Path.Replace('/', Path.DirectorySeparatorChar)), dest, entry.Sha256);
            }
            var provision = Path.Combine(root, "provision");
            Require(!Directory.Exists(provision), "Inventory collides with provision directory");
            CreateProtectedDirectory(provision, host.Value, sid);
            var archive = Path.Combine(provision, manifest.PluginSha256);
            CreateProtectedDirectory(archive, host.Value, sid);
            CopyVerified(plugin, Path.Combine(archive, "plugin.cs3"), manifest.PluginSha256);
            var scope = Path.Combine(archive, profileId);
            CreateProtectedDirectory(scope, host.Value, sid);
            File.WriteAllText(Path.Combine(scope, "sid.txt"), sid, Encoding.ASCII);
            File.WriteAllText(Path.Combine(scope, "origins.txt"), string.Join("\n", manifest.Origins) + "\n", Encoding.ASCII);
            foreach (var f in new[] { "sid.txt", "origins.txt" })
            {
                var fi = new FileInfo(Path.Combine(scope, f));
                var acl = fi.GetAccessControl(); acl.SetOwner(new SecurityIdentifier(Admin)); fi.SetAccessControl(acl);
            }
            CreateProtectedDirectory(Path.Combine(scope, "data"), host.Value, sid, true);
            Console.WriteLine("Installed fresh root: " + root);
            Console.WriteLine("Provision root: " + provision);
            Console.WriteLine("Package SID: " + sid);
            return 0;
        }
        catch (Exception error) { Console.Error.WriteLine(error.Message); return 1; }
    }
}
