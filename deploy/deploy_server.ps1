#requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidatePattern('\A[A-Za-z0-9_][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9.-]*\z')][string]$Server,
    [Parameter(Mandatory)][string]$Key,
    [ValidatePattern('\A[A-Za-z0-9_-]+\z')][string]$RemoteDir = 'sss',
    [ValidatePattern('\Ahttps://[A-Za-z0-9][A-Za-z0-9.-]*(?::[0-9]{1,5})?/?\z')][string]$BaseUrl = 'https://sss-158-180-72-47.sslip.io',
    [switch]$StageOnly,
    [switch]$Force,
    [switch]$Smoke,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. (Join-Path $PSScriptRoot 'release_transport.ps1')

if ($StageOnly -and $Smoke) { throw 'Smoke cannot run with StageOnly because the app is not started.' }
$BaseUrl = $BaseUrl.TrimEnd('/')
$root = Split-Path $PSScriptRoot -Parent
$stageId = [guid]::NewGuid().ToString('N')
$work = Join-Path ([IO.Path]::GetTempPath()) "sss-deploy-$stageId"
$bundle = Join-Path $work 'release.tgz'
$remoteBundle = "/tmp/sss-deploy-$stageId.tgz"
$operation = if ($StageOnly) { 'stage' } else { 'deploy' }

function Assert-Preflight([string]$Problem) {
    if ($Force) { Write-Warning "-Force bypass: $Problem"; return }
    if ($DryRun) { Write-Warning "A real run would stop: $Problem Fix it or use -Force only after reviewing the risk."; return }
    throw "$Problem Fix it or rerun with -Force only after reviewing the risk."
}

function Get-Commit([string]$Ref) {
    $value = git -C $root rev-parse --verify --quiet "$Ref^{commit}"
    if ($LASTEXITCODE -ne 0 -or $value -cnotmatch '^[a-f0-9]{40}$') { return $null }
    return $value
}

function Get-CIProblem([string]$Commit) {
    $endpoint = "https://api.github.com/repos/seah1006/seoul-startup-sim/actions/runs?head_sha=$Commit&branch=main&event=push&per_page=100"
    try {
        $data = Invoke-RestMethod -Uri $endpoint -Headers @{
            Accept = 'application/vnd.github+json'
            'X-GitHub-Api-Version' = '2022-11-28'
        } -TimeoutSec 15
    } catch {
        return 'GitHub Actions public API is unavailable (network, API error or rate limit). CI could not be verified.'
    }
    $run = $data.workflow_runs | Where-Object {
        $_.path -ceq '.github/workflows/ci.yml' -and $_.head_sha -ceq $Commit -and
        $_.head_branch -ceq 'main' -and $_.event -ceq 'push'
    } | Sort-Object -Property @{Expression = { [long]$_.id }; Descending = $true} | Select-Object -First 1
    if (!$run) { return "No main push CI run found for $Commit." }
    if ($run.status -cne 'completed' -or $run.conclusion -cne 'success') {
        return "CI for $Commit is not successful (run $($run.id): $($run.status)/$($run.conclusion))."
    }
    Write-Host "CI succeeded (main push, run $($run.id))."
}

$commit = Get-Commit 'HEAD'
if (!$commit) { throw 'Cannot resolve local HEAD.' }
$dirty = git -C $root status --porcelain=v1 --untracked-files=all
if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect worktree status.' }
if ($dirty) { Assert-Preflight 'The worktree is not clean; do not label unpublished changes with a committed SHA.' }
if ($DryRun) {
    Write-Host '[DryRun] git fetch --no-tags origin +refs/heads/main:refs/remotes/origin/main (not executed)'
} else {
    git -C $root -c http.lowSpeedLimit=1 -c http.lowSpeedTime=15 fetch --no-tags origin '+refs/heads/main:refs/remotes/origin/main'
    if ($LASTEXITCODE -ne 0) { Assert-Preflight 'Could not refresh origin/main; latest main cannot be verified.' }
}
$main = Get-Commit 'refs/remotes/origin/main'
if ($commit -cne $main) { Assert-Preflight "HEAD $commit differs from origin/main $main." }
if ($DryRun) {
    Write-Host "[DryRun] GET https://api.github.com/repos/seah1006/seoul-startup-sim/actions/runs?head_sha=$commit&branch=main&event=push&per_page=100 (no token; not executed)"
} else {
    $problem = Get-CIProblem $commit
    if ($problem) { Assert-Preflight $problem }
}

