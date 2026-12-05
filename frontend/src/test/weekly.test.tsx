import { fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import App from '../App';
import { api, ApiError } from '../api/client';
import { RankingTable } from '../components/Rankings';
import type { RankingEntry } from '../api/types';
import { weekDates } from '../week';

beforeEach(() => {
  localStorage.clear();
  window.history.replaceState(null, '', '/');
});

it('홈에서 주간 조건을 보고 조건 영수증을 통해 창업 완료 상태로 시작한다', async () => {
  const preview = await api.weekly();
  render(<App />);
  const card = screen.getByRole('heading', { name: '이번 주 도전' }).closest('article')!;
  expect(await within(card).findByText(new RegExp(preview.areaName))).toBeVisible();
  fireEvent.click(within(card).getByRole('link', { name: '도전하기' }));
  expect(await screen.findByRole('heading', { name: '조건 영수증' })).toBeVisible();
  fireEvent.change(await screen.findByLabelText('가게 이름'), {
    target: { value: '주간 시험 가게' },
  });
  fireEvent.click(screen.getByRole('button', { name: '도전 시작' }));
  expect(await screen.findByRole('heading', { name: '주간 시험 가게' })).toBeVisible();
  expect(screen.getByText(/주간 도전 중/)).toBeVisible();
});

it('목 주간 순위는 멱등 생성과 종료 기록을 반영하며 지난 주로 전환한다', async () => {
  const names = {
    weekStart: weekDates()[0],
    ownerName: '주간 시험 사장님',
    shopName: '정산한 주간 점포',
  };
  const game = await api.startWeekly(names, 'weekly-test');
  expect(await api.startWeekly(names, 'weekly-test')).toEqual(game);
  expect((await api.weeklyRankings(weekDates()[0])).entries).toHaveLength(0);
  const key = 'sss-mock-games-v2';
  const db = JSON.parse(localStorage.getItem(key)!);
  db[game.gameId].game.status = 'ENDED';
  db[game.gameId].game.endingType = 'LONG_RUNNING';
  localStorage.setItem(key, JSON.stringify(db));
  expect((await api.summary(game.gameId)).weeklyRank).toBe(1);
  window.history.replaceState(null, '', '/weekly');
  render(<App />);
  expect(await screen.findByText('주간 시험 사장님')).toBeVisible();
  expect(screen.queryByRole('link', { name: /공유 기록/ })).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('조회 주차 (최근 4주)'), {
    target: { value: weekDates()[1] },
  });
  expect(await screen.findByText('이 주에 완료한 기록이 없어요.')).toBeVisible();
});

it('목 순위에서 공개 공유는 차단하고 인증글 링크만 표시한다', () => {
  const row: RankingEntry = {
    rank: 1,
    gameId: 101,
    nickname: '닉네임',
    ownerName: '공개 사장님',
    shopName: '가게',
    areaName: '상권',
    serviceName: '업종',
    endingType: 'SOLD',
    survivedQuarters: 4,
    totalProfit: 0,
    missionCode: null,
    missionTitle: null,
    missionAchieved: false,
    challengeable: false,
    recordPostId: 12,
  };
  render(
    <MemoryRouter>
      <RankingTable
        data={{
          entries: [row, { ...row, gameId: 102, ownerName: '다른 사장님', recordPostId: null }],
        }}
      />
    </MemoryRouter>,
  );
  expect(screen.getByText('연습 기록은 공개 공유 페이지를 열 수 없어요.')).toBeVisible();
  expect(screen.queryByRole('link', { name: /공유 기록/ })).not.toBeInTheDocument();
  expect(screen.getByText('공개 사장님').closest('tr')).not.toHaveClass('rank-linked');
  expect(screen.getByRole('link', { name: '인증글' })).toHaveAttribute('href', '/board/posts/12');
});

it('주간 게임 엔딩에서 확정된 순위를 보여 준다', async () => {
  const game = await api.startWeekly(
    { weekStart: weekDates()[0], ownerName: '', shopName: '' },
    'ending-test',
  );
  const key = 'sss-mock-games-v2';
  const db = JSON.parse(localStorage.getItem(key)!);
  db[game.gameId].game.status = 'ENDED';
  db[game.gameId].game.endingType = 'LONG_RUNNING';
  localStorage.setItem(key, JSON.stringify(db));
  window.history.replaceState(null, '', `/games/${game.gameId}`);
  render(<App />);
  expect(await screen.findByText(/주간 순위/, { selector: 'p' })).toHaveTextContent(
    '주간 순위 1위',
  );
});

afterEach(() => vi.restoreAllMocks());

it('주차 충돌을 알리고 영수증의 새 조건을 다시 불러온다', async () => {
  const actual = await api.weekly();
  const older = { ...actual, weekStart: weekDates()[1], areaName: '지난 주 조건' };
  vi.spyOn(api, 'weekly').mockResolvedValueOnce(older).mockResolvedValueOnce(actual);
  const conflict = new ApiError(
    409,
    '주간 도전이 바뀌었어요. 새 조건을 확인해 주세요.',
    'WEEK_CHANGED',
  );
  const start = vi.spyOn(api, 'startWeekly').mockRejectedValueOnce(conflict);
  window.history.replaceState(null, '', '/weekly');
  render(<App />);
  expect(await screen.findByText(/지난 주 조건/)).toBeVisible();
  fireEvent.click(screen.getByRole('button', { name: '도전 시작' }));
  expect(await screen.findByText(conflict.message)).toBeVisible();
  expect(await screen.findByText(new RegExp(actual.areaName))).toBeVisible();
  expect(start.mock.calls[0][0].weekStart).toBe(older.weekStart);
  expect(window.location.pathname).toBe('/weekly');
});

it('이번 주 소개 실패와 관계없이 실제 지난 주 순위 응답을 표시한다', async () => {
  const dates = weekDates();
  vi.spyOn(api, 'weekly').mockRejectedValue(
    new ApiError(503, '주간 도전 자료를 준비하고 있어요.', 'WEEKLY_UNAVAILABLE'),
  );
  const historical: RankingEntry = {
    gameId: 19,
    rank: 1,
    nickname: '별명',
    ownerName: '지난 주 사장님',
    shopName: '지난 주 가게',
    areaName: '상권',
    serviceName: '업종',
    endingType: 'SOLD',
    survivedQuarters: 4,
    totalProfit: 0,
    missionCode: null,
    missionTitle: null,
    missionAchieved: false,
    challengeable: false,
    recordPostId: null,
  };
  vi.spyOn(api, 'weeklyRankings').mockImplementation(async (week) => ({
    weekStart: week ?? dates[0],
    entries: week === dates[1] ? [historical] : [],
  }));
  window.history.replaceState(null, '', '/weekly');
  render(<App />);
  expect(await screen.findByRole('alert')).toHaveTextContent('주간 도전 자료를 준비하고 있어요.');
  fireEvent.change(await screen.findByLabelText('조회 주차 (최근 4주)'), {
    target: { value: dates[1] },
  });
  expect(await screen.findByText('지난 주 사장님')).toBeVisible();
});
