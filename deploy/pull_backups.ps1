#requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9.-]*$')][string]$Server,
    [Parameter(Mandatory)][string]$Key
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$Key = (Get-Item -LiteralPath $Key).FullName
$backupDir = Join-Path $env:USERPROFILE '.sss-deploy/backups'
[IO.Directory]::CreateDirectory($backupDir) | Out-Null
$namePattern = '^sss-[0-9]{8}\.dump\z'
$options = @('-i', $Key, '-o', 'BatchMode=yes', '-o', 'IdentitiesOnly=yes', '-o', 'StrictHostKeyChecking=yes', '-o', 'ConnectTimeout=15')
function Test-DumpHeader([string]$FilePath) {
    $stream = [IO.File]::OpenRead($FilePath)
    try {
        $header = [byte[]]::new(5)
        return ($stream.Read($header, 0, $header.Length) -eq $header.Length -and
            [Text.Encoding]::ASCII.GetString($header) -ceq 'PGDMP')
    } finally { $stream.Dispose() }
}

$lock = [IO.File]::Open((Join-Path $backupDir '.pull.lock'), 'OpenOrCreate', 'Write', 'None')
try {
    $failurePattern = '^\[[0-9-]{10} [0-9:]{8} [A-Z0-9+:-]+\] FAILED \(exit=[0-9]+\)$'
    $remoteList = @'
cd "$HOME/sss/backups" || exit
find . -maxdepth 1 -type f -size +0c -name 'sss-????????.dump' -printf '%f\n' || exit
if test -r backup.log; then grep -E '^\[[0-9-]{10} [0-9:]{8} [A-Z0-9+:-]+\] FAILED \(exit=[0-9]+\)$' backup.log | tail -n 1; fi
'@

    $remoteList = $remoteList -replace "`r`n", "`n"
    $listed = @(ssh @options $Server $remoteList)
    if ($LASTEXITCODE -ne 0) { throw "Cannot list server backups (ssh exit $LASTEXITCODE)." }
    $recent = @($listed | Where-Object { $_ -cmatch $namePattern } | Sort-Object -Descending | Select-Object -First 7)
    $lastFailure = $listed | Where-Object { $_ -cmatch $failurePattern } | Select-Object -Last 1
    if ($lastFailure) { Write-Host "Last server backup failure (may be historical): $lastFailure" }
    else { Write-Host 'No FAILED entry found in the server backup log.' }
    foreach ($name in $recent) {
        $destination = Join-Path $backupDir $name
        if ((Test-Path -LiteralPath $destination -PathType Leaf) -and (Test-DumpHeader $destination)) { continue }
        $partial = Join-Path $backupDir ('.pull-' + [guid]::NewGuid().ToString('N') + '.part')
        try {
            scp @options "${Server}:sss/backups/$name" $partial
            if ($LASTEXITCODE -ne 0) { throw "Cannot download $name (scp exit $LASTEXITCODE)." }
            if (!(Test-DumpHeader $partial)) { throw "Invalid custom dump header: $name" }
            [IO.File]::Move($partial, $destination, $true)
            Write-Host "Downloaded: $name"
        } finally {
            if ([IO.File]::Exists($partial)) { [IO.File]::Delete($partial) }
        }
    }
    Get-ChildItem -LiteralPath $backupDir -File | Where-Object {
        $_.Name -cmatch $namePattern -and !$_.LinkType -and $_.Length -gt 0
    } | Sort-Object Name -Descending | Select-Object -Skip 14 | ForEach-Object {
        Remove-Item -LiteralPath $_.FullName
        Write-Host "Removed old local backup: $($_.Name)"
    }
    $kst = [DateTimeOffset]::UtcNow.ToOffset([TimeSpan]::FromHours(9)).Date
    $today = $kst.ToString('yyyyMMdd', [Globalization.CultureInfo]::InvariantCulture)
    $yesterday = $kst.AddDays(-1).ToString('yyyyMMdd', [Globalization.CultureInfo]::InvariantCulture)
    $latest = if ($recent.Count -gt 0) { $recent[0] } else { '(none)' }
    if ($latest -cnotin @("sss-$today.dump", "sss-$yesterday.dump")) {
        throw "Stale server backup: latest=$latest; expected a completed dump for $today or $yesterday (KST). Check ~/sss/backups/backup.log."
    }
    Write-Host "Server backups checked: $($recent.Count); latest: $latest (KST)"
} finally { $lock.Dispose() }
