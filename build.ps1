[CmdletBinding()]
param(
    [string]$SdkRoot = $env:ANDROID_SDK_ROOT,
    [string]$JdkRoot = $env:JAVA17_HOME,
    [string]$Platform = 'android-34',
    [string]$BuildToolsVersion = '34.0.0',
    [string]$Keystore,
    [string]$SigningDirectory = $env:MAGPIE_SIGNING_DIR
)

$ErrorActionPreference = 'Stop'
if (-not $SigningDirectory) { $SigningDirectory = Join-Path $env:LOCALAPPDATA 'MagpieAndroid\Signing' }
if (-not $Keystore -and -not (Test-Path -LiteralPath (Join-Path $SigningDirectory 'lineage.bin'))) {
    throw "Pass -Keystore with your Android signing key, or specify the project release signing directory."
}
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SdkRoot) { $SdkRoot = 'C:\android-toolchain\sdk' }
if (-not $JdkRoot) {
    $JdkRoot = if (Test-Path -LiteralPath 'C:\android-toolchain\jdk17') { 'C:\android-toolchain\jdk17' } else { $env:JAVA_HOME }
}

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Program exited with code $LASTEXITCODE."
    }
}

$androidJar = Join-Path $SdkRoot "platforms\$Platform\android.jar"
$buildTools = Join-Path $SdkRoot "build-tools\$BuildToolsVersion"
$compileClasspath = $androidJar + [IO.Path]::PathSeparator + (Join-Path $buildTools 'core-lambda-stubs.jar')
$aapt = Join-Path $buildTools 'aapt2.exe'
$java = Join-Path $JdkRoot 'bin\java.exe'
$signerJar = Join-Path $buildTools 'lib\apksigner.jar'
$src = Join-Path $PSScriptRoot 'app\src\main'
$manifest = Join-Path $src 'AndroidManifest.xml'
$nativeFiles = @(Get-ChildItem -LiteralPath (Join-Path $src 'jniLibs\arm64-v8a') -File -Filter '*.so')
if ('libmagpie.so' -notin $nativeFiles.Name -or 'libbun.so' -notin $nativeFiles.Name) {
    throw 'Place both Android ARM64 binaries in app/src/main/jniLibs/arm64-v8a (see README).'
}
$doc = [xml](Get-Content -LiteralPath $manifest -Encoding UTF8 -Raw)
$androidXml = 'http://schemas.android.com/apk/res/android'
$minApi = $doc.manifest.'uses-sdk'.GetAttribute('minSdkVersion', $androidXml)
if ($doc.manifest.application.GetAttribute('extractNativeLibs', $androidXml) -ne 'true') {
    throw 'AndroidManifest.xml must specify android:extractNativeLibs="true" for the Magpie executable.'
}

$workRoot = Join-Path $PSScriptRoot 'build'
$workArg = Join-Path 'build' ([guid]::NewGuid().ToString('N'))
$work = Join-Path $PSScriptRoot $workArg
$classes = Join-Path $work 'classes'
$generated = Join-Path $work 'generated'
$dex = Join-Path $work 'dex'
$null = New-Item -ItemType Directory -Path $classes, $generated, $dex -Force

