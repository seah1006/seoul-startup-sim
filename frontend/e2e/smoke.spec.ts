import { expect, test } from '@playwright/test';
import { guardWrites, openRankings } from './checks';

test('홈·랭킹·커뮤니티·상권 지도 데이터·DB 헬스 (읽기 전용)', async ({
  page,
  context,
  request,
}) => {
  const blocked = await guardWrites(context);
  try {
    await test.step('홈과 랭킹 로드', async () => {
      await page.goto('/', { waitUntil: 'domcontentloaded' });
      await expect(
        page.getByRole('heading', { name: '서울 골목에 가게 하나 차려 보기' }),
      ).toBeVisible();
      await expect(page.getByRole('link', { name: '창업 시작' })).toBeVisible();
      await expect(page.getByText('실제 데이터 모드', { exact: true })).toBeVisible();
      await openRankings(page);
    });

    await test.step('커뮤니티 목록 로드 (게시글 상세는 열지 않음)', async () => {
      await page.getByRole('link', { name: '커뮤니티', exact: true }).click();
      await expect(page.getByRole('heading', { name: '사장님 커뮤니티' })).toBeVisible();
      await expect(page.getByText(/^게시글 [\d,]+건$/)).toBeVisible();
      await expect(
        page
          .getByRole('list', { name: '게시글 목록' })
          .or(page.getByText('조건에 맞는 게시글이 없습니다.')),
      ).toBeVisible();
    });

    await test.step('상권 지도 GeoJSON 조회 (창업 화면은 열지 않음)', async () => {
      const areas = await request.get('/api/areas', {
        params: { bbox: '126.899,37.551,126.916,37.562', zoom: 15 },
      });
      expect(areas.status()).toBe(200);
      const geojson = await areas.json();
      expect(geojson.type).toBe('FeatureCollection');
      expect(geojson.features.length).toBeGreaterThan(0);
      expect(geojson.features[0]).toMatchObject({
        type: 'Feature',
        properties: { areaCode: expect.any(String) },
        geometry: {
          type: expect.stringMatching(/^(Multi)?Polygon$/),
          coordinates: expect.any(Array),
        },
      });
      expect(geojson.features[0].geometry.coordinates.length).toBeGreaterThan(0);
    });

    await test.step('DB 및 PostGIS 헬스 조회', async () => {
      const health = await request.get('/api/health/db');
      expect(health.status()).toBe(200);
      expect(await health.json()).toMatchObject({
        status: 'UP',
        postgisVersion: expect.stringMatching(/\S/),
      });
    });
  } finally {
    expect(blocked, '스모크 도중 발생한 쓰기 시도').toEqual([]);
  }
});
