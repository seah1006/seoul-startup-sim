import type {
  Mission,
  WeeklyPreview,
  WeeklyRankings,
  GameSummary,
  ChallengePreview,
  Rankings,
  RankingKind,
  TurningPoint,
  TurningPointResult,
  Area,
  AreaCollection,
  Background,
  Candidate,
  Decision,
  GameState,
  Industry,
  OwnerInput,
  QuarterResult,
  Report,
  ShopInput,
  Stores,
} from './types';
import { mockRequest } from './mock';
import { mockAuth } from './mock/auth';
export const useMock = import.meta.env.VITE_USE_MOCK !== 'false';
export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
    public code?: string,
  ) {
    super(message);
  }
}
export const guestStorageKey = useMock ? 'sss-guest-mock' : 'sss-guest';
let guestPromise: Promise<string> | undefined;
async function guest(): Promise<string> {
  const existing = localStorage.getItem(guestStorageKey);
  if (existing) return existing;
  if (!guestPromise)
    guestPromise = (async () => {
      const data = useMock
        ? await mockRequest<{ guestToken: string }>('/guest', 'POST')
        : await fetch('/api/guest', { method: 'POST' }).then(async (r) => {
            if (!r.ok) throw new ApiError(r.status, '게스트 연결에 실패했습니다.');
            return r.json();
          });
      localStorage.setItem(guestStorageKey, data.guestToken);
      window.dispatchEvent(new Event('authchange'));
      return data.guestToken;
    })().catch((e) => {
      guestPromise = undefined;
      throw e;
    });
  try {
    return await guestPromise;
  } finally {
    guestPromise = undefined;
  }
}
export function restartGuest() {
  localStorage.removeItem(guestStorageKey);
  guestPromise = undefined;
  return guest();
}
// Retry only once. A refreshed guest is a new identity, not a recovery of old ownership.
export async function sendWithGuestRecovery(
  send: (token: string | null) => Promise<Response>,
  token: string | null,
  optional = false,
): Promise<Response> {
  const response = await send(token);
  if (response.status !== 401 || !token) return response;
  if (localStorage.getItem(guestStorageKey) === token) {
    localStorage.removeItem(guestStorageKey);
    guestPromise = undefined;
  }
  window.dispatchEvent(new Event('authchange'));
  if (optional) return send(null);
  if (/^\/(new|games|challenge|weekly)(?:\/|$)/.test(window.location.pathname))
    return send(await guest());
  window.dispatchEvent(new Event('authrequired'));
  return response;
}
export async function request<T>(
  url: string,
  method = 'GET',
  body?: unknown,
  key?: string,
): Promise<T> {
  const gameRequest =
    /^\/(games|owners)(?:\/|$)/.test(url) ||
    (method === 'POST' && (url.startsWith('/challenges/') || url === '/weekly'));
  const token =
    url === '/public-config'
      ? null
      : gameRequest
        ? await guest()
        : localStorage.getItem(guestStorageKey);
  if (useMock) {
    try {
      return url.startsWith('/auth/') || url === '/public-config'
        ? (mockAuth(url, method, token, body) as T)
        : await mockRequest<T>(url, method, body, key, token);
    } catch (e) {
      const error = e as ApiError;
      throw new ApiError(error.status || 500, error.message, error.code);
    }
  }
  const send = (token: string | null) =>
    fetch(`/api${url}`, {
      method,
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...(key ? { 'Idempotency-Key': key } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  const response = url.startsWith('/auth/')
    ? await send(token)
    : // 게임 밖의 조회(GET)는 공개 데이터다. 저장된 토큰이 무효면 토큰 없이 다시 조회한다.
      await sendWithGuestRecovery(send, token, method === 'GET' && !gameRequest);
  if (!response.ok) {
    const data = await response.json().catch(() => ({ message: '서버 연결에 실패했습니다.' }));
    if (response.status === 401 && data.code !== 'INVALID_CREDENTIALS') {
      localStorage.removeItem(guestStorageKey);
      window.dispatchEvent(new Event('authchange'));
      // GET /auth/me는 로그인 상태를 확인하는 요청이다. 저장된 토큰이 무효면 지우기만 하고
      // 공개 페이지(홈 등)에서 로그인 화면으로 보내지 않는다.
      if (!(url === '/auth/me' && method === 'GET') && !url.startsWith('/auth/kakao/'))
        window.dispatchEvent(new Event('authrequired'));
    }
    throw new ApiError(response.status, data.message, data.code);
  }
  return response.status === 204 ? (null as T) : response.json();
}
export async function advanceWithRecovery(game: GameState, onRefresh: (game: GameState) => void) {
  try {
    return await request<{ result: QuarterResult; game: GameState }>(
      `/games/${game.gameId}/advance`,
      'POST',
      { expectedVersion: game.version },
      crypto.randomUUID(),
    );
  } catch (error) {
    if ((error as ApiError).status === 409) {
      onRefresh(await request<GameState>(`/games/${game.gameId}`));
    }
    throw error;
  }
}
export const api = {
  missions: () => request<Mission[]>('/missions'),
  guest,
  weekly: () => request<WeeklyPreview>('/weekly'),
  weeklyRankings: (week?: string) =>
    request<WeeklyRankings>(
      week ? `/weekly/rankings?${new URLSearchParams({ week })}` : '/weekly/rankings',
    ),
  startWeekly: (names: { weekStart: string; ownerName: string; shopName: string }, key: string) =>
    request<GameState>('/weekly', 'POST', names, key),
  challenge: (id: string) => request<ChallengePreview>(`/challenges/${id}`),
  startChallenge: (id: string, names: { ownerName: string; shopName: string }, key: string) =>
    request<GameState>(`/challenges/${id}`, 'POST', names, key),
  turningPoint: (id: number) => request<TurningPoint | null>(`/games/${id}/turning-point`),
  choose: (id: number, optionId: number) =>
    request<TurningPointResult>(
      `/games/${id}/turning-point/choice`,
      'POST',
      { optionId },
      crypto.randomUUID(),
    ),
  sell: (id: number, expectedVersion: number) =>
    request<GameState>(`/games/${id}/sell`, 'POST', { expectedVersion }, crypto.randomUUID()),
  summary: (id: number) => request<GameSummary>(`/games/${id}/summary`),
  rankings: (date?: string, kind: RankingKind = 'ALL', key?: string, limit?: number) =>
    request<Rankings>(
      '/rankings?' +
        new URLSearchParams({
          kind,
          ...(date ? { date } : {}),
          ...(key ? { key } : {}),
          ...(limit ? { limit: String(limit) } : {}),
        }),
    ),
  candidates: (b: Background, s: number) =>
    request<{ candidates: Candidate[] }>(`/owners/candidates?background=${b}&seed=${s}`),
  create: (b: OwnerInput) => request<GameState>('/games', 'POST', b),
  game: (id: string | number) => request<GameState>(`/games/${id}`),
  shop: (id: number, b: ShopInput) => request<GameState>(`/games/${id}/shop`, 'POST', b),
  decision: (g: GameState, d: Decision) =>
    request(`/games/${g.gameId}/turns/${g.currentTurn}/decision`, 'PUT', d),
  turns: (id: number) => request<QuarterResult[]>(`/games/${id}/turns`),
  industries: () => request<Industry[]>('/industries?playable=true'),
  areas: (bbox: string, zoom: number) =>
    request<AreaCollection>(`/areas?bbox=${bbox}&zoom=${zoom}`),
  search: (q: string) =>
    !q.trim()
      ? Promise.resolve([] as Area[])
      : request<Area[]>(`/areas/search?q=${encodeURIComponent(q)}`),
  report: (code: string, quarter: string) =>
    request<Report>(`/areas/${code}/report?quarter=${quarter}`),
  stores: (code: string, service: string, lng: number, lat: number) =>
    request<Stores>(
      `/areas/${code}/stores?serviceCode=${service}&lng=${lng}&lat=${lat}&radius=300`,
    ),
};
