# 약관·개인정보처리방침 운영 메모

이 문서는 운영 참고용 초안이며 법률 자문을 거치지 않았습니다.

- `AuthService`, `AuthRepository`, `ApiSecurityConfig`, `V7_2__auth.sql`, `V18__kakao_login_consent.sql`: 가입 항목·BCrypt, 동의 기록, 서비스 토큰 해시와 폐기, 탈퇴 시 닉네임·카카오 ID·보존 필드. 미동의와 재동의가 필요한 계약 개정 절차는 구분하며, 기존 회원 재동의 UI는 이번 범위 밖입니다.
- `KakaoClient`: 프로필·이메일 권한을 요청하지 않고, 회원번호로 계정을 연결합니다. 탈퇴 재인증 시 카카오 ID 토큰의 인증 시각 등 검증 정보를 처리하되, ID 토큰은 저장하지 않습니다. 카카오 콘솔에서도 프로필·이메일 등 추가 동의 항목을 비활성화해야 합니다. 연결 해제·탈퇴는 서비스 DB 내부 연결만 제거합니다.
- `V5__game.sql`, `V11__board.sql`, `BoardModerationService`, `AdminBoardController`: 게임 기록·게시판 저장과 게시물 운영 기능. 탈퇴는 게시물 본문이나 게임 기록을 삭제하지 않습니다.
- `IpRateLimitFilter`, `application.yml`, `application-serve.yml`, `deploy/Caddyfile`: 일부 요청의 IP와 시간은 메모리에서 요청 제한에 사용합니다. 운영 프록시는 원격 주소를 `X-Forwarded-For`로 전달합니다. 저장소 설정에서 Caddy 요청별 액세스 로그와 앱 액세스 로그는 활성화하지 않습니다. 인프라 자체 로그의 별도 설정 여부는 운영자가 확인해야 합니다.
- `deploy/docker-compose.serve.yml`, `docs/DEPLOY.md`: Oracle Cloud 춘천 운영 환경. `frontend/src/api/auth.ts`, `client.ts`, `components/Kakao.tsx`: 브라우저 로컬 저장소에 서비스 토큰, 세션 저장소에 카카오 시작 정보만 저장합니다.
- `frontend/src/App.tsx` 출처 표시 및 `docs/DESIGN.md`: 서울 열린데이터광장 상권분석서비스·공공데이터포털 소상공인 상가정보, 가상 시뮬레이션.

## 운영자 설정

- 카카오 로그인 활성화 후 Redirect URI를 `https://sss-158-180-72-47.sslip.io/auth/kakao/callback`로 등록하고 서버 `.env`의 `KAKAO_REDIRECT_URI`에도 동일한 값을 지정합니다. `KAKAO_REST_API_KEY`를 설정하고, 콘솔에서 클라이언트 시크릿을 활성화했다면 `KAKAO_CLIENT_SECRET`도 설정합니다. 키 또는 URI를 비워 두면 기능이 비활성화됩니다.
- **카카오 로그인 > OpenID Connect 활성화 필수**. 활성화하지 않으면 ID 토큰이 발급되지 않아 카카오 전용 회원 탈퇴가 불가능합니다.
- 공개 가능한 개인정보 보호책임자 이름·메일을 `LEGAL_CONTACT_NAME`, `LEGAL_CONTACT_EMAIL`에 지정합니다. 하나라도 미설정이면 연락처 준비 중으로 표시합니다.
- 약관/방침은 하나의 필수 체크로 동의받고 같은 버전으로 묶어 저장합니다. 버전/시행일 `2026-12-06`, 카카오 state 10분·동의 재시도 5분·HTTP 요청 제한시간 5초·저장 상한 4,096개·만료 상태 정리 간격 1분은 임의 지정입니다.
- 현재 state는 단일 JVM 메모리에만 있으므로 서버 재시작 시 인증을 다시 시작해야 합니다. 여러 애플리케이션 인스턴스에서는 상태 공유가 필요합니다. 카카오 전용 계정 탈퇴는 같은 카카오 회원번호로 재인증하고, 현재 세션에 묶인 1회용 5분 확인 토큰(임의 지정)을 사용합니다.
