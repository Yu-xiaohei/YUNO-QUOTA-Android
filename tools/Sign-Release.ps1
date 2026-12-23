#requires -Version 7.4
using namespace System.Security.Cryptography
param(
    [Parameter(Mandatory)][string]$Signer,
    [Parameter(Mandatory)][string]$Apk,
    [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version,
    [switch]$Initialize, [string]$PreviewStore, [string]$PreviewAlias
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$IsWindows -or !(Test-Path -LiteralPath $Signer -PathType Leaf)) { throw 'Windows Android build tools required.' }
$homeDir = Join-Path $env:USERPROFILE '.android/yuno-quota-release'
$keyStore = Join-Path $homeDir 'release.p12'
$password = Join-Path $homeDir 'password.dpapi'
$lineage = Join-Path $homeDir 'preview-lineage.bin'
$keytool = Join-Path $env:JAVA_HOME 'bin/keytool.exe'
$scope = [DataProtectionScope]::CurrentUser
$outputDir = Join-Path (Split-Path -Parent $Apk) 'distribution'
$name = "YUNO-QUOTA-$Version.apk"
$result = Join-Path $outputDir $name
$signing = @('--ks', $keyStore, '--ks-key-alias', 'yuno', '--ks-pass', 'env:YUNO_RELEASE_PASS')
try {
    if ($Initialize) {
        if (Test-Path -LiteralPath $homeDir) { throw 'Signing directory already exists. Never replace it.' }
        if ($PreviewStore -and !(Test-Path -LiteralPath $PreviewStore -PathType Leaf)) { throw 'Missing preview keystore' }
        [void][IO.Directory]::CreateDirectory($homeDir)
        $bytes = [RandomNumberGenerator]::GetBytes(32)
        [IO.File]::WriteAllBytes($password, [ProtectedData]::Protect($bytes, $null, $scope))
        $env:YUNO_RELEASE_PASS = [Convert]::ToBase64String($bytes)
        & $keytool -genkeypair -storetype PKCS12 -keystore $keyStore -alias yuno -keyalg RSA -keysize 3072 `
            -validity 10950 -dname 'CN=Yu_xiaohei, O=YUNO QUOTA' -storepass:env YUNO_RELEASE_PASS
    } else {
        if (!(Test-Path -LiteralPath $password)) { throw 'No release identity. Restore your backup before signing.' }
        $env:YUNO_RELEASE_PASS = [Convert]::ToBase64String(
            [ProtectedData]::Unprotect([IO.File]::ReadAllBytes($password), $null, $scope))
    }
    if ($PreviewStore) {
        if (Test-Path -LiteralPath $lineage) { throw 'Preview rotation already configured.' }
        # AndroidX declares a signature permission owned by the existing installation.
        & $Signer rotate --out $lineage --old-signer --ks $PreviewStore --ks-key-alias $PreviewAlias `
            --ks-pass env:YUNO_PREVIEW_PASS --set-installed-data true --set-shared-uid false `
            --set-permission true --set-rollback false --set-auth false --new-signer @signing
    }
    [void][IO.Directory]::CreateDirectory($outputDir)
    $options = @('--v4-signing-enabled', 'false')
    if (Test-Path -LiteralPath $lineage) {
        # Every supported OS (API 28+) understands v3 and the proof of rotation.
        $options += @('--lineage', $lineage, '--rotation-min-sdk-version', '28',
            '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'false', '--v3-signing-enabled', 'true')
    }
    & $Signer sign @signing @options --out $result $Apk
    & $Signer verify --verbose --print-certs $result
    $digest = (Get-FileHash -LiteralPath $result -Algorithm SHA256).Hash.ToLowerInvariant()
    $metadata = @{
        tag_name = "v$Version"; draft = $false; prerelease = $false
        assets = @(@{ name = $name; state = 'uploaded'; size = (Get-Item -LiteralPath $result).Length; digest = "sha256:$digest" })
    }
    $metadata | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $outputDir 'yuno-release.json') -Encoding utf8NoBOM
    Write-Output "$name SHA-256: $digest"
} finally {
    $env:YUNO_RELEASE_PASS = $null
    $env:YUNO_PREVIEW_PASS = $null
}
