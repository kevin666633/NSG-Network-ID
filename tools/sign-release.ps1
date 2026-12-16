# Windows PowerShell. Keep .signing for future updates, never distribute it with the project.
[CmdletBinding()]
param([switch]$CreateKey)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$keys = Join-Path $root '.signing'
$store = Join-Path $keys 'network-id.p12'
$secret = Join-Path $keys 'network-id.dpapi'
$release = Join-Path $root 'app/build/outputs/apk/release'
$meta = Get-Content -LiteralPath (Join-Path $release 'output-metadata.json') -Raw | ConvertFrom-Json
if ($meta.applicationId -ne 'com.nsgmod.networkid') { throw 'Unexpected application ID' }
$unsigned = Join-Path $release $meta.elements[0].outputFile
$signed = Join-Path $release ("NSG-Network-ID-{0}.apk" -f $meta.elements[0].versionName)
$signer = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0/lib/apksigner.jar'
if (!(Test-Path -LiteralPath $signer)) { throw 'Missing Android SDK Build Tools 36.0.0' }
if (!(Test-Path -LiteralPath $unsigned)) { throw 'Build :app:assembleRelease first' }

try {
    if ($CreateKey) {
        if ((Test-Path -LiteralPath $store) -or (Test-Path -LiteralPath $secret)) {
            throw 'Key material already exists. Run without -CreateKey.'
        }
        New-Item -ItemType Directory -Path $keys -Force | Out-Null
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        $bytes = New-Object byte[] 32
        $random.GetBytes($bytes)
        $random.Dispose()
        $env:NSG_NETID_STORE_PASS = [Convert]::ToBase64String($bytes)
        $env:NSG_NETID_STORE_PASS | ConvertTo-SecureString -AsPlainText -Force |
            ConvertFrom-SecureString | Set-Content -Encoding Ascii -LiteralPath $secret
        keytool -genkeypair -alias network-id -storetype PKCS12 -keystore $store -keyalg RSA `
            -keysize 3072 -validity 10000 -dname 'CN=NSG Network ID' -storepass:env NSG_NETID_STORE_PASS
        if ($LASTEXITCODE -ne 0) { throw 'Key generation failed' }
    } else {
        $protected = Get-Content -LiteralPath $secret | ConvertTo-SecureString
        $env:NSG_NETID_STORE_PASS = [Net.NetworkCredential]::new('', $protected).Password
    }

    java -jar $signer sign --ks $store --ks-key-alias network-id --ks-pass env:NSG_NETID_STORE_PASS `
        --v4-signing-enabled false --out $signed $unsigned
    if ($LASTEXITCODE -ne 0) { throw 'Signing failed' }
    java -jar $signer verify --verbose --print-certs $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK verification failed' }
    Get-FileHash -LiteralPath $signed -Algorithm SHA256
} finally {
    $env:NSG_NETID_STORE_PASS = $null
}
