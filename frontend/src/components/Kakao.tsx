import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { authApi } from '../api/auth';
import { ApiError, useMock } from '../api/client';
import { Agreement, usePublicConfig } from './Legal';

const flowKey = 'sss-kakao-flow';
type Flow = { state: string; target: string; mode: 'login' | 'link' };

export function KakaoButton({ mode, target = '/' }: { mode: Flow['mode']; target?: string }) {
  const nav = useNavigate();
  const config = usePublicConfig();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  if (!config?.kakaoEnabled) return null;
  async function begin() {
    setBusy(true);
    setError('');
    try {
      const { url } = await authApi.kakaoAuthorize(mode);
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
      <button type="button" className="kakao-button" disabled={busy} onClick={() => void begin()}>
        {mode === 'link' ? '카카오 계정 연결' : '카카오 로그인'}
      </button>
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
      () => {
        if (active) nav(input.flow.mode === 'link' ? '/me' : input.flow.target, { replace: true });
      },
      (exception: ApiError) => {
        if (!active) return;
        if (exception.code === 'TERMS_REQUIRED') setConsent(true);
        else setError(exception.message);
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
  return (
    <section className="card">
      <h1>{consent ? '카카오 최초 가입' : '카카오 로그인'}</h1>
      {error ? (
        <>
          <p role="alert">{error}</p>
          <Link to={input?.flow.mode === 'link' ? '/me' : '/login'}>다시 시작하기</Link>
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
