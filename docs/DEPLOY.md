# 공개 배포 (Oracle E2.1.Micro 1GB)

서버에서는 빌드하지 않는다. 집 PC의 PowerShell 7, Java 25, Node로 jar/dist를 만들어 SSH/SCP로 전송한다. GitHub에는 서버 SSH 키를 맡기지 않는다.

## 최초 설치
1. Ubuntu 24.04 Minimal, AMD E2.1.Micro, 공개 IPv4/SSH 키. OCI 보안 목록 TCP 80/443 허용.
2. `deploy/server_setup.sh` 전송 후 `bash server_setup.sh`. 서울 시간대/2GB swap/Docker/iptables를 설치한다. 재접속한다.
3. 서버 `~/sss`를 만들고 `deploy/.env.serve.example`을 `.env`로 복사해 강한 DB/관리자 비밀번호, `SITE_ADDRESS=sss-<IP 대시>.sslip.io`를 채운다. `chmod 600 .env`. `.env`는 전송/커밋하지 않는다.
4. PC `frontend/.env.local`에 카카오 JS 키 설정. 카카오 플랫폼에 HTTPS 공개 도메인 등록. 키는 빌드 시 브라우저 번들에 포함되는 공개 JS 키만 사용한다.
5. `pwsh deploy/deploy_server.ps1 -Server ubuntu@<IP> -Key <SSH키> -StageOnly`: PC에서 사전 검사와 빌드를 하고, 빈 서버의 `~/sss/.bootstrap/`에 초기 파일을 한 번에 놓아 DB만 기동한다. Ubuntu에 `python3`가 필요하다. 기존 배포 파일·`sss` 컨테이너 또는 Compose가 해석한 DB 볼륨(기본 `sss_db_data`)이 있으면 파일 이동 전에 중단한다. DB 시작 중 실패한 첫 설치는 **같은 SHA**로 다시 실행한다. 이 경우 기존 `.bootstrap`과 해당 시도가 붙인 표식이 일치하는 DB 볼륨만 재사용하며, DB 볼륨을 삭제하지 않는다.
6. `pwsh deploy/load_data.ps1 -Server ubuntu@<IP> -Key <SSH키>`: PC 원본 DB를 읽기 덤프하고, 서버의 기존 DB 컨테이너에만 복원한 뒤 앱/프록시를 시작한다. **복원 전에 앱을 시작하지 않는다.** Flyway 이력도 함께 복원한 뒤 앱이 필요한 마이그레이션을 적용한다. 기본 복원은 시스템과 PostGIS 등 확장 소유 객체를 제외한 테이블에 행이 하나라도 있으면 거부한다. 따라서 회원이 없어도 운영 데이터·참조 데이터·Flyway 이력이 있으면 빈 DB 취급하지 않는다.
7. 공개 HTTPS, `/api/health/db`, 지도/리포트/게임/게시판/관리자 로그인 확인. Caddy 자동 인증서에 TCP 80/443 및 정상 DNS가 필요하다.

카카오 로그인 배포 전 카카오 Developers 콘솔에서 **카카오 로그인**을 활성화하고 Redirect URI로 `https://<공개 주소>/auth/kakao/callback`을 등록한다. **OpenID Connect도 반드시 활성화한다. 켜지 않으면 카카오 전용 회원이 재인증을 완료할 수 없어 탈퇴할 수 없다.** REST API 키·클라이언트 시크릿은 서버 `.env`의 `KAKAO_REST_API_KEY`·`KAKAO_CLIENT_SECRET`에만 두고, `KAKAO_REDIRECT_URI`에 등록한 주소를 지정한다. 약관·개인정보처리방침의 운영 연락처는 `LEGAL_CONTACT_NAME`·`LEGAL_CONTACT_EMAIL`로 설정한다.

## 코드 변경
```powershell
# 일반 배포: main 갱신 및 GitHub Actions CI 성공 후, 저장소 루트에서
pwsh -NoProfile -File .\deploy\deploy_server.ps1 -Server $server -Key $key -DryRun -Smoke
pwsh -NoProfile -File .\deploy\deploy_server.ps1 -Server $server -Key $key -Smoke
```

