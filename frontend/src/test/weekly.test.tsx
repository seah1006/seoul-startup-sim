import { fireEvent, render, screen, within } from '@testing-library/react';
import { beforeEach, expect, it } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import App from '../App';
import { api } from '../api/client';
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
  const names = { ownerName: '주간 시험 사장님', shopName: '정산한 주간 점포' };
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
  expect(await screen.findByRole('link', { name: '주간 시험 사장님의 공유 기록' })).toHaveAttribute(
    'href',
    `/share/${game.gameId}`,
  );
  fireEvent.change(screen.getByLabelText('조회 주차 (최근 4주)'), {
    target: { value: weekDates()[1] },
  });
  expect(await screen.findByText('이 주에 완료한 기록이 없어요.')).toBeVisible();
});

it('공개 인증글이 있을 때만 링크를 표시하고 모든 기록에 공유 링크를 표시한다', () => {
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
  expect(screen.getByRole('link', { name: '공개 사장님의 공유 기록' })).toHaveAttribute(
    'href',
    '/share/101',
  );
  expect(screen.getByRole('link', { name: '다른 사장님의 공유 기록' })).toHaveAttribute(
    'href',
    '/share/102',
  );
  expect(screen.getByRole('link', { name: '인증글' })).toHaveAttribute('href', '/board/posts/12');
});

it('주간 게임 엔딩에서 확정된 순위를 보여 준다', async () => {
  const game = await api.startWeekly({ ownerName: '', shopName: '' }, 'ending-test');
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
