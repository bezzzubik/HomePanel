param(
    [string]$Project = $PSScriptRoot,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Studio = "$env:ProgramFiles\Android\Android Studio",
    [switch]$DesktopOnly,
    [switch]$CI
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$Project = (Resolve-Path -LiteralPath $Project).ProviderPath
$onWindows = [IO.Path]::DirectorySeparatorChar -eq [char]92
$sep = [IO.Path]::PathSeparator
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = "$env:LOCALAPPDATA\Android\Sdk" }
$tools = Join-Path $Sdk 'build-tools/36.0.0'
$platform = Join-Path $Sdk 'platforms/android-36/android.jar'
$suffix = if ($onWindows) { '.exe' } else { '' }
$ver = Get-Content -LiteralPath "$Project/version.json" -Raw | ConvertFrom-Json
$code = [int]$ver.versionCode
$name = [string]$ver.versionName
if ($code -lt 1 -or $code -gt 2100000000 -or $name -notmatch '^[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}$') { throw 'Invalid version.json' }

function Invoke-PanelTool([string]$File, [string[]]$Params) {
    & $File @Params
    if ($LASTEXITCODE -ne 0) { throw "Build step failed ($LASTEXITCODE) using $File" }
}
function Invoke-PanelCompile([string[]]$Sources, [string]$Classpath, [string]$Target) {
    $flags = @('-Dfile.encoding=UTF-8','-cp',$compilerCp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-jvm-target','1.8','-no-stdlib','-no-reflect','-classpath',$Classpath,'-d',$Target)
    Invoke-PanelTool $java ($flags + $Sources)
}
$build = Join-Path $Project 'build'
$work = Join-Path $build ([guid]::NewGuid().ToString('N'))
$libDir = Join-Path $Project 'libs'
New-Item -ItemType Directory -Force -Path $work,$libDir | Out-Null
$gson = Join-Path $libDir 'gson.jar'
$gsonSha = '96D3DD843DC2911DE01CDABCD50064CB9E860353102A0A78C96FD833D396FC7D'
if (-not (Test-Path -LiteralPath $gson -PathType Leaf)) {
    $download = Join-Path $work 'gson.jar'
    Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.15.0/gson-2.15.0.jar' -OutFile $download
    if ((Get-FileHash -LiteralPath $download).Hash -ne $gsonSha) { throw 'Unexpected Gson checksum' }
    Copy-Item -LiteralPath $download -Destination $gson
}
if ((Get-FileHash -LiteralPath $gson).Hash -ne $gsonSha) { throw 'Unexpected local Gson checksum' }
if ($CI) {
    $java = Join-Path $env:JAVA_HOME "bin/java$suffix"
    $lib = Join-Path $work 'compiler'
    Invoke-PanelTool 'mvn' @('-B','-C','--no-transfer-progress','-f',"$Project/ci/compiler.xml",
        'org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies',"-DoutputDirectory=$lib")
    $std = Join-Path $lib 'kotlin-stdlib-2.3.10.jar'
    $d8 = Join-Path $lib 'r8-8.13.19.jar'
} else {
    $java = Join-Path $Studio "jbr/bin/java$suffix"
    $lib = Join-Path $Studio 'plugins/Kotlin/kotlinc/lib'
    $std = Join-Path $lib 'kotlin-stdlib.jar'
    $d8 = Join-Path $Studio 'plugins/android/lib/r8.jar'
}
# On Unix pwsh can expand a wildcard into multiple arguments before java receives it.
$compilerCp = (Get-ChildItem -LiteralPath $lib -File -Filter '*.jar' | Sort-Object Name | ForEach-Object FullName) -join $sep
if (-not $compilerCp) { throw 'Empty Kotlin compiler classpath' }
$annotations = Join-Path $lib 'annotations-13.0.jar'
foreach ($file in @($java,$std,$annotations)) { if (-not (Test-Path -LiteralPath $file)) { throw "Missing $file" } }
$src = Join-Path $Project 'app/src/main/kotlin/ru/homepanel/demo'
$all = @(Get-ChildItem -LiteralPath $src -Filter '*.kt' -File | Sort-Object Name)
$core = @($all | Where-Object Name -NotMatch '(Android|Activity)\.kt$' | ForEach-Object FullName)
$ui   = @($all | Where-Object Name -Match '(Android|Activity)\.kt$' | ForEach-Object FullName)
$desk = @(Get-ChildItem -LiteralPath "$Project/desktop" -Filter '*.kt' -File | Sort-Object Name | ForEach-Object FullName)
$common = @($std,$gson) -join $sep
$cp = @("$work/core.jar",$std,$gson) -join $sep
Invoke-PanelCompile $core $common "$work/core.jar"
Invoke-PanelCompile $desk $cp "$work/desktop.jar"
$desktopCp = @("$work/desktop.jar",$cp) -join $sep
Invoke-PanelTool $java @('-Dfile.encoding=UTF-8','-Djava.awt.headless=true','-cp',$desktopCp,'ru.homepanel.demo.TestsKt',$work)
foreach ($file in @('core.jar','desktop.jar')) { Copy-Item -LiteralPath "$work/$file" -Destination "$build/$file" -Force }
Get-ChildItem -LiteralPath $work -Filter '*.png' | Copy-Item -Destination $build -Force
if ($DesktopOnly) { return }
if (-not (Test-Path -LiteralPath $d8)) { throw "Missing $d8" }
Invoke-PanelCompile $ui (@($cp,$platform) -join $sep) "$work/android.jar"
$relative = "build/" + (Split-Path -Path $work -Leaf)
Push-Location -LiteralPath $Project
try {
    Invoke-PanelTool "$tools/aapt2$suffix" @('compile','--dir','app/src/main/res','-o',"$relative/res.zip")
    Invoke-PanelTool "$tools/aapt2$suffix" @('link','-I',$platform,'-A','app/src/main/assets','--manifest',
        'app/src/main/AndroidManifest.xml','--version-code',"$code",'--version-name',$name,'-o',"$relative/base.apk","$relative/res.zip")
    Invoke-PanelTool $java @('-cp',$d8,'com.android.tools.r8.D8','--min-api','24','--lib',
        $platform,'--output',$work,"$work/core.jar","$work/android.jar",$std,$gson,$annotations)
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::Open("$work/base.apk",'Update')
    try {
        $dex = @(Get-ChildItem -LiteralPath $work -Filter 'classes*.dex')
        if (-not $dex.Count) { throw 'D8 did not produce any DEX' }
        foreach ($d in $dex) {
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$d.FullName,$d.Name) | Out-Null
        }
    } finally { $archive.Dispose() }
    Invoke-PanelTool "$tools/zipalign$suffix" @('-f','4',"$relative/base.apk","$relative/unsigned.apk")
    Invoke-PanelTool "$tools/zipalign$suffix" @('-c','4',"$relative/unsigned.apk")
    Copy-Item -LiteralPath "$work/unsigned.apk" -Destination "$build/HomePanel-unsigned.apk" -Force
    Write-Output "Unsigned HomePanel $name ($code) in build/HomePanel-unsigned.apk"
} finally { Pop-Location }
