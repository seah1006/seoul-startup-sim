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

function Invoke-ReleaseRemote([string[]]$Options, [string]$Server, [string]$Operation, [string]$RemoteDir,
    [string]$BaseUrl, [string]$Release, [string]$RemoteBundle, [switch]$DryRun) {
    # Entrypoints validate args. tr normalizes Windows native stdin's final CRLF too.
    $command = "tr -d '\r' | bash -s -- '$Operation' '$RemoteDir' '$BaseUrl' '$Release' '$RemoteBundle'"
    if ($DryRun) {
        Write-Host "[DryRun] ssh $(Format-SSHOptions $Options) $Server `"$command`" < deploy/release_server.sh"
        return
    }
    $scriptPath = Join-Path $PSScriptRoot 'release_server.sh'
    (Get-Content -LiteralPath $scriptPath -Raw) | & ssh @Options $Server $command
    if ($LASTEXITCODE -ne 0) { throw "Remote $Operation failed (ssh exit $LASTEXITCODE). Review the rollback result above; DB schema and data are not rolled back." }
}