1. 깨끗한 작업트리인지 확인하고 `origin/main`을 갱신한다. `HEAD`가 `origin/main`과 일치하며 해당 SHA에 대한 최신 `main` push의 `CI`(`.github/workflows/ci.yml`)가 `completed/success`인지 GitHub 공개 API에서 확인한다. PR·작업 브랜치의 성공은 대신 쓸 수 없다. 토큰은 쓰지 않는다. 네트워크 오류·API 한도·CI 없음/실패/진행 중이면 중단한다. `-Force`는 이 사전 검사만 경고와 함께 우회한다. 백업·헬스 확인·롤백은 우회하지 못한다. 작업트리가 더러우면 SHA가 실제 배포 내용과 다를 수 있으므로 그대로 우회하는 것은 권장하지 않는다.
2. PC에서 `bootJar`, `npm ci`, `VITE_USE_MOCK=false npm run build`를 실행한다. 앱·프런트·Compose·Caddy 설정·백업 스크립트를 임시 묶음으로 올린다. 묶음의 `frontend/dist/release-id.txt`에는 줄바꿈 없이 40자리 커밋 SHA를 넣는다. 커밋에 `V18__kakao_login_consent.sql`이 있으면 `release-features`에 `kakao-login`을 넣는다(두 파일명과 기능 표식은 임의 지정). 서버 `.env`는 읽기만 하며 묶음에 포함하거나 덮어쓰지 않는다. 비대화형 SSH에 사용할 키 또는 에이전트와 사전 확인된 호스트 키가 필요하다.
3. 첫 일반 배포면 대상 서버의 Caddy로 기존 사이트를 확인한 뒤, `~/sss`(새 설치는 `.bootstrap/`)의 기존 jar/dist/Compose/Caddyfile을 `releases/legacy`로 복사한다. 원래 파일과 DB는 그대로 둔다. 기존 사이트가 죽어 있거나 파일이 없으면 기존 상태를 먼저 확인·복구한다. 첫 전환 전 `docker compose up --help`에 `--wait`/`--wait-timeout`이 있는지 확인하고, 디스크에 기존 파일 복사, 신규 릴리스, 새 DB 덤프 공간이 모두 있는지 확인한다.
4. 번들 속 `backup_server.sh --deploy <전체 SHA>`로 배포 직전 `pg_dump -Fc`를 생성한다. 실패하면 기존 서비스는 재기동하지 않는다. 배포 백업은 `~/sss/backups/deploy/sss-deploy-<KST 시각>-<SHA>.dump`, 최근 완료 **3개(임의 지정)**다. 일일 크론 백업·PC의 일일 백업 내려받기와 별개이며 같은 백업 잠금을 사용한다. 크론 백업 시간과 겹치면 완료를 기다린 뒤 재시도한다. 상세 백업 오류는 `~/sss/backups/backup.log`를 확인한다.
5. `~/sss/releases/<전체 SHA>/`에서 앱과 Caddy만 재생성한다. Compose 프로젝트 `sss`, 기존 DB 컨테이너·볼륨·네트워크는 그대로다. 서비스 재생성 중에는 잠깐 오류가 날 수 있다. Spring Boot 기동 완료 로그와 `/api/health/db`, `/`의 정확한 HTTP 200을 확인한다. `curl --resolve`로 공개 URL의 호스트명과 TLS 검증을 그대로 쓰되 DNS·HTTP 프록시를 우회하여 **배포 대상 서버 자신의 Caddy**(`127.0.0.1`, 임의 지정)에 연결한다. `/release-id.txt`도 HTTP 200이며 본문이 활성화할 SHA와 바이트 단위로 같아야 한다. 파일이 없어서 SPA의 `index.html`이 HTTP 200으로 응답해도 실패한다. 표식 도입 전 기존 릴리스는 경고하고 SHA 대조만 생략한다. `-BaseUrl` 기본값은 기존 공개 HTTPS 주소다. 다른 서버라면 그 Caddy에 구성된 실제 호스트와 포트를 명시한다. 이 확인은 외부 DNS·방화벽 도달성을 검증하지 않으므로 필요하면 PC의 `-Smoke`로 따로 확인한다.
   - 배포·수동 롤백의 `-ExtraProbeUrl`에 같은 Caddy의 다른 서비스 헬스 URL을 배열로 지정할 수 있다. 기본값은 사용자 서버의 `https://hoga-158-180-72-47.sslip.io/healthz`(임의 지정)다. 다른 서버는 자신의 URL을 지정하거나, 대상이 없으면 `-ExtraProbeUrl @()`을 쓴다. HTTP(S) 호스트·선택 포트·경로만 허용한다(인증 정보·쿼리·프래그먼트 불가). 전환 전 루프백으로 각 URL을 최대 **3회(임의 지정)** 확인한다. 전환 전 200이던 URL은 배포·수동 롤백·그 작업의 자동 복구 뒤에도 주 사이트와 같은 재시도 한도(최대 12회, 간격 5초) 내에 200이어야 한다. 전환 전 재시도 간격도 5초다. 응답 본문은 대조하지 않으며, 전환 전부터 200이 아니던 URL은 경고만 남긴다. 이 확인은 다른 서비스의 컨테이너나 설정을 변경하지 않는다.
