import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { Login, MyAccount } from '../components/Auth';
import { KakaoCallback } from '../components/Kakao';
import { Legal } from '../components/Legal';
import { authApi } from '../api/auth';

afterEach(() => {
  cleanup();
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
  expect(screen.getByLabelText('현재 닉네임 확인')).toBeRequired();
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
