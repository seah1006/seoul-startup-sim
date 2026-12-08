import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { Login, MyAccount } from '../components/Auth';
import { KakaoCallback } from '../components/Kakao';
import { Legal } from '../components/Legal';
import { authApi } from '../api/auth';
import { ApiError, guestStorageKey } from '../api/client';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  localStorage.clear();
  sessionStorage.clear();
});

it('계정 가입은 동의 체크를 요구하고 약관과 개인정보처리방침으로 연결한다', async () => {
  render(
    <MemoryRouter>
      <Login signup />
    </MemoryRouter>,
  );
  expect(screen.getByRole('checkbox')).toBeRequired();
  expect(screen.getByRole('link', { name: '이용약관' })).toHaveAttribute('href', '/terms');
  expect(screen.getByRole('link', { name: '개인정보처리방침' })).toHaveAttribute(
    'href',
    '/privacy',
  );
  expect(await screen.findByRole('button', { name: '카카오 로그인' })).toBeEnabled();
  await expect(authApi.enter(true, {})).rejects.toMatchObject({
    code: 'TERMS_REQUIRED',
    status: 400,
  });
});

it('목 카카오 신규 가입은 필수 동의 후 카카오 전용 내 계정으로 이어진다', async () => {
  render(
    <MemoryRouter initialEntries={['/login?next=/me']}>
      <Routes>
        <Route path="/" element={<h1>홈</h1>} />
        <Route path="/login" element={<Login />} />
        <Route path="/auth/kakao/callback" element={<KakaoCallback />} />
        <Route path="/me" element={<MyAccount />} />
      </Routes>
    </MemoryRouter>,
  );
  fireEvent.click(await screen.findByRole('button', { name: '카카오 로그인' }));
  expect(await screen.findByRole('heading', { name: '카카오 최초 가입' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('checkbox'));
  fireEvent.click(screen.getByRole('button', { name: '동의하고 가입하기' }));
  expect(await screen.findByRole('heading', { name: '내 계정' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '카카오 연결 해제' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '회원 탈퇴' }));
  expect(screen.queryByLabelText('현재 닉네임 확인')).not.toBeInTheDocument();
  const token = localStorage.getItem(guestStorageKey);
  fireEvent.click(await screen.findByRole('button', { name: '카카오로 다시 인증' }));
  const confirm = await screen.findByRole('button', { name: '탈퇴 확정' });
  expect(localStorage.getItem(guestStorageKey)).toBe(token);
  fireEvent.click(confirm);
  await waitFor(() => expect(localStorage.getItem(guestStorageKey)).toBeNull());
});

it('잘못된 state는 재시작 안내, 연락처 미설정 시 준비 중을 표시한다', async () => {
  render(
    <MemoryRouter initialEntries={['/auth/kakao/callback?state=fake&code=fake']}>
      <KakaoCallback />
      <Legal privacy />
    </MemoryRouter>,
  );
  expect(screen.getByRole('alert')).toHaveTextContent('처음부터 다시 시작');
  expect(screen.getByText('운영자 연락처 준비 중')).toBeInTheDocument();
  await waitFor(() =>
    expect(screen.getByRole('heading', { name: '개인정보처리방침' })).toBeInTheDocument(),
  );
});

it('카카오 연결에는 비밀번호 확인이 필요하고 해제 전에 다른 기기 로그아웃을 안내한다', async () => {
  const password = 'test12345';
  await authApi.enter(true, { loginId: 'owner_a', password, nickname: '사장님', agreeTerms: true });
  render(
    <MemoryRouter initialEntries={['/me']}>
      <Routes>
        <Route path="/me" element={<MyAccount />} />
        <Route path="/auth/kakao/callback" element={<KakaoCallback />} />
      </Routes>
    </MemoryRouter>,
  );
  const field = await screen.findByLabelText('연결 확인용 현재 비밀번호');
  expect(field).toBeRequired();
  fireEvent.change(field, { target: { value: 'wrong' } });
  fireEvent.click(screen.getByRole('button', { name: '카카오 계정 연결' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('비밀번호를 확인해 주세요');
  fireEvent.change(field, { target: { value: password } });
  fireEvent.click(screen.getByRole('button', { name: '카카오 계정 연결' }));
  expect(
    await screen.findByText('연결을 해제하면 다른 기기에서 로그아웃됩니다.'),
  ).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '카카오 연결 해제' }));
  expect(await screen.findByRole('button', { name: '카카오 계정 연결' })).toBeInTheDocument();
});

it('재인증을 확인하지 못하면 일반 브라우저를 안내하고 탈퇴 확정을 막는다', async () => {
  sessionStorage.setItem('sss-kakao-flow', JSON.stringify({ state: 'test', mode: 'reauth', target: '/me' }));
  vi.spyOn(authApi, 'kakaoCallback').mockRejectedValueOnce(
    new ApiError(400, '재인증 확인 실패', 'KAKAO_REAUTH_UNVERIFIED'),
  );
  const remove = vi.spyOn(authApi, 'remove');
  render(
    <MemoryRouter initialEntries={['/auth/kakao/callback?state=test&code=test']}>
      <KakaoCallback />
    </MemoryRouter>,
  );
  expect(await screen.findByRole('alert')).toHaveTextContent('일반 브라우저에서 다시 시도');
  expect(screen.getByRole('link', { name: '다시 시작하기' })).toHaveAttribute('href', '/me');
  expect(screen.queryByRole('button', { name: '탈퇴 확정' })).not.toBeInTheDocument();
  expect(remove).not.toHaveBeenCalled();
});