6. 성공하면 `~/sss/current`에 현재, 직전 릴리스 ID를 순서대로 원자적으로 기록한다. 이 파일은 심볼릭 링크가 아니라 운영 기록이다. 새 릴리스가 `current`에 이미 기록됐으면 이후 중단되더라도 해당 전환을 되돌리거나 릴리스를 삭제하지 않는다. Compose는 선택한 절대 릴리스 경로와 루트 `.env`를 사용한다. 릴리스는 최근 **3개(임의 지정)** 이내로 정리하되 현재·직전은 우선 보존한다. 첫 레거시 사본도 개수에 포함한다. 루트에 남은 레거시 파일은 이후 배포에 사용되지 않는다.
7. `-Smoke`는 검증 완료 후 PC에서 `BASE_URL`을 지정해 `npm run e2e:smoke`만 실행한다(읽기 전용). 사전에 `frontend`에서 `npx playwright install chromium`이 필요하다. 이 선택 검사가 실패하면 배포가 유지되고 명령은 실패로 종료한다. Playwright나 지도 설정도 원인일 수 있으므로 아래 절차로 필요할 때만 롤백한다.

`-DryRun`은 로컬 커밋·작업트리만 읽고, 네트워크 호출/빌드/SSH/SCP와 예정된 원격 셸을 출력한다. 성공한 CI나 실제 서버 동작을 보증하지 않는다. 공통 운영값은 SSH 연결/CI 요청 대기 **15초**, Compose 기동 대기 앱 **300초**·Caddy **60초**·초기 DB **120초**, HTTP 경로별 **최대 12회**(회당 **5초**, 재시도 간 **5초**), 앱 로그 최근 **300줄**로 모두 임의 지정이다.

### 자동·수동 롤백

