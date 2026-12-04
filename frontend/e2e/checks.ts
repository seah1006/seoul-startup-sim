import { expect, type BrowserContext, type Page } from '@playwright/test';

export function isLoopback(url: URL) {
  return (
    ['http:', 'https:'].includes(url.protocol) &&
    ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname)
  );
}

export async function guardWrites(context: BrowserContext, writableOrigin?: string) {
  const blocked: string[] = [];
  await context.route('**/*', (route) => {
    const req = route.request();
    const url = new URL(req.url());
    if (['GET', 'HEAD', 'OPTIONS'].includes(req.method())) return route.continue();
    if (writableOrigin === url.origin && isLoopback(url)) return route.continue();
    blocked.push(`${req.method()} ${url.pathname}`);
    return route.abort('blockedbyclient');
  });
  return blocked;
}

export async function openRankings(page: Page) {
  await page.getByRole('link', { name: '전체 랭킹 보기' }).click();
  await expect(page).toHaveURL(/\/rankings$/);
  await expect(page.getByRole('heading', { name: '골목장부 랭킹' })).toBeVisible();
  await expect(
    page
      .getByRole('columnheader', { name: '사장님 / 가게' })
      .or(page.getByText('이 날짜의 창업 기록이 아직 없어요.')),
  ).toBeVisible();
}
