# jpackage gives Visor.exe Visor's version resource, language neutral, and leaves the Java launcher's own, in US
# English ("OpenJDK Platform"). Windows shows the first; SignPath reads the other and refuses the product name.
# This takes out every version resource but the neutral one.
param([Parameter(Mandatory = $true)][string]$Exe)
$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Runtime.InteropServices;

public static class VersionResources {
    const int RT_VERSION = 16;
    delegate bool LanguageFound(IntPtr module, IntPtr type, IntPtr name, ushort language, IntPtr param);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern IntPtr LoadLibraryEx(string file, IntPtr reserved, uint flags);
    [DllImport("kernel32.dll")] static extern bool FreeLibrary(IntPtr module);
    [DllImport("kernel32.dll")]
    static extern bool EnumResourceLanguages(IntPtr module, IntPtr type, IntPtr name, LanguageFound found, IntPtr param);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern IntPtr BeginUpdateResource(string file, bool deleteExisting);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool UpdateResource(IntPtr update, IntPtr type, IntPtr name, ushort language, IntPtr data, uint size);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool EndUpdateResource(IntPtr update, bool discard);

    public static List<ushort> Languages(string file) {
        var languages = new List<ushort>();
        // LOAD_LIBRARY_AS_DATAFILE | LOAD_LIBRARY_AS_IMAGE_RESOURCE: read the resources, run nothing.
        var module = LoadLibraryEx(file, IntPtr.Zero, 0x22);
        if (module == IntPtr.Zero) throw new Win32Exception();
        try { EnumResourceLanguages(module, (IntPtr)RT_VERSION, (IntPtr)1, (m, t, n, l, p) => { languages.Add(l); return true; }, IntPtr.Zero); }
        finally { FreeLibrary(module); }
        return languages;
    }

    public static void Remove(string file, ushort language) {
        var update = BeginUpdateResource(file, false);
        if (update == IntPtr.Zero) throw new Win32Exception();
        if (!UpdateResource(update, (IntPtr)RT_VERSION, (IntPtr)1, language, IntPtr.Zero, 0)) {
            var error = new Win32Exception();
            EndUpdateResource(update, true);
            throw error;
        }
        if (!EndUpdateResource(update, false)) throw new Win32Exception();
    }
}
'@

$languages = [VersionResources]::Languages($Exe)
if ($languages -notcontains 0) { throw "$Exe has no language-neutral version resource: jpackage changed." }
# jpackage leaves the launcher read-only.
$file = Get-Item $Exe
$readOnly = $file.IsReadOnly
$file.IsReadOnly = $false
try { foreach ($language in $languages | Where-Object { $_ -ne 0 }) { [VersionResources]::Remove($Exe, $language) } }
finally { $file.IsReadOnly = $readOnly }
$left = [VersionResources]::Languages($Exe)
if ($left.Count -ne 1) { throw "$Exe still has version resources in $($left -join ', ')." }