- 기동 또는 필수 확인이 실패하면 이전 릴리스의 앱·프런트·Compose·Caddy 설정으로 자동 복구하고 같은 확인을 수행한다. 복구가 성공해도 원래 명령은 실패로 끝난다. 자동 복구까지 실패하면 두 릴리스를 보존하고 경고한다. 이때 `current`는 마지막으로 검증된 기록이지 현재 실제 컨테이너를 보증하지 않는다. 서버 SSH 단절로 원격 상태를 받지 못했거나 호스트가 중단됐다면 다시 배포하기 전에 `current`, `sss` 컨테이너와 공개 헬스를 확인한다. 원격 스크립트가 시작되지 않았거나 강제 종료된 경우 `/tmp/sss-deploy-*.tgz`가 남을 수 있다. 다음 실행은 배포 잠금 아래에서 중단된 `.incoming.*`·임시 기록을 정리하고, `current` 없이 남은 `legacy`는 기존 jar/dist/설정과 일치할 때만 다시 사용한다.
- 수동 롤백도 앱과 Caddy만 재생성하고 같은 확인을 수행한다. 인수 없이 실행하면 마지막 활성화 직전 릴리스, `-Commit`으로 전체 SHA 또는 최초 스냅샷 `legacy`를 지정하면 해당 보존본으로 이동한다. 수동 롤백 후에는 방금 떠난 릴리스가 새 직전이다. 보존된 동일 SHA를 다시 활성화하려면 배포가 아니라 수동 롤백의 `-Commit`을 사용한다.
- 자동 복구와 수동 롤백에서 카카오 로그인 지원 표식이 없는 릴리스(표식 없는 `legacy` 포함)로 갈 때는 실행 중이거나 재시작 중인 현재 앱만 먼저 멈춘 뒤 DB를 읽기 전용으로 확인한다. 비밀번호 유무와 무관하게 활성(`deleted_at IS NULL`) `MEMBER` 중 `kakao_id IS NOT NULL`인 회원이 한 명이라도 있으면 거부한다. 구버전은 탈퇴해도 카카오 ID를 비우지 않으므로 유일성 제약 때문에 같은 카카오로 재가입할 수 없다. `kakao_id` 컬럼이 없거나 해당 회원이 없으면 검사에서 차단하지 않는다. 조회 실패도 거부한다. 가드가 전환을 거부하거나 대상 릴리스 활성화가 실패하면, 가드가 중지한 동일 앱 컨테이너가 남아 있는 경우 다시 시작해 기존 사이트를 확인한다. 컨테이너가 없거나 존재 여부를 확인할 수 없으면 경고하고, 앱 재시작 또는 기존 사이트 확인 실패는 `CRITICAL`로 기록한다. 카카오 지원 릴리스로 갈 때는 앱을 미리 멈추지 않는다. 우회 옵션은 없으므로 거부되면 카카오 호환 패치로 전진 복구한다.
- **DB의 Flyway 이력, 스키마, 데이터는 자동·수동 롤백 모두 되돌리지 않는다.** 카카오 연결 회원 검사는 다른 마이그레이션의 호환성을 보장하지 않는다. DB 복구는 백업과 이후 변경분 손실을 검토한 뒤 별도 운영 결정으로 한다. `load_data.ps1`은 최초 데이터 설치 전용이며 운영 롤백에 쓰면 안 된다.

```powershell
pwsh -NoProfile -File .\deploy\rollback_server.ps1 -Server $server -Key $key -DryRun
pwsh -NoProfile -File .\deploy\rollback_server.ps1 -Server $server -Key $key
# 필요할 때만: 위 명령에 -Commit <보존본의 40자리 SHA 또는 legacy> 추가
```

### 롤백 후 기능 호환 확인

- `/api/health/db` 200과 Flyway 기동 로그는 앱이 DB에 연결됨을 보여줄 뿐, 기능 호환을 보장하지 않는다.
- 카카오 로그인을 지원하는 릴리스에서는 비밀번호 로그인과 별개로 카카오 로그인·기존 회원 연동·게스트 전환을 각각 확인한다. 롤백 가드는 실행 시점에 존재하는 활성 카카오 연결 회원을 보호하기 위한 검사이며, 실제 로그인 동작을 검증하지는 않는다.
- 홈·지도·랭킹·커뮤니티 목록을 읽기 스모크로 확인하고, 테스트 계정으로 기존 게임/게시글 조회, 가입·동의, 관리자 접속과 적용된 보안 헤더·공개 `/actuator` 차단도 확인한다. 지원이 빠진 기능이나 보안 설정이 있으면 오래 유지하지 말고 호환 패치로 전진 복구한다. 운영 DB를 되돌리거나 계정에 임의 비밀번호를 부여하지 않는다.

## 분기 데이터 갱신

1. PC에서 분기 자료를 수집·검증한다. 공개 서버 수집 스케줄은 꺼져 있다.
2. 운영 DB를 백업하고 필요한 분기에 대해 관리자 백필로 참조 데이터를 갱신한다. 적용 전후 대상 분기, 행 수, 기존 사용자와 게임 기록 보존 여부를 확인한다. 백필에는 별도 외부 키와 충분한 메모리가 필요하므로 1GB 운영 서버의 대규모 수집은 피한다.
3. `load_data.ps1`을 분기 갱신에 사용하지 않는다. `~/sss/current`가 있는 관리형 서버에서는 `-ConfirmOverwrite`를 붙여도 중단한다. 승인된 **비관리형** 유지보수 대상에 데이터가 이미 있으면 `-ConfirmOverwrite`를 명시해야 한다. 앱/프록시를 중지해 재확인하고 `~/sss/backups/restore/`에 새 DB 덤프가 성공한 경우에만 단일 트랜잭션으로 `pg_restore --clean`을 수행한다. 서비스 중지 동안 수동 DB 쓰기도 금지한다. 복원 실패 시 DB와 백업을 확인하기 전 앱을 시작하지 않는다. 복원용 백업은 자동 삭제하지 않으므로 암호화·접근권한·보관을 관리한다.

