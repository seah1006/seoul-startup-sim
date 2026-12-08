#requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidatePattern('\A[A-Za-z0-9_][A-Za-z0-9_.-]*@[A-Za-z0-9][A-Za-z0-9.-]*\z')][string]$Server,
    [Parameter(Mandatory)][string]$Key,
    [ValidatePattern('\A[A-Za-z0-9_-]+\z')][string]$RemoteDir = 'sss',
    [ValidatePattern('\Ahttps://[A-Za-z0-9][A-Za-z0-9.-]*(?::[0-9]{1,5})?/?\z')][string]$BaseUrl = 'https://sss-158-180-72-47.sslip.io',
    [switch]$StageOnly,
    [switch]$Force,
    [switch]$Smoke,
    # 사용자 서버의 공유 Caddy 대상 기본값은 임의 지정.
    [AllowEmptyCollection()][string[]]$ExtraProbeUrl = @('https://hoga-158-180-72-47.sslip.io/healthz'),
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. (Join-Path $PSScriptRoot 'release_transport.ps1')
Assert-ExtraProbeUrls $ExtraProbeUrl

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
    Write-Host '[DryRun] 번들에 프런트 릴리스 SHA를 기록하고, 커밋에 카카오 V18이 있으면 기능 표식을 추가합니다.'
    Write-Host "[DryRun] tar -czf '$bundle' -C '$work' app.jar frontend/dist docker-compose.serve.yml Caddyfile backup_server.sh [release-features]"
    Invoke-ReleaseUpload $options $Server $bundle $remoteBundle -DryRun
    Invoke-ReleaseRemote $options $Server $operation $RemoteDir $BaseUrl $commit $remoteBundle -ExtraProbeUrl $ExtraProbeUrl -DryRun
    if ($StageOnly) {
        Write-Host '[DryRun] Remote: only DB starts on a fresh server.'
    } else {
        Write-Host "[DryRun] 원격: 필요시 legacy 보관 및 배포 백업 후 app/Caddy만 재생성합니다. 원격 루프백 Caddy($BaseUrl)의 DB 헬스, 홈, 프런트 릴리스 SHA와 앱 기동 로그를 확인합니다. 실패하면 DB 호환성을 확인한 뒤에만 이전 릴리스를 복구합니다."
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
    # Caddy의 /srv로 마운트되는 복사본에만 SHA를 쓴다. 파일명은 임의 지정.
    Set-Content -LiteralPath (Join-Path $work 'frontend/dist/release-id.txt') -Value $commit -Encoding ascii -NoNewline
    $bundleFiles = @('app.jar', 'frontend/dist', 'docker-compose.serve.yml', 'Caddyfile', 'backup_server.sh')
    # 기능 표식 파일명과 값은 임의 지정. 빌드 후 작업트리가 아니라 해당 커밋의 V18을 확인한다.
    $migration = git -C $root ls-tree --name-only $commit -- 'backend/src/main/resources/db/migration/V18__kakao_login_consent.sql'
    if ($LASTEXITCODE -ne 0) { throw '커밋의 카카오 로그인 마이그레이션을 확인하지 못했습니다. 업로드하지 않습니다.' }
    if ($migration) {
        Set-Content -LiteralPath (Join-Path $work 'release-features') -Value "kakao-login`n" -Encoding ascii -NoNewline
        $bundleFiles += 'release-features'
    }
    Invoke-Checked tar (@('-czf', $bundle, '-C', $work) + $bundleFiles)
    Invoke-ReleaseUpload $options $Server $bundle $remoteBundle
    Invoke-ReleaseRemote $options $Server $operation $RemoteDir $BaseUrl $commit $remoteBundle -ExtraProbeUrl $ExtraProbeUrl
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
