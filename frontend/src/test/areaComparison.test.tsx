import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api, useMock } from '../api/client';
import { areas, mockRequest } from '../api/mock';
import type { Area, GameState, Report } from '../api/types';
import ShopSetup from '../pages/ShopSetup';

const [mangwon, seongsu] = areas;
const third: Area = { ...seongsu, areaCode: 'demo-3', name: '연남 연습 상권' };
const button = (name: string) => screen.getByRole('button', { name });
const firstReceipt = () => screen.getByRole('region', { name: `기준 상권 ${mangwon.name}` });
const secondReceipt = (area = seongsu) =>
  screen.getByRole('region', { name: `두 번째 상권 ${area.name}` });
const difference = () => screen.getByRole('region', { name: '차이' });
const cell = (receipt: HTMLElement, name: string) =>
  within(receipt).getByText(name).nextElementSibling;

afterEach(() => vi.restoreAllMocks());

async function setUp() {
  const game = await mockRequest<GameState>('/games', 'POST', {
    ownerName: '비교 사장',
    background: 'LOCAL',
    candidateId: 'c1',
    candidateSeed: 123,
    focusStats: [],
  });
  render(<ShopSetup game={game} onGame={vi.fn()} />);
  fireEvent.change(screen.getByRole('textbox', { name: '상권 검색' }), {
    target: { value: '망원' },
  });
  fireEvent.click(button('검색'));
  fireEvent.click(await screen.findByRole('button', { name: mangwon.name }));
  fireEvent.click(button('비교에 추가'));
  return game;
}

async function search(query: string) {
  fireEvent.change(screen.getByRole('textbox', { name: '두 번째 상권 검색' }), {
    target: { value: query },
  });
  fireEvent.click(button('검색'));
}

async function pick(area = seongsu) {
  await search(area.name);
  fireEvent.click(
    await screen.findByRole('button', { name: `${area.name} · ${area.districtName}` }),
  );
}