## 메모리/보안
- 제한 DB 300MiB + 앱 520MiB + Caddy 80MiB = **900MiB**. 호스트/커널 여유와 2GB swap 필요. PC의 제한 실험은 Oracle 1/8 OCPU 성능을 재현하지 못한다.
- JVM heap 256MiB/metaspace 128MiB/SerialGC/stack 512KiB/tier1. Postgres shared_buffers 64MB/work_mem 4MB/20연결, Hikari 5연결.
- app/db는 호스트 포트 미노출. DB 내부 네트워크와 Caddy-app edge 네트워크를 분리. Caddy가 X-Forwarded-For를 실제 접속 IP로 덮어쓴다. trust-proxy=true는 이 격리 구조 전용이며 앱 포트를 외부에 열면 안 된다. 같은 Docker 네트워크에 신뢰하지 않는 컨테이너를 붙이지 않는다.
- iptables 허용은 Oracle 기본 REJECT **앞**에 삽입하고 netfilter-persistent로 저장. IPv4 공개 주소 기준이다.
- 초기 덤프에는 계정/게임 등 개인정보가 포함될 수 있다. SSH로 서버의 접근 제한 폴더에 전송하고 임시 덤프는 처리 후 삭제한다. 강제 종료·연결 단절이면 해당 실행 ID의 서버 `.restore-upload-*`와 로컬 임시 덤프만 확인한다.
- HTTPS `/admin/login` 사용. 외부 API 키 없이 기동 가능. 운영 로그 INFO, 비밀값 출력 금지.

## DB 백업과 복원 리허설

