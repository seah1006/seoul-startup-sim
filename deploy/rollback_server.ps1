#requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidatePattern('\A[A-Za-z0-9_][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9.-]*\z')][string]$Server,
    [Parameter(Mandatory)][string]$Key,
    [ValidatePattern('\A(?:[a-f0-9]{40}|legacy)\z')][string]$Commit,
    [ValidatePattern('\A[A-Za-z0-9_-]+\z')][string]$RemoteDir = 'sss',
    [ValidatePattern('\Ahttps://[A-Za-z0-9][A-Za-z0-9.-]*(?::[0-9]{1,5})?/?\z')][string]$BaseUrl = 'https://sss-158-180-72-47.sslip.io',
    # 사용자 서버의 공유 Caddy 대상 기본값은 임의 지정.
    [AllowEmptyCollection()][string[]]$ExtraProbeUrl = @('https://hoga-158-180-72-47.sslip.io/healthz'),
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. (Join-Path $PSScriptRoot 'release_transport.ps1')
Assert-ExtraProbeUrls $ExtraProbeUrl

if ($Commit) { $Commit = $Commit.ToLowerInvariant() }
Write-Warning 'Rollback reactivates app, frontend and deployment config only. DB schema, Flyway history and data are NOT rolled back.'
$options = Get-SSHOptions $Key -DryRun:$DryRun
Invoke-ReleaseRemote $options $Server rollback $RemoteDir ($BaseUrl.TrimEnd('/')) $Commit '' -ExtraProbeUrl $ExtraProbeUrl -DryRun:$DryRun