describe('상권 두 곳 비교', () => {
  it('목 API로 서로 다른 상권을 추가하고 두 번째 상권 또는 비교 전체를 해제한다', async () => {
    expect(useMock).toBe(true);
    await setUp();
    expect(screen.getByRole('textbox', { name: '두 번째 상권 검색' })).toHaveFocus();
    await search(mangwon.name);
    expect(await screen.findByText('비교할 다른 상권이 없습니다.')).toBeInTheDocument();
    await pick();
    expect(screen.getByRole('heading', { name: '비교 결과' })).toHaveFocus();
    await waitFor(() =>
      expect(cell(secondReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('3곳'),
    );
    expect(screen.getByText(/리포트 · 목 데이터/)).toBeInTheDocument();
    expect(cell(firstReceipt(), '유동인구 순위')).toHaveTextContent('서울 상위 35%');
    expect(cell(secondReceipt(), '분기 매출')).toHaveTextContent('18억 2,000만 원추정치');
    expect(cell(difference(), '분기 매출')).toHaveTextContent('0원추정치 포함');
    fireEvent.click(button('두 번째 상권 해제'));
    expect(screen.queryByRole('heading', { name: '비교 결과' })).not.toBeInTheDocument();
    await pick();
    await waitFor(() =>
      expect(cell(secondReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('3곳'),
    );
    fireEvent.click(button('비교 해제'));
    expect(screen.getByRole('heading', { name: mangwon.name })).toBeInTheDocument();
    expect(button('비교에 추가')).toHaveFocus();
  });

  it('두 번째 상권을 교체하면 이전 응답을 무시하고 방향이 있는 차이를 표시한다', async () => {
    const searchApi = api.search;
    vi.spyOn(api, 'search').mockImplementation((q) =>
      q === third.name ? Promise.resolve([third]) : searchApi(q),
    );
    const getReport = api.report;
    let finishOld!: (report: Report) => void;
    const old = new Promise<Report>((resolve) => {
      finishOld = resolve;
    });
    vi.spyOn(api, 'report').mockImplementation(async (code, quarter) => {
      if (code === seongsu.areaCode) return old;
      const report = await getReport(mangwon.areaCode, quarter);
      return code === third.areaCode
        ? {
            ...report,
            areaCode: code,
            floatingPopulationTopPct: 20,
            industries: report.industries.map((row) => ({
              ...row,
              openingRatePct: 3.25,
              storeCount: 45,
            })),
          }
        : report;
    });
    const game = await setUp();
    await pick();
    expect(cell(secondReceipt(), '점포 수')).toHaveTextContent('불러오는 중');
    await pick(third);
    expect(
      screen.queryByRole('region', { name: `두 번째 상권 ${seongsu.name}` }),
    ).not.toBeInTheDocument();
    await waitFor(() => expect(cell(secondReceipt(third), '점포 수')).toHaveTextContent('45곳'));
    expect(cell(difference(), '점포 수')).toHaveTextContent('+3곳');
    expect(cell(difference(), '유동인구 순위')).toHaveTextContent('-15%p');
    expect(cell(difference(), '개업률')).toHaveTextContent('+0.25%p');
    const staleReport = await getReport(seongsu.areaCode, game.currentQuarter);
    await act(async () => finishOld(staleReport));
    expect(cell(secondReceipt(third), '점포 수')).toHaveTextContent('45곳');
  });

  it('자료 없음과 경쟁 점포 조회 상한을 구별하고 최신 자료 기준을 안내한다', async () => {
    const getReport = api.report;
    vi.spyOn(api, 'report').mockImplementation(async (code, quarter) => {
      const report = await getReport(code, quarter);
      return {
        ...report,
        floatingPopulationTopPct: null,
        industries: report.industries.map((row) => ({
          ...row,
          storeCount: null,
          franchiseCount: null,
          openingRatePct: null,
          closingRatePct: null,
          quarterSales: null,
        })),
      };
    });
    vi.spyOn(api, 'stores').mockImplementation(async (code) => ({
      count: code === mangwon.areaCode ? 100 : 0,
      stores: [],
    }));
    await setUp();
    await pick();
    await waitFor(() =>
      expect(cell(firstReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('100곳 이상'),
    );
    expect(cell(secondReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('0곳');
    expect(cell(difference(), '반경 300m 경쟁 점포')).toHaveTextContent('비교 불가(100곳 이상)');
    expect(screen.getByText(/경쟁 점포는 최신 상가업소 자료 기준이며/)).toBeInTheDocument();
    for (const label of ['분기 매출', '유동인구 순위', '점포 수', '프랜차이즈 수', '개업률']) {
      expect(cell(firstReceipt(), label)).toHaveTextContent('자료 없음');
      expect(cell(secondReceipt(), label)).toHaveTextContent('자료 없음');
      expect(cell(difference(), label)).toHaveTextContent('자료 없음');
    }
    expect(within(firstReceipt()).queryByText('추정치')).not.toBeInTheDocument();
  });

  it.each([
    { first: 10, second: 0, expectedDifference: '-10곳' },
    { first: 0, second: 0, expectedDifference: '0곳' },
    { first: 10, second: null, expectedDifference: '자료 없음' },
  ])(
    '점포 $first / $second 비교에서 0과 누락을 구분한다',
    async ({ first, second, expectedDifference }) => {
      const getReport = api.report;
      vi.spyOn(api, 'report').mockImplementation(async (code, quarter) => {
        const data = await getReport(code, quarter);
        const isFirst = code === mangwon.areaCode;
        return {
          ...data,
          floatingPopulation: isFirst ? null : 0,
          floatingPopulationTopPct: isFirst ? 1 : 90,
          industries: data.industries.map((row) => ({
            ...row,
            storeCount: isFirst ? first : second,
            franchiseCount: isFirst ? null : 0,
            openingRatePct: isFirst ? 0 : 3,
          })),
        };
      });
      await setUp();
      await pick();
      await waitFor(() =>
        expect(cell(secondReceipt(), '프랜차이즈 수')).toHaveTextContent(/^0곳$/),
      );
      expect(cell(firstReceipt(), '점포 수')).toHaveTextContent(`${first}곳`);
      expect(cell(firstReceipt(), '프랜차이즈 수')).toHaveTextContent('자료 없음');
      expect(cell(secondReceipt(), '점포 수')).toHaveTextContent(
        second === null ? '자료 없음' : `${second}곳`,
      );
      expect(cell(difference(), '점포 수')).toHaveTextContent(expectedDifference);
      expect(cell(firstReceipt(), '유동인구 순위')).toHaveTextContent('자료 없음');
      expect(cell(secondReceipt(), '유동인구 순위')).toHaveTextContent('서울 상위 90%');
      for (const label of ['프랜차이즈 수', '유동인구 순위']) {
        expect(cell(difference(), label)).toHaveTextContent('자료 없음');
      }
      expect(cell(firstReceipt(), '개업률')).toHaveTextContent('0%');
      expect(cell(difference(), '개업률')).toHaveTextContent('+3%p');
    },
  );

  it.each([
    { area: mangwon, resource: '리포트' },
    { area: seongsu, resource: '리포트' },
    { area: mangwon, resource: '경쟁 점포' },
    { area: seongsu, resource: '경쟁 점포' },
  ])(
    '$area.name $resource 조회에 실패하면 해당 요청만 다시 시도한다',
    async ({ area, resource }) => {
      const getReport = api.report;
      const getStores = api.stores;
      let rejectOnce = true;
      const report = vi.spyOn(api, 'report').mockImplementation(async (code, quarter) => {
        if (code === area.areaCode && resource === '리포트' && rejectOnce) {
          rejectOnce = false;
          throw Error('리포트 조회 실패');
        }
        return getReport(code, quarter);
      });
      const stores = vi.spyOn(api, 'stores').mockImplementation(async (code, service, lng, lat) => {
        if (code === area.areaCode && resource === '경쟁 점포' && rejectOnce) {
          rejectOnce = false;
          throw Error('경쟁 점포 조회 실패');
        }
        return getStores(code, service, lng, lat);
      });
      await setUp();
      await pick();
      const firstFailed = area.areaCode === mangwon.areaCode;
      const failedReceipt = firstFailed ? firstReceipt() : secondReceipt();
      const healthyReceipt = firstFailed ? secondReceipt() : firstReceipt();
      const retryName = '불러오지 못했어요 · 다시 시도';
      const metric = resource === '리포트' ? '점포 수' : '반경 300m 경쟁 점포';
      const count = resource === '리포트' ? '42곳' : '3곳';
      const retry = await within(failedReceipt).findByRole('button', { name: retryName });
      await waitFor(() => expect(cell(healthyReceipt, metric)).toHaveTextContent(count));
      expect(cell(failedReceipt, metric)).toHaveTextContent('조회 실패');
      expect(cell(difference(), metric)).toHaveTextContent('조회 실패');
      expect(
        within(healthyReceipt).queryByRole('button', { name: retryName }),
      ).not.toBeInTheDocument();
      fireEvent.click(retry);
      await waitFor(() => expect(cell(failedReceipt, metric)).toHaveTextContent(count));
      expect(cell(difference(), metric)).toHaveTextContent('0곳');
      expect(
        within(failedReceipt).queryByRole('button', { name: retryName }),
      ).not.toBeInTheDocument();
      for (const { areaCode } of areas) {
        expect(report.mock.calls.filter(([code]) => code === areaCode)).toHaveLength(
          areaCode === area.areaCode && resource === '리포트' ? 2 : 1,
        );
        expect(stores.mock.calls.filter(([code]) => code === areaCode)).toHaveLength(
          areaCode === area.areaCode && resource === '경쟁 점포' ? 2 : 1,
        );
      }
    },
  );

  it('업종을 바꾸면 같은 분기의 리포트를 재사용하고 두 중심점의 경쟁 점포를 새로 조회한다', async () => {
    const getReport = api.report;
    const report = vi.spyOn(api, 'report').mockImplementation(async (code, quarter) => {
      const data = await getReport(code, quarter);
      return {
        ...data,
        industries: data.industries.filter((item) => item.serviceCode === 'CS100010'),
      };
    });
    const stores = vi.spyOn(api, 'stores');
    const game = await setUp();
    await pick();
    await waitFor(() =>
      expect(cell(secondReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('3곳'),
    );
    fireEvent.change(screen.getByRole('combobox', { name: '업종' }), {
      target: { value: 'CS100001' },
    });
    expect(cell(firstReceipt(), '분기 매출')).toHaveTextContent('자료 없음');
    expect(cell(firstReceipt(), '유동인구 순위')).toHaveTextContent('서울 상위 35%');
    await waitFor(() =>
      expect(cell(secondReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('3곳'),
    );
    for (const { areaCode, centroid } of [mangwon, seongsu]) {
      expect(report).toHaveBeenCalledWith(areaCode, game.currentQuarter);
      expect(stores).toHaveBeenCalledWith(areaCode, 'CS100001', centroid.lng, centroid.lat);
    }
    expect(report).toHaveBeenCalledTimes(2);
  });

  it.each([mangwon, seongsu])('$name에서 바로 창업 위치 선택으로 돌아간다', async (area) => {
    await setUp();
    await pick();
    await waitFor(() =>
      expect(cell(secondReceipt(), '반경 300m 경쟁 점포')).toHaveTextContent('3곳'),
    );
    fireEvent.click(button(`${area.name}에서 창업 위치 선택`));
    expect(screen.getByRole('heading', { name: area.name })).toBeInTheDocument();
    expect(button('선택 상권 중심점에 위치 지정')).toHaveFocus();
    expect(screen.queryByText(/^선택 위치 /)).not.toBeInTheDocument();
    fireEvent.click(button('선택 상권 중심점에 위치 지정'));
    expect(
      screen.getByText(
        `선택 위치 ${area.centroid.lat.toFixed(5)}, ${area.centroid.lng.toFixed(5)}`,
      ),
    ).toBeInTheDocument();
    expect(
      await screen.findByRole('heading', { name: '반경 300m 경쟁 점포 3곳' }),
    ).toBeInTheDocument();
  });
});