- 비용이 드는 서비스 없이 서버에서 매일 **04:30 KST(임의 지정)** `pg_dump -Fc`를 실행한다. 날짜가 다른 완료본 중 최신 **7일분(임의 지정)**을 서버 `~/sss/backups/`에, 최신 **14일분(임의 지정)**을 집 PC `%USERPROFILE%\.sss-deploy\backups\`에 보관한다. 빠진 날의 덤프는 자동으로 소급 생성되지 않는다.
- 서버 스크립트는 `sss-db-1`의 환경 변수에서 계정을 읽고, 컨테이너 안에서 `nice +10`/`ionice idle`(임의 지정)로 우선순위를 낮춘 단일 `pg_dump`를 실행한다. 덤프 성공 전에는 `sss-YYYYMMDD.dump`로 공개하지 않는다. 해당 날짜 완료본이 이미 있으면 덮어쓰지 않는다. DB 행이나 볼륨은 삭제하지 않는다.

### 서버 설치 (평소 배포에 쓰는 사용자로 실행)

Windows에서 저장소 루트 기준으로 실행한다. `$server`와 `$key`에는 기존 배포에 쓰는 접속 주소와 SSH 개인 키 **파일 경로**를 넣는다. `deploy_server.ps1` 배포 묶음 속 백업 스크립트는 배포 직전 백업에만 사용하며 루트의 크론 백업 스크립트를 덮어쓰지 않는다. 일일 크론을 처음 설치하거나 그 스크립트를 갱신할 때는 아래처럼 별도로 전송한다.

```powershell
scp -i $key deploy/backup_server.sh deploy/install_backup_cron.sh "${server}:sss/"
ssh -i $key $server
```

서버에서 다음을 실행한다. `cron`이 없으면 먼저 `sudo apt-get install -y cron`을 실행한다. `server_setup.sh`가 시간대를 설정하며, `timedatectl`이 `Asia/Seoul`이 아니면 `sudo timedatectl set-timezone Asia/Seoul`로 맞춘 뒤 cron을 재시작한다. crontab은 `sudo` 없이 등록한다.

```bash
cd ~/sss
sudo systemctl enable --now cron
timedatectl show --property=Timezone --value
docker exec sss-db-1 sh -ec 'command -v nice; command -v ionice; command -v pg_dump'
mkdir -p -m 700 backups
chmod 700 backups
chmod 700 backup_server.sh install_backup_cron.sh
bash ./backup_server.sh
tail -n 20 backups/backup.log
ls -lh backups/sss-*.dump
bash ./install_backup_cron.sh
```

설치 스크립트는 기존 crontab 중 자신이 등록한 항목만 교체한다. 덤프 실패는 비정상 종료 코드와 `backup.log`의 `FAILED` 줄로 확인한다. 로그는 **1MiB 초과 시 마지막 1,000줄만 보관(임의 지정)**한다. 잠금 경합이나 백업 폴더·로그에 쓰지 못하는 경우에는 cron의 stderr로 오류를 남긴다. 운영자가 디스크 여유도 확인한다. 같은 날짜의 손상본을 다시 생성할 때는 관리자 확인 후 그 파일을 배포 경로 밖으로 옮기고 서버 스크립트를 재실행한다. 해당 날짜 PC 사본도 다시 받아야 한다.

### 백업 방식 선택

- 기본(`SSS_BACKUP_MODE=container`)은 DB 컨테이너 안에서 실행한다. `docker stats sss-db-1`을 켠 상태에서 수동 백업하여 DB **300MiB** 한도에 여유가 있는지 확인한다. `nice`/`ionice`는 메모리를 줄이지 않으며 IO 스케줄러에 따라 우선순위 효과가 다를 수 있다.
- DB 컨테이너 한도에 여유가 적고 VM 전체에는 여유가 있다면 `sidecar`를 선택한다. 같은 PostGIS 이미지의 임시 컨테이너(`--rm`)가 DB의 네트워크 네임스페이스를 공유해 `127.0.0.1`로 연결하며 포트를 공개하지 않는다. `pg_dump` 클라이언트 제한은 **128MiB(임의 지정)**다. 서버 측 연결과 쿼리 메모리는 여전히 DB 한도에 포함된다. DB 컨테이너의 자격 증명은 파이프로 넘기며 명령 인수·로그·파일에 남기지 않는다.
- 오늘 완료본이 이미 있으면 어떤 방식으로 실행해도 건너뛴다. 사이드카 실측은 완료본이 아직 없는 날 실행한다. 확인 후 같은 방식으로 cron에 등록한다. 기본 방식으로 돌아가려면 환경 변수 없이 설치 스크립트를 다시 실행한다.

```bash
SSS_BACKUP_MODE=sidecar bash ./backup_server.sh
SSS_BACKUP_MODE=sidecar bash ./install_backup_cron.sh
```

### 집 PC 사본과 Windows 예약 작업

1. 평소 배포 계정으로 로그인한 상태에서 PowerShell 7로 `pwsh -NoProfile -File .\deploy\pull_backups.ps1 -Server $server -Key $key`를 먼저 실행한다. OpenSSH `ssh`/`scp`, 검증된 서버 호스트 키(`known_hosts`), 예약 작업 계정이 비대화형으로 사용할 수 있는 SSH 키(또는 해당 계정의 SSH 에이전트)가 필요하다. 연결 대기 한도는 15초(임의 지정)다. 호스트 키 검증을 끄거나 키 암호를 예약 인수에 적지 않는다.
2. 작업 스케줄러의 **작업 만들기**에서 트리거를 매일 **07:00 KST(임의 지정)**로 설정한다. 서버의 완료 시점보다 늦게 두고, **예약된 시작을 놓친 경우 가능한 대로 실행**을 켠다. 중복 인스턴스 정책은 **새 인스턴스를 시작하지 않음**으로 설정한다. PC 시간대를 KST로 맞춘다.
3. 동작은 프로그램에 `pwsh.exe`의 절대 경로를, 인수에 `-NoProfile -NonInteractive -File "<저장소 절대 경로>\deploy\pull_backups.ps1" -Server "<배포 계정>@<서버 주소>" -Key "<SSH 키 절대 경로>"`를 지정한다. 실행 계정은 `known_hosts`와 SSH 키에 접근할 수 있는 같은 Windows 사용자로 두고, 수동 **실행** 후 마지막 실행 결과 `0x0`과 파일 생성 여부를 확인한다.
4. 서버에 남은 완료본 중 PC에 없는 파일을 받아 서명(`PGDMP`)을 확인한 뒤 최종 이름으로 바꾼다. 서버 로그의 마지막 `FAILED` 줄이 있으면 함께 출력한다. 최신 완료본이 KST 오늘·어제 날짜가 아니면 파일을 받을 수 있더라도 비정상 종료하므로 작업 스케줄러에서 실패로 확인할 수 있다. 헤더 확인은 전체 데이터 검증이 아니므로 아래의 로컬 복원도 실행한다. 서버와 PC의 덤프에는 사용자 정보가 들어갈 수 있으므로 `backups`를 공유·동기화하지 않고 PC의 폴더 접근 권한과 디스크 암호화를 확인한다.

### 로컬 Docker 복원 확인

```powershell
$dump = Get-ChildItem -LiteralPath "$env:USERPROFILE\.sss-deploy\backups" -Filter 'sss-*.dump' -File |
    Sort-Object Name -Descending | Select-Object -First 1
