#requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidatePattern('\A[A-Za-z0-9_][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9.-]*\z')][string]$Server,
    [Parameter(Mandatory)][string]$Key,
    [ValidatePattern('\A[A-Za-z0-9_-]+\z')][string]$RemoteDir = 'sss',
    [ValidatePattern('\A[A-Za-z0-9][A-Za-z0-9_.-]*\z')][string]$SourceContainer = 'seoul-startup-sim-db-1',
    [switch]$ConfirmOverwrite,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. (Join-Path $PSScriptRoot 'release_transport.ps1')

$runId = [guid]::NewGuid().ToString('N')
$name = "sss-data-$runId.dump"
$dump = Join-Path ([IO.Path]::GetTempPath()) $name
$sourcePath = "/tmp/$name"
$remotePath = "$RemoteDir/.restore-upload-$runId/source.dump"
$overwrite = if ($ConfirmOverwrite) { '1' } else { '0' }
$options = Get-SSHOptions $Key -DryRun:$DryRun
if ($ConfirmOverwrite) { Write-Warning 'A nonempty unmanaged target can be overwritten only after a fresh server-side backup. Managed servers are still refused.' }
if ($DryRun) {
    Write-Host "[DryRun] docker exec $SourceContainer pg_dump … -f $sourcePath; docker cp … '$dump'"
    Invoke-RemoteShell $options $Server 'load_data_server.sh' @('prepare', $RemoteDir, $runId, $overwrite) -DryRun
    Invoke-ReleaseUpload $options $Server $dump $remotePath -DryRun
    Invoke-RemoteShell $options $Server 'load_data_server.sh' @('restore', $RemoteDir, $runId, $overwrite) -DryRun
    return
}

$watch = [Diagnostics.Stopwatch]::StartNew()
try {
    Invoke-Checked docker @('exec', $SourceContainer, 'sh', '-ec', 'umask 077; export PGPASSWORD="$POSTGRES_PASSWORD"; exec pg_dump --no-password -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc --no-owner --no-acl -f "$1"', 'sh', $sourcePath)
    Invoke-Checked docker @('cp', "${SourceContainer}:$sourcePath", $dump)
    Write-Host ('Dump: {0:N1} MB, {1:N1}s' -f ((Get-Item -LiteralPath $dump).Length / 1MB), $watch.Elapsed.TotalSeconds)
    Invoke-RemoteShell $options $Server 'load_data_server.sh' @('prepare', $RemoteDir, $runId, $overwrite)
    try {
        Invoke-ReleaseUpload $options $Server $dump $remotePath
    } catch {
        try { Invoke-RemoteShell $options $Server 'load_data_server.sh' @('cleanup', $RemoteDir, $runId, $overwrite) }
        catch { Write-Warning "Could not clean the private remote temp directory for restore $runId." }
        throw
    }
    Invoke-RemoteShell $options $Server 'load_data_server.sh' @('restore', $RemoteDir, $runId, $overwrite)
    Write-Host ('Completed: {0:N1}s' -f $watch.Elapsed.TotalSeconds)
} finally {
    Remove-Item -LiteralPath $dump -Force -ErrorAction SilentlyContinue
    docker exec $SourceContainer rm -f -- $sourcePath | Out-Null
}
