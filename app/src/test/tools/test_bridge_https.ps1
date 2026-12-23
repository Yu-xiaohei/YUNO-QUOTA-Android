#requires -Version 7.4
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../../..')).Path
$module = Join-Path $root 'tools/BridgeIdentity.ps1'
if (!(Test-Path -LiteralPath $module)) { throw 'Missing bridge identity' }
. $module
$config = New-BridgeIdentity '127.0.0.1'
$pair = Get-BridgePairing $config
if (!$pair.StartsWith('YQ1|https://127.0.0.1:8767|') -or $pair.Contains($config.feed) -or
    $pair.Contains($config.key)) { throw 'Invalid pairing scope' }
$config | ConvertTo-Json -Compress | node (Join-Path $PSScriptRoot 'test_bridge_https.mjs')
if ($LASTEXITCODE) { throw 'TLS bridge test failed.' }
