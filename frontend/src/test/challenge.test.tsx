import { afterEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { api, guestStorageKey } from '../api/client';
import { mockRequest, sampleResult } from '../api/mock';
import type { GameState } from '../api/types';
import Challenge from '../pages/Challenge';
import Game from '../pages/GamePage';
import { EndingScreen, TurningPointCard } from '../components/GameMilestones';
import { RankingPreview } from '../components/Rankings';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  localStorage.clear();
});

async function start(missionCode = 'SURVIVE_3Y') {
  const created = await api.create({
    ownerName: '원본 사장님',
    background: 'LOCAL',
    candidateId: 'c1',
    candidateSeed: 123,
    focusStats: [],
    missionCode: missionCode as GameState['mission']['code'],
  });
  return api.shop(created.gameId, {
    areaCode: '3110001',
    serviceCode: 'CS100010',
    shopName: '테스트 가게',
    lng: 127,
    lat: 38,
  });
}
async function next(game: GameState) {
  await api.decision(game, {
    priceLevel: 'NORMAL',
    openHours: 10,
    staff: 2,
    marketingBudget: 0,
    ownerActivity: 'REST',
  });
  return (
    await mockRequest<{ game: GameState; result: typeof sampleResult }>(
      `/games/${game.gameId}/advance`,
      'POST',
      { expectedVersion: game.version },
    )
  ).game;
}
async function end(game: GameState) {
  for (let i = 0; i < 4; i++) {
    game = await next(game);
    if (game.pendingTurningPoint) game = (await api.choose(game.gameId, 2)).game;
  }
  return api.sell(game.gameId, game.version);
}

it('공개 도전 영수증에서 기본 이름을 제시하고 게스트 도전으로 이동해 목표선을 표시한다', async () => {
  const original = await end(await start());
  localStorage.removeItem(guestStorageKey);
  render(
    <MemoryRouter initialEntries={[`/challenge/${original.gameId}`]}>
      <Routes>
        <Route path="/challenge/:id" element={<Challenge />} />
        <Route path="/games/:id" element={<Game />} />
      </Routes>
    </MemoryRouter>,
  );
  expect(await screen.findByLabelText('사장님 이름')).toHaveValue('원본 사장님');
  expect(screen.getByLabelText('가게 이름')).toHaveValue('테스트 가게');
  expect(localStorage.getItem(guestStorageKey)).toBeNull();
  fireEvent.change(screen.getByLabelText('가게 이름'), { target: { value: '도전 가게' } });
  fireEvent.click(screen.getByRole('button', { name: '도전 시작' }));
  expect(await screen.findByRole('heading', { name: '도전 가게' })).toBeInTheDocument();
  expect(screen.getByText(/기록에 도전 중 · 목표선 생존/)).toBeInTheDocument();
  expect(localStorage.getItem(guestStorageKey)).toBeTruthy();
});

it('같은 선택으로 끝낸 도전의 원본 대비 비교표는 비김을 표시한다', async () => {
  const original = await end(await start());
  const challenge = await api.startChallenge(
    String(original.gameId),
    { ownerName: '', shopName: '' },
    'repeat',
  );
  expect(
    await api.startChallenge(String(original.gameId), { ownerName: '', shopName: '' }, 'repeat'),
  ).toEqual(challenge);
  const game = await end(challenge);
  render(
    <MemoryRouter>
      <EndingScreen game={game} />
    </MemoryRouter>,
  );
  expect(await screen.findByRole('heading', { name: '원본 vs 나' })).toBeInTheDocument();
  const table = within(screen.getByRole('table'));
  expect(table.getByRole('rowheader', { name: '누적 순이익' })).toBeInTheDocument();
  expect(table.getByRole('rowheader', { name: '최고 분기 순이익' })).toBeInTheDocument();
  expect(table.getByRole('rowheader', { name: '매장 수' }).closest('tr')).toHaveTextContent(
    '1곳1곳',
  );
  expect(screen.getByText('비겼어요')).toBeInTheDocument();
});

it('2호점 선택 결과에 목표 달성 배너를 표시하고 다음 2호점 사건은 다시 알리지 않는다', async () => {
  let game = await next(await start('SECOND_SHOP'));
  game = await next((await api.choose(game.gameId, 2)).game);
  const onGame = vi.fn();
  render(<TurningPointCard game={game} onGame={onGame} />);
  fireEvent.click(await screen.findByRole('button', { name: '2호점을 연다' }));
  expect(await screen.findByRole('status')).toHaveTextContent('목표 달성');
  fireEvent.click(screen.getByRole('button', { name: '운영 계획으로' }));
  game = onGame.mock.calls[0][0];
  for (let i = 0; i < 4; i++) {
    game = await next(game);
    if (i < 3) game = (await api.choose(game.gameId, 2)).game;
  }
  expect((await api.choose(game.gameId, 1)).missionEvent).toBeNull();
});

it('랭킹과 엔딩은 도전 불가 기록의 링크를 숨긴다', async () => {
  const original = await end(await start());
  const ranking = await api.rankings();
  const eligible = ranking.entries.find((entry) => entry.gameId === original.gameId)!;
  const legacy = ranking.entries.find((entry) => !entry.challengeable)!;
  expect(eligible.challengeable).toBe(true);
  vi.spyOn(api, 'rankings').mockResolvedValue({ ...ranking, entries: [eligible, legacy] });
  const preview = render(
    <MemoryRouter>
      <RankingPreview />
    </MemoryRouter>,
  );
  expect(await screen.findByRole('link', { name: '같은 조건으로 도전' })).toHaveAttribute(
    'href',
    `/challenge/${original.gameId}`,
  );
  preview.unmount();
  const summary = await api.summary(original.gameId);
  vi.spyOn(api, 'summary').mockResolvedValue({ ...summary, challengeable: false });
  render(
    <MemoryRouter>
      <EndingScreen game={original} />
    </MemoryRouter>,
  );
  await screen.findByRole('button', { name: '공유하기' });
  expect(screen.queryByRole('link', { name: '같은 조건으로 도전' })).not.toBeInTheDocument();
});
