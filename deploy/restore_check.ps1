#requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$DumpPath,
    [string]$DockerContext
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$dump = Get-Item -LiteralPath $DumpPath
if ($dump.PSIsContainer -or $dump.Length -eq 0) { throw 'Provide a non-empty custom-format dump file.' }

if (!$DockerContext) {
    $DockerContext = docker context show
    if ($LASTEXITCODE -ne 0) { throw 'Cannot determine the Docker context.' }
}
$endpoint = docker context inspect $DockerContext --format '{{.Endpoints.docker.Host}}'
if ($LASTEXITCODE -ne 0 -or $endpoint -cnotin @(
    'npipe:////./pipe/dockerDesktopLinuxEngine', 'npipe:////./pipe/docker_engine', 'unix:///var/run/docker.sock'
)) { throw 'Restore check requires a local Docker Engine endpoint.' }

function Invoke-Docker {
    docker --context $DockerContext @args
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed (exit $LASTEXITCODE)." }
}

$name = 'sss-restore-check-' + [guid]::NewGuid().ToString('N')
$container = $null
try {
    # Local only: no network, published ports, or host mounts. The image uses an anonymous data volume.
    $container = Invoke-Docker create --name $name --network none `
        -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_DB=seoul_startup_sim postgis/postgis:16-3.5
    Invoke-Docker start $container | Out-Null
    $timeout = [Diagnostics.Stopwatch]::StartNew()
    # The image's temporary initialization postmaster does not listen on TCP.
    do {
        docker --context $DockerContext exec $container pg_isready -q -h 127.0.0.1 -U postgres -d seoul_startup_sim
        if ($LASTEXITCODE -eq 0) { break }
        if ($timeout.Elapsed.TotalMinutes -ge 2) { throw 'Temporary PostGIS did not become ready.' }
        Start-Sleep -Seconds 1
    } while ($true)

    Invoke-Docker cp $dump.FullName "${container}:/tmp/sss-restore.dump"
    Invoke-Docker exec $container pg_restore -U postgres -d seoul_startup_sim `
        --clean --if-exists --no-owner --no-acl --exit-on-error /tmp/sss-restore.dump
    $sql = @'
SELECT 'SELECT ''trade_areas'' AS table_name, count(*) AS rows FROM public.trade_areas'
    || ' UNION ALL SELECT ''stores'', count(*) FROM public.stores'
    || string_agg(format(' UNION ALL SELECT %L, %s', table_name,
        CASE WHEN to_regclass(format('public.%I', table_name)) IS NULL THEN '0::bigint'
             ELSE format('(SELECT count(*) FROM public.%I)', table_name) END), '' ORDER BY position)
FROM (VALUES (1, 'users'), (2, 'games'), (3, 'game_records'), (4, 'posts')) AS t(position, table_name)
\gexec
SELECT CASE WHEN to_regclass('public.flyway_schema_history') IS NULL
    THEN 'SELECT ''0'' AS latest_flyway_version'
    ELSE 'SELECT COALESCE((SELECT version FROM public.flyway_schema_history'
        || ' WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1), ''0'') AS latest_flyway_version'
END
\gexec
'@

    $sql | docker --context $DockerContext exec -i $container psql -X -U postgres -d seoul_startup_sim -v ON_ERROR_STOP=1
    if ($LASTEXITCODE -ne 0) { throw 'Restored database verification query failed.' }
} finally {
    if ($container) { Invoke-Docker rm -f -v $container | Out-Null }
}
