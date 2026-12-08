import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { authApi } from '../api/auth';
import { ApiError, useMock } from '../api/client';
import { Agreement, usePublicConfig } from './Legal';

const flowKey = 'sss-kakao-flow';
type Flow = { state: string; target: string; mode: 'login' | 'link' | 'reauth' };

export function KakaoButton({ mode, target = '/' }: { mode: Flow['mode']; target?: string }) {
  const nav = useNavigate();
  const config = usePublicConfig();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  if (!config?.kakaoEnabled) return null;
  async function begin(currentPassword?: string) {
    setBusy(true);
    setError('');
    try {
      const { url } = await authApi.kakaoAuthorize(mode, currentPassword);
      const destination = new URL(url, window.location.origin);
      const state = destination.searchParams.get('state');
      if (!state) throw new Error('카카오 로그인을 시작하지 못했습니다.');
      sessionStorage.setItem(flowKey, JSON.stringify({ state, target, mode } satisfies Flow));
      if (useMock) nav(destination.pathname + destination.search);
      else window.location.assign(destination.href);
    } catch (exception) {
      setError((exception as Error).message);
      setBusy(false);
    }
  }
  return (
    <>
      {mode === 'link' ? (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            const password = new FormData(event.currentTarget).get('currentPassword');
            event.currentTarget.reset();
            if (typeof password === 'string' && password) void begin(password);
          }}
        >
          <label>
            연결 확인용 현재 비밀번호
            <input
              name="currentPassword"
              type="password"
              autoComplete="current-password"
              required
            />
          </label>
          <button className="kakao-button" disabled={busy}>
            카카오 계정 연결
          </button>
        </form>
      ) : (
        <button type="button" className="kakao-button" disabled={busy} onClick={() => void begin()}>
          {mode === 'reauth' ? '카카오로 다시 인증' : '카카오 로그인'}
        </button>
      )}
      {error && <p role="alert">{error}</p>}
    </>
  );
}

export function KakaoCallback() {
  const [params] = useSearchParams();
  const nav = useNavigate();
  const [input] = useState(() => {
    let flow: Flow | undefined;
    try {
      flow = JSON.parse(sessionStorage.getItem(flowKey) ?? 'null') ?? undefined;
    } catch {
      /* 잘못 저장된 흐름은 새 로그인을 요구한다. */
    }
    const code = params.get('code');
    const state = params.get('state');
    return flow && code && state && flow.state === state ? { flow, code, state } : undefined;
  });
  const calls = useRef<ReturnType<typeof authApi.kakaoCallback> | null>(null);
  const [consent, setConsent] = useState(false);
  const [deletionToken, setDeletionToken] = useState<string>();
  const [alreadyMember, setAlreadyMember] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(input ? '' : '카카오 로그인을 처음부터 다시 시작해 주세요.');
  useEffect(() => {
    // 인가 코드와 state가 브라우저 주소에 남거나 다른 페이지로 전달되지 않게 한다.
    if (window.location.search)
      window.history.replaceState(window.history.state, '', window.location.pathname);
    sessionStorage.removeItem(flowKey);
    if (!input) return;
    let active = true;
    calls.current ??= authApi.kakaoCallback(input.code, input.state, false);
    void calls.current.then(
      (result) => {
        if (!active) return;
        if (input.flow.mode === 'reauth') {
          if (result.deletionToken) setDeletionToken(result.deletionToken);
          else setError('카카오로 다시 인증해 주세요.');
          return;
        }
        nav(input.flow.mode === 'link' ? '/me' : input.flow.target, { replace: true });
      },
      (exception: ApiError) => {
        if (!active) return;
        if (exception.code === 'KAKAO_REAUTH_UNVERIFIED') {
          setError(
            '카카오 재인증을 확인하지 못했습니다. 카카오톡 앱 안 브라우저가 아닌 일반 브라우저에서 다시 시도해 주세요.',
          );
        } else if (exception.code === 'TERMS_REQUIRED') setConsent(true);
        else {
          setAlreadyMember(exception.code === 'ALREADY_MEMBER');
          setError(exception.message);
        }
      },
    );
    return () => {
      active = false;
    };
  }, [input, nav]);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!input || busy) return;
    setBusy(true);
    try {
      await authApi.kakaoCallback(input.code, input.state, true);
      nav(input.flow.target, { replace: true });
    } catch (exception) {
      setConsent(false);
      setError((exception as Error).message);
    } finally {
      setBusy(false);
    }
  }
  async function withdraw() {
    if (!deletionToken || busy) return;
    setBusy(true);
    try {
      await authApi.remove({ deletionToken });
      nav('/', { replace: true });
    } catch (exception) {
      setDeletionToken(undefined);
      setError((exception as Error).message);
      setBusy(false);
    }
  }
  return (
    <section className="card">
      <h1>
        {input?.flow.mode === 'reauth'
          ? '회원 탈퇴 확인'
          : consent
            ? '카카오 최초 가입'
            : '카카오 로그인'}
      </h1>
      {error ? (
        <>
          <p role="alert">{error}</p>
          <Link to={(input && input.flow.mode !== 'login') || alreadyMember ? '/me' : '/login'}>
            다시 시작하기
          </Link>
        </>
      ) : deletionToken ? (
        <>
          <p>카카오 본인 인증을 마쳤습니다. 탈퇴하면 로그인할 수 없으며 글과 기록은 남아요.</p>
          <button type="button" disabled={busy} onClick={() => void withdraw()}>
            탈퇴 확정
          </button>{' '}
          <Link to="/me">취소</Link>
        </>
      ) : consent ? (
        <form onSubmit={(event) => void submit(event)}>
          <Agreement />
          <button disabled={busy}>동의하고 가입하기</button>
        </form>
      ) : (
        <p role="status">카카오 인증을 확인하고 있습니다.</p>
      )}
    </section>
  );
}
