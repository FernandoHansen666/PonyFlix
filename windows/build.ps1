# Gera apk\PonyFlix-Windows.exe (um .exe só, sem instalar nada).
# Usa o compilador C# que já vem no Windows (.NET Framework 4.x). As DLLs do
# WebView2 vêm do pacote oficial do NuGet, baixado num cache fora do projeto:
# %LOCALAPPDATA%\PonyFlix-build.
$ErrorActionPreference = "Stop"
$root  = Split-Path $PSScriptRoot -Parent
$cache = Join-Path $env:LOCALAPPDATA "PonyFlix-build"
$wv2Version = "1.0.4402.50"
$wv2 = Join-Path $cache "wv2-$wv2Version"

if (-not (Test-Path "$wv2\lib")) {
    New-Item -ItemType Directory -Force $cache | Out-Null
    $zip = Join-Path $cache "wv2-$wv2Version.zip"
    Write-Host "Baixando WebView2 $wv2Version (NuGet)..."
    Invoke-WebRequest "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$wv2Version/microsoft.web.webview2.$wv2Version.nupkg" -OutFile $zip
    Expand-Archive $zip $wv2 -Force
}
$core    = "$wv2\lib\net462\Microsoft.Web.WebView2.Core.dll"
$winform = "$wv2\lib\net462\Microsoft.Web.WebView2.WinForms.dll"
$loader  = "$wv2\runtimes\win-x64\native\WebView2Loader.dll"

# Ícone do .exe: o PNG do site dentro de um .ico (formato aceito desde o Vista).
$png = [IO.File]::ReadAllBytes("$root\assets\icon-192.png")
$ico = Join-Path $cache "pony.ico"
$ms = New-Object IO.MemoryStream
$w = New-Object IO.BinaryWriter $ms
$w.Write([UInt16]0); $w.Write([UInt16]1); $w.Write([UInt16]1)          # cabeçalho, 1 imagem
$w.Write([Byte]192); $w.Write([Byte]192); $w.Write([Byte]0); $w.Write([Byte]0)
$w.Write([UInt16]1); $w.Write([UInt16]32); $w.Write([UInt32]$png.Length); $w.Write([UInt32]22)
$w.Write($png); $w.Flush()
[IO.File]::WriteAllBytes($ico, $ms.ToArray())

$csc = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$out = "$root\apk\PonyFlix-Windows.exe"
New-Item -ItemType Directory -Force "$root\apk" | Out-Null
& $csc /nologo /codepage:65001 /optimize+ /target:winexe /platform:x64 "/out:$out" "/win32icon:$ico" `
    /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
    "/r:$core" "/r:$winform" `
    "/resource:$core,Microsoft.Web.WebView2.Core.dll" `
    "/resource:$winform,Microsoft.Web.WebView2.WinForms.dll" `
    "/resource:$loader,WebView2Loader.dll" `
    "/resource:$root\android\app\src\main\assets\external.js,external.js" `
    "$PSScriptRoot\PonyFlix.cs"
if ($LASTEXITCODE -ne 0) { throw "Falhou a compilação" }
Write-Host "Pronto: apk\PonyFlix-Windows.exe"
