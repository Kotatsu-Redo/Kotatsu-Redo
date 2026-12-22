param([string]$Serial)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
Set-Location -LiteralPath $PSScriptRoot
$jdk = Get-ChildItem "$HOME/AppData/Local/riddle-build-tools/jdk-17*" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
if (!(Test-Path "$env:JAVA_HOME/bin/javac.exe")) { throw 'Set JAVA_HOME to JDK 17.' }

$adb = (Get-Command adb.exe).Source
if (!$Serial) {
    $devices = @(& $adb devices -l)
    $devices | Out-Host
    $online = @($devices | Where-Object { $_ -match '^\S+\s+device(\s|$)' })
    if ($online.Count -ne 1) { throw 'Connect one authorized tablet or use -Serial with its ADB serial.' }
    $Serial = ($online[0] -split '\s+')[0]
}
$model = & $adb -s $Serial shell getprop ro.product.model
if ($LASTEXITCODE -ne 0) { throw 'Could not identify tablet.' }
Write-Host "Target is $model ($Serial)"

$sdk = "$PSScriptRoot\.gradle\android-sdk"
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$base = 'https://dl.google.com/android/repository/'
$manager = "$sdk\cmdline-tools\12.0\bin\sdkmanager.bat"
if (!(Test-Path $manager)) {
    New-Item -ItemType Directory -Force "$sdk\cmdline-tools" | Out-Null
    Invoke-WebRequest -UseBasicParsing ($base + 'repository2-1.xml') -OutFile "$sdk\repository.xml"
    $catalog = New-Object System.Xml.XmlDocument
    $catalog.Load("$sdk\repository.xml")
    $package = $catalog.DocumentElement.remotePackage | Where-Object { $_.path -eq 'cmdline-tools;12.0' }
    $archive = $package.archives.archive | Where-Object { $_.'host-os' -eq 'windows' }
    $name = $archive.complete.url
    if ($name -notmatch '^commandlinetools-win-\d+_latest\.zip$') { throw 'No matching Windows SDK tools in Google catalog.' }
    $zip = "$sdk\tools.zip"
    Invoke-WebRequest -UseBasicParsing ($base + $name) -OutFile $zip
    $expected = $archive.complete.SelectSingleNode("*[local-name()='checksum']").InnerText.Trim()
    if ((Get-FileHash $zip -Algorithm SHA1).Hash -ne $expected) { throw 'SDK tools checksum mismatch.' }
    Expand-Archive -LiteralPath $zip -DestinationPath "$sdk\unpack" -Force
    Move-Item -LiteralPath "$sdk\unpack\cmdline-tools" -Destination "$sdk\cmdline-tools\12.0"
}
# The older SDK manager can install the build tools but cannot parse decimal API levels.
if (!(Test-Path "$sdk\build-tools\35.0.0\aapt2.exe") -or !(Test-Path "$sdk\platform-tools\adb.exe")) {
    & $manager "--sdk_root=$sdk" 'build-tools;35.0.0' 'platform-tools'
    if ($LASTEXITCODE -ne 0 -or !(Test-Path "$sdk\build-tools\35.0.0\aapt2.exe") -or !(Test-Path "$sdk\platform-tools\adb.exe")) {
        throw 'Build tools or platform tools missing. Check SDK license prompts and network access.'
    }
}

function Get-PlatformArchive([string]$CatalogPath) {
    $catalog = New-Object System.Xml.XmlDocument
    $catalog.Load($CatalogPath)
    $package = $catalog.DocumentElement.remotePackage | Where-Object {
        $_.path -eq 'platforms;android-37.0' -and $_.channelRef.ref -eq 'channel-0'
    } | Select-Object -First 1
    $complete = $package.archives.archive.complete
    $name = $complete.url
    if ($name -notmatch '^platform-37\.0_r\d+\.zip$') { throw 'Stable Android 37.0 archive missing from Google catalog.' }
    $hash = $complete.SelectSingleNode("*[local-name()='checksum' and @type='sha1']").InnerText.Trim()
    if ($hash -notmatch '^[a-f0-9]{40}$') { throw 'Missing Android platform checksum.' }
    return [pscustomobject]@{ Name = $name; Hash = $hash }
}

# Install as a local SDK platform for the project's integer compileSdk = 37.
$platform = "$sdk\platforms\android-37"
if (!(Test-Path "$platform\android.jar")) {
    Write-Host 'Installing Android SDK Platform 37.0'
    $index = "$sdk\repository2-3.xml"
    Invoke-WebRequest -UseBasicParsing ($base + 'repository2-3.xml') -OutFile $index
    $archive = Get-PlatformArchive $index
    $zip = Join-Path $sdk $archive.Name
    if (!(Test-Path $zip) -or (Get-FileHash $zip -Algorithm SHA1).Hash -ne $archive.Hash) {
        Invoke-WebRequest -UseBasicParsing ($base + $archive.Name) -OutFile $zip
    }
    if ((Get-FileHash $zip -Algorithm SHA1).Hash -ne $archive.Hash) { throw 'Android platform checksum mismatch.' }
    $stage = Join-Path $sdk ([guid]::NewGuid().ToString())
    Expand-Archive -LiteralPath $zip -DestinationPath $stage
    $jars = @(Get-ChildItem -Path $stage -Filter android.jar -Recurse -File)
    if ($jars.Count -ne 1) { throw 'Unexpected Android platform archive layout.' }
    New-Item -ItemType Directory -Force "$sdk\platforms" | Out-Null
    Move-Item -LiteralPath $jars[0].DirectoryName -Destination $platform
    if (!(Test-Path "$platform\android.jar")) { throw 'Android platform extraction failed.' }
}
& .\gradlew.bat :app:assembleDebug
if ($LASTEXITCODE -ne 0) { throw 'Build failed.' }
$apk = Get-Item '.\app\build\outputs\apk\debug\app-debug.apk'
& $adb -s $Serial install -r $apk.FullName
if ($LASTEXITCODE -ne 0) { throw 'ADB install failed.' }
$packageName = 'io.github.kotatsuredo.kotatsu.debug'
$installed = & $adb -s $Serial shell pm path $packageName
if ($LASTEXITCODE -ne 0 -or !($installed -match '^package:')) { throw 'Package verification failed.' }
Write-Host "Verified $packageName on $model ($Serial)"
