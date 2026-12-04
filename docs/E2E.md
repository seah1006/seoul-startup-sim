# 시연 흐름 E2E

## 로컬: 쓰기 시연 + 읽기 스모크

로컬 개발 PostgreSQL/PostGIS(`localhost:5433`)에 실제 상권 데이터가 준비되어 있어야 합니다. 백엔드를 평소처럼 기동하면 이 로컬 개발 DB에만 대기 중인 Flyway 마이그레이션이 자동 적용됩니다. 테스트마다 로컬에 게스트와 가게 기록이 남습니다.

공개 서버 DB의 스키마는 배포 스크립트를 통해서만 변경합니다.

PowerShell에서 워크트리의 `backend/`로 이동한 뒤, 아래의 `.env` 경로를 실제 설정 파일 경로로 바꿔 실행하세요. 기존 `.env`를 복사하거나 내용을 출력하지 않습니다.

```powershell
$envFile = 'C:\Users\my\dev\seoul-startup-sim\.env'
Get-Content $envFile | ForEach-Object {
  if ($_ -match '^(DB_URL|DB_USERNAME|DB_PASSWORD)=(.*)$') {
    [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2].Trim().Trim('"').Trim("'"), 'Process')
  }
}
$env:SERVER_PORT = '8081'
.\gradlew.bat --no-daemon bootRun
```

별도 PowerShell의 `frontend/`에서 Vite를 띄웁니다. `VITE_USE_MOCK=false`를 설정하면 `/api`와 `/share`가 기존 Vite 설정을 통해 `localhost:8081`로 연결됩니다. 지도 클릭 검증을 위해 실행 전에 로컬 Vite 주소가 등록된 `VITE_KAKAO_JS_KEY`를 환경 변수로 설정하세요.

```powershell
$env:npm_config_script_shell = (Get-Command pwsh).Source
npm ci
npx playwright install chromium
$env:VITE_USE_MOCK = 'false'
npm run dev
```

다른 PowerShell의 `frontend/`에서 실행합니다. `BASE_URL`의 기본값은 `http://localhost:5173`입니다. 기본 시연은 카카오 지도에서 위치를 클릭합니다. 지도 키가 없다면 `$env:E2E_MAP_CLICK = '0'`으로 지도 클릭 대신 앱의 상권 중심점 선택 버튼을 검증할 수 있습니다.

```powershell
$env:npm_config_script_shell = (Get-Command pwsh).Source
npm run e2e
```

쓰기 시연은 `BASE_URL`과 Vite의 `VITE_API_TARGET`이 모두 루프백일 때만 실행합니다. 프록시 주소를 바꾸면 Vite와 Playwright를 실행하는 두 PowerShell에서 동일한 `VITE_API_TARGET`을 설정하세요. 기본 개발 모드의 Vite `.env` 파일도 검사합니다. 끝나면 백엔드와 Vite를 시작한 PowerShell에서 각각 Ctrl+C로 종료합니다.

## 공개 서버: 읽기 스모크만 실행

Chromium을 설치한 `frontend/`에서 실행합니다. 홈·랭킹·커뮤니티 목록·상권 지도 GeoJSON·DB 헬스만 읽습니다. 게스트 생성이나 게시글 조회수 갱신을 피하기 위해 창업 화면과 게시글 상세는 열지 않습니다. 스모크는 브라우저의 쓰기 요청을 차단합니다.

```powershell
$env:npm_config_script_shell = (Get-Command pwsh).Source
$env:BASE_URL = 'https://sss-158-180-72-47.sslip.io'
npm run e2e:smoke
Remove-Item Env:BASE_URL
```