$options = Get-SSHOptions $Key -DryRun:$DryRun
if ($DryRun) {
    Write-Host '[DryRun] backend: .\gradlew.bat --no-daemon bootJar --offline'
    Write-Host '[DryRun] frontend: npm ci; VITE_USE_MOCK=false npm run build'
    Write-Host "[DryRun] tar -czf '$bundle' -C '$work' app.jar frontend/dist docker-compose.serve.yml Caddyfile backup_server.sh"
    Invoke-ReleaseUpload $options $Server $bundle $remoteBundle -DryRun
    Invoke-ReleaseRemote $options $Server $operation $RemoteDir $BaseUrl $commit $remoteBundle -DryRun
    if ($StageOnly) {
        Write-Host '[DryRun] Remote: only DB starts on a fresh server.'
    } else {
        Write-Host "[DryRun] Remote: snapshot legacy if needed; bash backup_server.sh --deploy $commit; recreate app/Caddy only; verify startup log, $BaseUrl/api/health/db and $BaseUrl/; restore previous app/Caddy on failure."
    }
    if ($Smoke) { Write-Host "[DryRun] frontend: BASE_URL=$BaseUrl npm run e2e:smoke" }
    return
}

try {
    Push-Location (Join-Path $root 'backend')
    try { Invoke-Checked '.\gradlew.bat' @('--no-daemon', 'bootJar', '--offline') } finally { Pop-Location }
    Push-Location (Join-Path $root 'frontend')
    $previousMock = $env:VITE_USE_MOCK
    try {
        $env:VITE_USE_MOCK = 'false'
        Invoke-Checked npm @('ci')
        Invoke-Checked npm @('run', 'build')
    } finally { $env:VITE_USE_MOCK = $previousMock; Pop-Location }

    if ((Get-Commit 'HEAD') -cne $commit) { throw 'HEAD changed during build. Nothing was uploaded.' }
    $dirty = git -C $root status --porcelain=v1 --untracked-files=all
    if ($LASTEXITCODE -ne 0) { throw 'Cannot recheck worktree status; nothing was uploaded.' }
    if ($dirty) { Assert-Preflight 'Worktree is not clean after build; nothing has been uploaded yet.' }
    $jar = @(Get-ChildItem -File "$root/backend/build/libs/*.jar" | Where-Object Name -NotLike '*-plain.jar')
    if ($jar.Count -ne 1) { throw 'Expected exactly one bootJar. Clean backend/build and retry.' }
    New-Item -ItemType Directory -Path (Join-Path $work 'frontend') -Force | Out-Null
    Copy-Item -LiteralPath $jar[0].FullName -Destination (Join-Path $work 'app.jar')
    Copy-Item -LiteralPath "$root/frontend/dist" -Destination (Join-Path $work 'frontend') -Recurse
    foreach ($file in @('docker-compose.serve.yml', 'Caddyfile', 'backup_server.sh')) {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot $file) -Destination $work
    }
    Invoke-Checked tar @('-czf', $bundle, '-C', $work, 'app.jar', 'frontend/dist', 'docker-compose.serve.yml', 'Caddyfile', 'backup_server.sh')
    Invoke-ReleaseUpload $options $Server $bundle $remoteBundle
    Invoke-ReleaseRemote $options $Server $operation $RemoteDir $BaseUrl $commit $remoteBundle
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}

if ($Smoke) {
    Push-Location (Join-Path $root 'frontend')
    $oldBaseUrl = $env:BASE_URL
    try {
        $env:BASE_URL = $BaseUrl
        Invoke-Checked npm @('run', 'e2e:smoke')
    } catch {
        throw 'Read-only E2E smoke failed after deployment was verified and activated. No automatic rollback was attempted; inspect the failure and use rollback_server.ps1 if appropriate.'
    } finally { $env:BASE_URL = $oldBaseUrl; Pop-Location }
}
