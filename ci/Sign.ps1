param(
    [string]$Project = (Split-Path -Parent $PSScriptRoot),
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Keystore
)
$ErrorActionPreference = 'Stop'
$Project = (Resolve-Path -LiteralPath $Project).ProviderPath
$expected = '8b2bc4701ffe404bb479be8acf3d01c37395f28c2b3b0914b6608cf2e6edef8c'
$pkg = 'ru.homepanel.demo'
$ext = if ([IO.Path]::DirectorySeparatorChar -eq [char]92) { '.exe' } else { '' }
$java = Join-Path $JavaHome "bin/java$ext"
$tools = Join-Path $Sdk 'build-tools/36.0.0'
$signer = Join-Path $tools 'lib/apksigner.jar'
$inputFile = Join-Path $Project 'build/HomePanel-unsigned.apk'
$dist = Join-Path $Project 'dist'
$version = Get-Content -LiteralPath "$Project/version.json" -Raw | ConvertFrom-Json
$code = [int]$version.versionCode
$name = [string]$version.versionName
if ($code -lt 1 -or $code -gt 2100000000 -or $name -notmatch '^[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}$') { throw 'Invalid version.json' }
if (-not $env:HOMEPANEL_STORE_PASS -or -not $env:HOMEPANEL_KEY_PASS) { throw 'Signing credentials missing' }
if (-not $Keystore -and (-not $env:RUNNER_TEMP -or -not $env:HOMEPANEL_KEYSTORE_B64)) { throw 'Signing key missing' }
& "$tools/zipalign$ext" -c 4 $inputFile
if ($LASTEXITCODE) { throw 'APK alignment check failed' }
$metadata = & "$tools/aapt2$ext" dump badging $inputFile
$header = "package: name='$pkg' versionCode='$code' versionName='$name'"
if ($LASTEXITCODE -or -not $metadata[0].StartsWith($header) -or -not ($metadata -cmatch "^(?:sdkVersion|minSdkVersion):'24'$")) {
    throw 'Unexpected package, version or minimum API level'
}
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$outFile = Join-Path $dist 'HomePanel.apk'
$manifest = Join-Path $dist 'update.json'
if ((Test-Path -LiteralPath $outFile) -or (Test-Path -LiteralPath $manifest)) { throw 'Use an empty dist directory' }
$stage = Join-Path $dist ([guid]::NewGuid().ToString('N') + '.apk')
$tempKey = $null
try {
    if (-not $Keystore) {
        $tempKey = Join-Path $env:RUNNER_TEMP ([guid]::NewGuid().ToString('N') + '.jks')
        [IO.File]::WriteAllBytes($tempKey,[Convert]::FromBase64String($env:HOMEPANEL_KEYSTORE_B64))
        $Keystore = $tempKey
    }
    $options = @('sign','--ks',$Keystore,'--ks-key-alias','panel','--ks-pass','env:HOMEPANEL_STORE_PASS',
        '--key-pass','env:HOMEPANEL_KEY_PASS','--v4-signing-enabled','false','--out',$stage,$inputFile)
    & $java -jar $signer @options
    if ($LASTEXITCODE) { throw 'Signing failed' }
    $check = & $java -jar $signer verify --verbose --min-sdk-version 24 --print-certs $stage
    $digests = @($check | Where-Object { $_ -match '^Signer #\d+ certificate SHA-256 digest: ' })
    if ($LASTEXITCODE -or $digests.Count -ne 1 -or $digests[0].Trim() -ne "Signer #1 certificate SHA-256 digest: $expected" -or
        -not ($check -match '^Verified using v2 scheme .*: true$')) { throw 'Signer or v2 signature mismatch' }
    $size = (Get-Item -LiteralPath $stage).Length
    if ($size -le 0 -or $size -gt 33554432) { throw 'APK size is outside updater limits' }
    $feed = [ordered]@{
        packageName = $pkg
        versionName = $name
        versionCode = $code
        bytes = $size
        sha256 = (Get-FileHash -LiteralPath $stage -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    [IO.File]::Move($stage,$outFile)
    [IO.File]::WriteAllText($manifest, ($feed | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
    Write-Output "Verified HomePanel $name ($code) in dist"
} finally {
    if ($tempKey -and (Test-Path -LiteralPath $tempKey)) { Remove-Item -LiteralPath $tempKey -Force }
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Force }
}