pwsh -NoProfile -File .\deploy\restore_check.ps1 -DumpPath $dump.FullName
```

- 로컬 Docker Desktop의 Linux 엔진과 `postgis/postgis:16-3.5` 이미지가 필요하다. 기본은 현재 Docker 컨텍스트이며 명시하려면 `-DockerContext desktop-linux`를 추가한다. 네트워크·호스트 포트·바인드 마운트 없이 새 컨테이너를 만들고, 성공·실패 시 컨테이너와 익명 볼륨을 제거한다. 준비 대기 한도는 2분(임의 지정)이다. 운영 서버와 메인 DB에는 접속하지 않는다. 신뢰하는 백업 파일만 복원한다.
- `trade_areas`, `stores`, `users`, `games`, `game_records`, `posts`의 행 수와 성공한 마지막 Flyway 버전을 확인한다. 사용자 데이터 테이블이나 Flyway 이력/버전이 없으면 `0`으로 표시한다. 비교 기준 예시는 상권 1,650행, 상가업소 552,422행이며, 자료 갱신에 따라 달라질 수 있어 고정값으로 실패 판정하지 않는다. 버전은 해당 덤프 시점의 배포 버전과 비교한다. 이 절차는 실제 서버 DB 복구가 아니며, 운영 DB를 교체하는 절차를 자동화하지 않는다.

## 로컬 리허설
프로젝트 이름 `sss-serve-rehearsal`만 사용. `SITE_ADDRESS=http://localhost`, HTTP_PORT=8443, HTTPS_PORT=8444로 동일 Compose를 실행한다. HTTP 로컬 프록시 기능 리허설이며 공개 TLS 인증서 발급은 서버에서 별도 확인한다.
PostGIS 이미지 기본 tiger 스키마와 덤프가 중복되므로 `pg_restore --clean --if-exists --no-owner --no-acl --exit-on-error`로 복원한다. 앱을 중지한 상태에서 복원한다.
측정 완료 후 `docker compose -p sss-serve-rehearsal -f deploy/docker-compose.serve.yml down -v`로 리허설만 삭제한다. 메인 DB 5433/WELF는 변경하지 않는다.

실측 결과는 아래에 기록한다.

### 2026-11-20 PC 실측
실데이터 덤프 213.2MiB. 메인 DB는 pg_dump 읽기만 수행. 별도 리허설 DB에 복원 완료. 첫 실행 이후 기능 호출을 이어서 측정했으며 동시부하/Oracle CPU 성능 검증은 아니다.

| 컨테이너 | 실사용 | 제한 |
|---|---:|---:|
| PostGIS | 197.4MiB | 300MiB |
| Java 앱 | 226.7MiB | 520MiB |
| Caddy (내부 TLS 포함) | 18.65MiB | 80MiB |
| 합 | 442.75MiB | 900MiB |

