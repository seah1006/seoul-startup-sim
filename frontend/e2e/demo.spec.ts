import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { loadEnv } from 'vite';
import { guardWrites, isLoopback, openRankings } from './checks';

test.beforeEach(({ baseURL }) => {
  test.skip(
    !baseURL || !URL.canParse(baseURL) || !isLoopback(new URL(baseURL)),
    '쓰기 시연은 루프백 주소에서만 실행합니다.',
  );

  // `npm run dev`와 동일한 개발 모드에서 .env 파일 및 프로세스 환경 변수를 확인한다.
  const frontendDir = fileURLToPath(new URL('..', import.meta.url));
  const env = loadEnv('development', frontendDir, 'VITE_');
  const apiTarget = env.VITE_API_TARGET || 'http://localhost:8081';
  test.skip(
    !URL.canParse(apiTarget) || !isLoopback(new URL(apiTarget)),
    '쓰기 시연은 루프백 Vite API 프록시에서만 실행합니다.',
  );
});

test('게스트 창업 → 매각·공유 → 같은 조건 도전·비김 → 랭킹', async ({
  page,
  context,
  baseURL,
  request,
}) => {
  const target = new URL(baseURL!);
  const blocked = await guardWrites(context, target.origin);
  const owner = '시연 사장';
  const shop = `시연 가게 ${randomUUID().slice(0, 8)}`;
  const area = '망원역';
  const mission = '3년 버티기';
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const operation = page.getByRole('heading', { name: '이번 분기는 어떻게 운영할까요?' });
  const event = page.getByRole('region', { name: '전환점' });
  const receipt = page.getByRole('region', { name: '분기 결산 영수증' });

  await test.step('로컬 DB 확인 후 홈에서 게스트로 사장님·목표 만들기', async () => {
    const health = await request.get('/api/health/db');
    expect(health.status(), 'Vite 프록시를 통해 로컬 백엔드와 DB가 응답해야 합니다.').toBe(200);
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await expect(page.getByText('실제 데이터 모드', { exact: true })).toBeVisible();
    await page.getByRole('link', { name: '창업 시작' }).click();
    await expect(page.getByRole('heading', { name: '어떤 사장님이 될까요?' })).toBeVisible();
    await page.getByRole('textbox', { name: '사장님 이름' }).fill(owner);
    await button('후보 01').click();
    await button(mission).click();
    await expect(button(mission)).toHaveAttribute('aria-pressed', 'true');
    await button('확인하고 동네 찾기').click();
    await expect(page).toHaveURL(/\/games\/\d+$/);
  });

  await test.step('망원역 상권 검색, 지도에서 위치를 고르고 창업', async () => {
    await expect(
      page.getByRole('heading', { name: '첫 가게, 어느 동네가 좋을까요?' }),
    ).toBeVisible();
    const map = page.getByLabel('상권 지도', { exact: true });
    await expect(map).toBeVisible();
    await page.getByRole('textbox', { name: '상권 검색' }).fill(area);
    const [search] = await Promise.all([
      page.waitForResponse(
        (res) => new URL(res.url()).pathname === '/api/areas/search' && res.ok(),
      ),
      button('검색').click(),
    ]);
    const results: { name: string; centroid: { lng: number; lat: number } }[] = await search.json();
    const center = results.find((item) => item.name === area)?.centroid;
    if (!center) throw new Error(`${area} 상권의 지도 중심점이 없습니다.`);

    if (process.env.E2E_MAP_CLICK !== '0') {
      // 검색 결과를 누르면 카카오 지도가 이동한다. 이전 화면의 중심을 잘못 찍지 않도록
      // 새 중심으로 이동한 viewport의 상권 응답을 기다린다.
      await Promise.all([
        page.waitForResponse(
          (res) => {
            const url = new URL(res.url());
            if (url.pathname !== '/api/areas' || !res.ok()) return false;
            const [west, south, east, north] = (url.searchParams.get('bbox') || '')
              .split(',')
              .map(Number);
            return (
              Math.abs((west + east) / 2 - center.lng) < 0.0005 &&
              Math.abs((south + north) / 2 - center.lat) < 0.0005
            );
          },
          { timeout: 15_000 },
        ),
        button(area).click(),
      ]);
      await map.click();
    } else {
      // 키가 없는 실행에서는 앱의 접근 가능한 상권 중심점 선택 UI를 사용한다.
      await button(area).click();
      await button('선택 상권 중심점에 위치 지정').click();
    }
    await expect(page.getByRole('heading', { name: area, exact: true })).toBeVisible();
    await page.getByRole('textbox', { name: '가게 이름' }).fill(shop);
    await expect(page.getByText(/^선택 위치 /)).toBeVisible();
    await expect(page.getByRole('heading', { name: /^반경 300m 경쟁 점포 \d+곳$/ })).toBeVisible();
    await button('이곳에서 창업하기').click();
    await expect(page.getByRole('heading', { name: shop, level: 1 })).toBeVisible();
    await expect(page.getByRole('progressbar', { name: mission })).toBeVisible();
  });

  type Quarter = {
    receipt: string;
    event: { title: string; choice: string; result: string } | null;
  };
  const originalGamePath = new URL(page.url()).pathname;
  const originalId = originalGamePath.split('/').at(-1);
  const quartersToSell = 4;

  async function playQuarters(replay?: Quarter[]) {
    await expect(button('가게 매각하고 은퇴')).toBeDisabled();
    const history: Quarter[] = [];
    for (let index = 0; index < quartersToSell; index++) {
      const played = await test.step(`${index + 1}번째 분기`, async () => {
        await expect(operation).toBeVisible();
        await page.getByRole('combobox', { name: '가격 수준' }).selectOption('HIGH');
        await page.getByRole('spinbutton', { name: '직원 수' }).fill('1');
        await page.getByRole('spinbutton', { name: '분기 마케팅 예산 (원)' }).fill('0');
        await page.getByRole('combobox', { name: '사장님 활동' }).selectOption('REGULARS');
        await button('결정 저장하고 다음 분기').click();
        await expect(receipt.getByRole('heading', { name: shop })).toBeVisible();
        await expect(receipt.getByText('매출', { exact: true })).toBeVisible();
        await expect(receipt.getByText('순이익', { exact: true })).toBeVisible();
        await expect(receipt.getByText(/^\d{4}년 \d분기 결산/)).toBeVisible();
        const ending = replay?.[index];
        if (ending) await expect(receipt).toHaveText(ending.receipt, { useInnerText: true });
        const played: Quarter = { receipt: await receipt.innerText(), event: null };
        expect(history.map((item) => item.receipt)).not.toContain(played.receipt);
        await button('다음 운영 계획').click();
        await expect(operation.or(event)).toBeVisible();
        if (ending) expect(await event.isVisible()).toBe(ending.event !== null);
        if (await event.isVisible()) {
          const choiceButton = ending?.event
            ? event.getByRole('button', { name: ending.event.choice, exact: true })
            : event.getByRole('button').first();
          await expect(choiceButton).toBeEnabled();
          const title = await event.getByRole('heading').first().innerText();
          const choice = await choiceButton.innerText();
          await choiceButton.click();
          const result = event.getByText(/^(성공|실패) · /);
          await expect(result).toBeVisible();
          played.event = { title, choice, result: await result.innerText() };
          if (ending) expect(played.event).toEqual(ending.event);
          await event.getByRole('button', { name: '운영 계획으로' }).click();
        }
        await expect(operation).toBeVisible();
        return played;
      });
      history.push(played);
    }
    return history;
  }

  async function sell() {
    await button('가게 매각하고 은퇴').click();
    await page
      .getByRole('dialog', { name: '가게를 매각하고 은퇴할까요?' })
      .getByRole('button', { name: '매각 확정' })
      .click();
    await expect(page.getByRole('heading', { name: '가게를 매각하고 은퇴했어요' })).toBeVisible();
  }

  const original = await test.step('원본 4분기 운영·결산·사건 선택', () => playQuarters());

  await test.step('매각 확정, 엔딩 요약과 공개 공유 페이지 검증', async () => {
    await sell();
    await expect(page.getByText(`${owner} 사장님의 ${shop}`)).toBeVisible();
    await expect(page.getByText(/^누적 순이익\s*-?[\d,]/)).toBeVisible();
    const share = page.getByRole('link', { name: '공유 페이지' });
    await expect(share).toHaveAttribute('href', `/share/${originalId}`);
    await share.click();
    await expect(page).toHaveURL(new URL(`/share/${originalId}`, target).href);
    await expect(page.getByRole('heading', { name: shop, level: 1 })).toBeVisible();
    await expect(page.getByText(owner, { exact: true })).toBeVisible();
    await expect(page.getByText('누적 순이익', { exact: true })).toBeVisible();
  });

  await test.step('공유 페이지에서 같은 조건으로 도전, 원본 요약과 도전 띠 확인', async () => {
    const challengePath = `/challenge/${originalId}`;
    const challengeLink = page.getByRole('link', { name: '같은 조건으로 도전' });
    await expect(challengeLink).toHaveAttribute('href', challengePath);
    await challengeLink.click();
    await expect(page).toHaveURL(new URL(challengePath, target).href);
    await expect(page.getByRole('heading', { name: '같은 조건으로 도전' })).toBeVisible();
    await expect(page.getByRole('heading', { name: shop, level: 2 })).toBeVisible();
    await expect(
      page.getByText(new RegExp(`매각 · 생존 ${quartersToSell}분기 · 누적 순이익`)),
    ).toBeVisible();
    await expect(page.getByText(`목표: ${mission} · 미달성`)).toBeVisible();
    await expect(page.getByRole('textbox', { name: '사장님 이름' })).toHaveValue(owner);
    await expect(page.getByRole('textbox', { name: '가게 이름' })).toHaveValue(shop);
    await button('도전 시작').click();
    await expect(page).toHaveURL(/\/games\/\d+$/);
    expect(new URL(page.url()).pathname).not.toBe(originalGamePath);
    await expect(
      page.getByText(new RegExp(`기록에 도전 중 · 목표선 생존 ${quartersToSell}분기 · 순이익`)),
    ).toBeVisible();
  });

  // 매각하려면 최소 4분기가 필요하며, 비김을 검증하려면 원본과 같은 시점에 매각해야 한다.
  await test.step('도전 4분기 재현: 같은 운영 결정·사건 선택, 같은 결산과 사건 결과', () =>
    playQuarters(original));

  await test.step('도전 매각 후 원본 vs 나 비교표와 비김 확인', async () => {
    await sell();
    await expect(page.getByRole('heading', { name: '원본 vs 나' })).toBeVisible();
    const comparison = page.getByRole('table').filter({
      has: page.getByRole('columnheader', { name: '원본', exact: true }),
    });
    await expect(comparison.getByRole('columnheader', { name: '나', exact: true })).toBeVisible();
    for (const metric of ['생존', '누적 순이익', '최고 분기 순이익', '매장 수']) {
      const row = comparison.getByRole('row').filter({
        has: page.getByRole('rowheader', { name: metric, exact: true }),
      });
      const values = row.getByRole('cell');
      await expect(values).toHaveCount(2);
      const originalValue = await values.nth(0).innerText();
      expect(originalValue).toMatch(/\d/);
      await expect(values.nth(1)).toHaveText(originalValue);
    }
    await expect(page.getByText('비겼어요', { exact: true })).toBeVisible();
  });

  await test.step('홈으로 돌아와 랭킹 열기', async () => {
    await page.getByRole('link', { name: '골목장부', exact: true }).click();
    await openRankings(page);
  });
  expect(blocked, '로컬 시연 도중 발생한 외부 쓰기 시도').toEqual([]);
});
