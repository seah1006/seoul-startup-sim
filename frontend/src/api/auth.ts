import { request, guestStorageKey } from './client';
import type { UserMe } from './mock/auth';
export type { UserMe } from './mock/auth';
export type PublicConfig = {
  kakaoEnabled: boolean;
  contactName: string;
  contactEmail: string;
  termsVersion: string;
};
function setAuth(token: string | null) {
  if (token) localStorage.setItem(guestStorageKey, token);
  window.dispatchEvent(new Event('authchange'));
}
export function clearAuth() {
  const existed = localStorage.getItem(guestStorageKey);
  localStorage.removeItem(guestStorageKey);
  if (existed) window.dispatchEvent(new Event('authchange'));
}
export const authApi = {
  config: () => request<PublicConfig>('/public-config'),
  kakaoAuthorize: (mode: 'login' | 'link' | 'reauth', currentPassword?: string) =>
    request<{ url: string }>('/auth/kakao/authorize', 'POST', { mode, currentPassword }),
  kakaoCallback: async (code: string, state: string, agreeTerms: boolean) => {
    const result = await request<{ token: string | null; user: UserMe; deletionToken?: string }>(
      '/auth/kakao/callback',
      'POST',
      { code, state, agreeTerms },
    );
    if (!result.deletionToken) setAuth(result.token);
    return result;
  },
  kakaoUnlink: async () => {
    await request('/auth/me/kakao', 'DELETE');
    setAuth(null);
  },
  me: () => request<UserMe>('/auth/me'),
  save: (nickname: string) => request<UserMe>('/auth/me', 'PATCH', { nickname }),
  password: (currentPassword: string, newPassword: string) =>
    request('/auth/me/password', 'PUT', { currentPassword, newPassword }),
  remove: async (body: { password?: string; deletionToken?: string }) => {
    await request('/auth/me', 'DELETE', body);
    clearAuth();
  },
  logout: async () => {
    try {
      await request('/auth/logout', 'POST');
    } finally {
      clearAuth();
    }
  },
  enter: async (signup: boolean, body: Record<string, string | boolean>) => {
    const result = await request<{ token: string; user: UserMe }>(
      signup ? '/auth/signup' : '/auth/login',
      'POST',
      body,
    );
    setAuth(result.token);
    return result.user;
  },
};