| 요청 | 상태 | 최초 측정 ms |
|---|---:|---:|
| DB health | 200 | 18 |
| bbox 지도 | 200 | 296 |
| 3001491 리포트 | 200 | 89 |
| 게스트 | 201 | 51 |
| 게임 생성 | 201 | 507 |
| 유효 좌표 창업 | 200 | 256 |
| 결정 저장 | 200 | 66 |
| 분기 진행 | 200 | 196 |
| 랭킹 | 200 | 26 |
| 게시판 목록 | 200 | 28 |
| 관리자 로그인 | 200 | 971 |

후속 분기 진행 재측정 52ms. 잘못된 상권 좌표로 창업하면 400으로 거절됨도 확인했다. 영업 1분기 게임의 매각은 400, 미종료 게임 공유는 404(정상 계약). 기존 종료 게임 `/share/5`는 아래 검증 상태 참조. Caddy 임시 `tls internal` 설정으로 https://localhost:8444/api/health/db=200 확인(자체 인증서 검증 생략). 배포 Caddyfile은 자동 공개 인증서 설정으로 복원했다. 기본 앱 컨테이너 healthcheck 명령 exit 0.

PowerShell 배포/복원 스크립트 구문 분석: 각각 0오류. frontend npm ci --offline, VITE_USE_MOCK=false npm run build 통과. 서버 실제 setup/SSH/scp 및 Oracle 인증서 발급은 미검증.

기존 종료 게임 /share/5 TLS 응답: 200.

최종 검증: gradlew.bat clean check bootJar --offline BUILD SUCCESSFUL (4분36초), 219 tests / 0 failures / 0 skipped. 리허설 컨테이너/프로젝트 볼륨 삭제 완료. 메인 DB/WELF 컨테이너 유지 확인은 메인 담당자가 별도 재확인 가능.

## 실제 공개 서버 (2026-11-20 배포)
- 주소: https://sss-158-180-72-47.sslip.io (Caddy가 Let's Encrypt 인증서 자동 발급, 확인함)
- 서버: Oracle Cloud Always Free `VM.Standard.E2.1.Micro`(춘천, Ubuntu 24.04 Minimal), 인스턴스 이름 `sss-web`, 공개 IP 158.180.72.47, 기존 `chatdart-vcn` 공개 서브넷(80/443 허용 보안 목록 공유)
- 접속: `ssh -i ~/.ssh/sss_oracle ubuntu@158.180.72.47`, 작업 디렉터리 `~/sss`(`.env` 권한 600). 관리자·DB 비밀번호는 PC의 비밀번호 관리자에만 있다(저장소·문서에 없음)
- 순서: 인스턴스 생성 → `server_setup.sh`(약 10분, 1/8 OCPU라 apt가 느림) → `.env` 전송 → 이미지 미리 받기 → `deploy_server.ps1 -StageOnly` → `load_data.ps1`(덤프 213MB, 서버 전송·복원 포함 약 13분) → 복원된 `auth_sessions` 삭제(PC 로그인 토큰 무효화)
- 기동 직후 실측: 앱 160.6MiB, DB 66.9MiB, Caddy 20.0MiB, 호스트 사용 473MB/952MB, 스왑 200MB. 앱 기동 53초
- 공개 응답(첫 호출, 캐시 전): DB health 200, bbox 지도 200 4.1초(두 번째부터 빨라짐), 상권 리포트 200 0.47초, 랭킹 200, 게시판 목록 200, 공유 `/share/5` 200, 관리자 로그인 화면 200
- 주의: PowerShell 5/7 `-N '""'`로 ssh-keygen을 돌리면 빈 암호가 아니라 `""` 문자열이 암호가 된다. 키 생성은 `-N ''`
- 카카오 지도: 카카오 개발자 콘솔(앱 1637619) Web 플랫폼 사이트 도메인에 공개 주소를 추가해야 지도가 뜬다
- 2026-11-20 정리: PC에서 복원된 QA 계정·게스트·게임·게시글(사용자 생성 데이터)을 `truncate users restart identity cascade`로 비웠다. 상권·점포·매출 등 참조 데이터와 Flyway 이력은 그대로다. 같은 날 유동인구 표기 수정(8ee855d)을 `deploy_server.ps1`로 반영했다
- 메인 PC DB 컨테이너는 Docker 재시작 때 꺼진 채로 남아 있어 `docker update --restart unless-stopped seoul-startup-sim-db-1`로 바꿨다