Push-Location -LiteralPath $PSScriptRoot
try {
    $unsigned = Join-Path $work 'unsigned.apk'
    $resourceZip = Join-Path $workArg 'resources.zip'
    $link = @('link', '-o', (Join-Path $workArg 'unsigned.apk'), '--manifest', 'app/src/main/AndroidManifest.xml',
        '-I', $androidJar, '--java', (Join-Path $workArg 'generated'))
    $res = 'app/src/main/res'
    if (Test-Path -LiteralPath $res) {
        Invoke-Checked $aapt @('compile', '--dir', $res, '-o', $resourceZip)
        $link += $resourceZip
    }
    $assets = Join-Path $workArg 'assets'
    $null = New-Item -ItemType Directory -Path $assets
    if (Test-Path -LiteralPath 'app/src/main/assets') {
        Get-ChildItem -LiteralPath 'app/src/main/assets' | Copy-Item -Destination $assets -Recurse
    }
    $plugin = Join-Path $PSScriptRoot 'integration/dsh-go'
    $packageDir = Join-Path $work 'package'
    $null = New-Item -ItemType Directory -Path $packageDir
    foreach ($part in @('package.json', 'index.js', 'cordis.patch.yml')) {
        Copy-Item -LiteralPath (Join-Path $plugin $part) -Destination $packageDir
    }
    Invoke-Checked 'tar.exe' @('-czf', (Join-Path $assets 'dsh-magpie-mobile-sync.tgz'), '-C', $work, 'package')
    $link += @('-A', $assets)
    Invoke-Checked $aapt $link

    $javaSources = Get-ChildItem -LiteralPath (Join-Path $src 'java'), $generated -Filter '*.java' -File -Recurse
    $sourceList = Join-Path $work 'sources.txt'
    $quotedPaths = @($javaSources | ForEach-Object { '"' + $_.FullName.Replace('\', '/') + '"' })
    [IO.File]::WriteAllLines($sourceList, [string[]]$quotedPaths, [Text.UTF8Encoding]::new($false))
    Invoke-Checked (Join-Path $JdkRoot 'bin\javac.exe') @(
        '-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
        '-bootclasspath', $compileClasspath, '-d', $classes, "@$sourceList"
    )
    $classJar = Join-Path $work 'classes.jar'
    Invoke-Checked (Join-Path $JdkRoot 'bin\jar.exe') @('cf', $classJar, '-C', $classes, '.')
    Invoke-Checked $java @(
        '-cp', (Join-Path $buildTools 'lib\d8.jar'), 'com.android.tools.r8.D8',
        '--min-api', $minApi, '--lib', $androidJar, '--output', $dex, $classJar
    )

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
    try {
        foreach ($file in Get-ChildItem -LiteralPath $dex -Filter '*.dex' -File) {
            $null = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $file.Name)
        }
        foreach ($file in $nativeFiles) {
            $null = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, "lib/arm64-v8a/$($file.Name)")
        }
    } finally {
        $archive.Dispose()
    }

    $aligned = Join-Path $work 'aligned.apk'
    Invoke-Checked (Join-Path $buildTools 'zipalign.exe') @(
        '-f', '-p', '4', (Join-Path $workArg 'unsigned.apk'), (Join-Path $workArg 'aligned.apk')
    )
    $signed = Join-Path $work 'Magpie-Android.apk'
    if ($Keystore) {
        Invoke-Checked $java @('-jar', $signerJar, 'sign', '--ks', $Keystore, '--out', $signed, $aligned)
    } else {
        Invoke-Checked $java @(
            '-jar', $signerJar, 'sign', '--rotation-min-sdk-version', '28', '--lineage', (Join-Path $SigningDirectory 'lineage.bin'),
            '--ks', (Join-Path $SigningDirectory 'origin.p12'), '--ks-key-alias', 'magpie-origin',
            '--ks-pass', ('file:' + (Join-Path $SigningDirectory 'origin.pass')), '--next-signer',
            '--ks', (Join-Path $SigningDirectory 'release.p12'), '--ks-key-alias', 'magpie-release',
            '--ks-pass', ('file:' + (Join-Path $SigningDirectory 'release.pass')), '--out', $signed, $aligned
        )
    }
    Invoke-Checked $java @('-jar', $signerJar, 'verify', $signed)
    $dist = Join-Path $PSScriptRoot 'dist'
    $null = New-Item -ItemType Directory -Path $dist -Force
    Copy-Item -LiteralPath $signed -Destination $dist -Force
    $compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe'
    $transfer = Join-Path $dist 'Magpie-Backup-to-Phone.exe'
    Invoke-Checked $compiler @('/nologo', '/target:winexe', '/optimize+', '/codepage:65001',
        '/reference:System.Windows.Forms.dll', '/reference:System.Drawing.dll',
        "/out:$transfer", (Join-Path $PSScriptRoot 'tools\SendMagpieBackup.cs'))
    Write-Output (Join-Path $dist 'Magpie-Android.apk')
    Write-Output $transfer
} finally {
    Pop-Location
    $workPath = (Resolve-Path -LiteralPath $work).Path
    if ([IO.Path]::GetDirectoryName($workPath) -eq [IO.Path]::GetFullPath($workRoot)) {
        Remove-Item -LiteralPath $workPath -Recurse -Force
    }
}
