# Shared transport for deploy_server.ps1 and rollback_server.ps1. No remote command runs in DryRun.
function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed (exit $LASTEXITCODE)." }
}

function Get-SSHOptions([string]$Key, [switch]$DryRun) {
    if (!$DryRun) {
        $item = Get-Item -LiteralPath $Key
        if ($item.PSIsContainer) { throw 'Key must be a private key file path.' }
        $Key = $item.FullName
    }
    @('-i', $Key, '-o', 'BatchMode=yes', '-o', 'IdentitiesOnly=yes', '-o', 'StrictHostKeyChecking=yes', '-o', 'ConnectTimeout=15')
}

function Format-SSHOptions([string[]]$Options) {
    '-i <SSH_KEY> ' + ($Options[2..($Options.Count - 1)] -join ' ')
}

function Invoke-ReleaseUpload([string[]]$Options, [string]$Server, [string]$Bundle, [string]$RemoteBundle, [switch]$DryRun) {
    if ($DryRun) {
        Write-Host "[DryRun] scp $(Format-SSHOptions $Options) '$Bundle' '${Server}:$RemoteBundle'"
        return
    }
    Invoke-Checked scp ($Options + @('-q', $Bundle, "${Server}:$RemoteBundle"))
}

function Invoke-RemoteShell([string[]]$Options, [string]$Server, [string]$ScriptName, [string[]]$Arguments, [switch]$DryRun) {
    # Entrypoints validate args. tr normalizes Windows native stdin's final CRLF too.
    $quoted = ($Arguments | ForEach-Object { "'$_'" }) -join ' '
    $command = "tr -d '\r' | bash -s -- $quoted"
    if ($DryRun) {
        Write-Host "[DryRun] ssh $(Format-SSHOptions $Options) $Server `"$command`" < deploy/$ScriptName"
        return
    }
    $scriptPath = Join-Path $PSScriptRoot $ScriptName
    (Get-Content -LiteralPath $scriptPath -Raw) | & ssh @Options $Server $command
    if ($LASTEXITCODE -ne 0) { throw "Remote $ScriptName failed (ssh exit $LASTEXITCODE). Review the remote result above." }
}

function Assert-ExtraProbeUrls([string[]]$Urls) {
    foreach ($url in $Urls) {
        if ($url -cnotmatch '\Ahttps?://[A-Za-z0-9][A-Za-z0-9.-]*(?::([0-9]{1,5}))?(?:/[A-Za-z0-9._~/%+-]*)?\z' -or
                ($Matches[1] -and ([int]$Matches[1] -lt 1 -or [int]$Matches[1] -gt 65535))) {
            throw '추가 헬스 확인 URL의 형식이나 포트가 올바르지 않습니다.'
        }
    }
}

function Invoke-ReleaseRemote([string[]]$Options, [string]$Server, [string]$Operation, [string]$RemoteDir,
    [string]$BaseUrl, [string]$Release, [string]$RemoteBundle, [string[]]$ExtraProbeUrl, [switch]$DryRun) {
    Invoke-RemoteShell $Options $Server 'release_server.sh' (@($Operation, $RemoteDir, $BaseUrl, $Release, $RemoteBundle) + $ExtraProbeUrl) -DryRun:$DryRun
}
