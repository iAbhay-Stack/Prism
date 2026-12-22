# Sign and test a compatible Prism update on Windows 11

This is an unsigned candidate for an existing Prism installation. Use a trusted Windows machine with the official Android SDK Build Tools 35.0.0, platform-tools and a JDK. Keep the original release keystore, alias and passwords on that machine. Use a fresh, private working folder for the extracted candidate. Leave the existing installation, original signed APK, backups and keystore untouched. A compatible update should preserve app data, but cannot guarantee recovery. Back up important test data before proceeding.

## 1. Verify the unsigned input

Open PowerShell in the extracted candidate folder. Adjust the SDK path to the local installation if necessary. Compare the digest against the independent value supplied with the candidate and SHA256SUMS.txt. Stop on a mismatch or any failed command.

```powershell
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$bt = Join-Path $sdk 'build-tools\35.0.0'
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$unsigned = '.\Prism-v1.1.0-code22-unsigned.apk'
$signed = '.\Prism-v1.1.0-code22-local.apk'
if (Test-Path $signed) { throw 'Choose a new output path' }
Get-FileHash -Algorithm SHA256 $unsigned
& "$bt\aapt.exe" dump badging $unsigned | Select-Object -First 3
& "$bt\zipalign.exe" -c -P 16 4 $unsigned
if ($LASTEXITCODE -ne 0) { throw 'Alignment failed' }
```

Expect dev.prism, versionName 1.1.0, versionCode 22, minimum SDK 29 and target SDK 35. The candidate is already aligned. Do not modify or align a signed APK.

## 2. Check the installed package and certificate

Connect only your authorized test phone, approve USB debugging locally, and make sure exactly one authorized device appears. Confirm the installed package is your trusted dev.prism 1.1.0 code 21 build with the original release certificate. Stop for a different package, an unexpected version or an existing code of 22 or higher. These commands copy just the installed base APK to the private working folder. No app data is pulled.

```powershell
& $adb devices
& $adb shell dumpsys package dev.prism | Select-String 'versionCode=|versionName='
$base = & $adb shell pm path dev.prism | Where-Object { $_ -match '/base\.apk$' } | Select-Object -First 1
if (-not $base -or (Test-Path '.\installed-base.apk')) { throw 'Check installed app and working folder' }
& $adb pull ($base.Trim() -replace '^package:', '') '.\installed-base.apk'
if ($LASTEXITCODE -ne 0) { throw 'Cannot verify installed package' }
$expected = '83621ce9c032576d72b5cf696bde89e5383e69c6cfe6f469f519b6bf3dec29d1'
function Confirm-PrismCertificate([string]$Apk) {
    $details = & "$bt\apksigner.bat" verify --verbose --print-certs $Apk
    if ($LASTEXITCODE -ne 0) { throw 'APK verification failed' }
    $details
    $digests = @($details | Where-Object { $_ -match '^Signer #\d+ certificate SHA-256 digest:' })
    if ($digests.Count -ne 1 -or ($digests[0] -split ': ')[-1].Trim() -ne $expected) {
        throw 'Unexpected signing identity. Stop here.'
    }
}
Confirm-PrismCertificate '.\installed-base.apk'
```

The expected SHA-256 certificate fingerprint comes from the original Code 18 INSTALL.txt. Independently compare it with your trusted release records. If the base APK cannot be read, verify your archived, trusted signed APK for the installed version and confirm the installed identity before updating.

## 3. Sign locally and verify again

Use the existing production release key. Enter private paths and the existing alias locally. Let apksigner prompt interactively for passwords. Never put them in shell commands, logs, Cloud files or chat. Stop if the original key is unavailable.

```powershell
$keyStore = Read-Host 'Local path to original release keystore'
$keyAlias = Read-Host 'Existing release alias'
& "$bt\apksigner.bat" sign --ks $keyStore --ks-key-alias $keyAlias --out $signed $unsigned
if ($LASTEXITCODE -ne 0) { throw 'Signing failed' }
Confirm-PrismCertificate $signed
& "$bt\aapt.exe" dump badging $signed | Select-Object -First 3
& "$bt\zipalign.exe" -c -P 16 4 $signed
if ($LASTEXITCODE -ne 0) { throw 'Signed APK alignment failed' }
Get-FileHash -Algorithm SHA256 $signed
```

The signed file will have a different SHA-256. Confirm its package, version, code and signer again. Do not install a debug build.

## 4. Update in place

Proceed only after every check passes and you are ready to test. An in-place downgrade to an earlier build may be blocked. Keep Android security checks enabled.

```powershell
& $adb install -r $signed
if ($LASTEXITCODE -ne 0) { throw 'Stop and keep the existing app and its data' }
& $adb shell dumpsys package dev.prism | Select-String 'versionCode=|versionName='
```

Confirm Success, 1.1.0 and code 22. If Android reports a mismatch, downgrade, policy block, or asks for removal, stop. Never uninstall, clear storage, bypass protections or force a downgrade. Follow DEVICE_TEST_CHECKLIST.md and keep all artifacts private until explicit release approval.
