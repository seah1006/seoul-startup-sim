import { weekDates } from '../../week';
import { mockRecordPostId } from './board';
import { mockUser } from './auth';
import { money } from '../../components/ResultCard';
import type { ChallengePreview, Mission, MissionState } from '../types';
import type {
  Area,
  AreaCollection,
  Background,
  Candidate,
  Decision,
  GameState,
  Industry,
  OwnerInput,
  QuarterResult,
  Report,
  ShopInput,
  Stat,
  Stores,
  TurningPoint,
  RecordSnapshot,
  GameSummary,
  RankingEntry,
  WeeklyPreview,
} from '../types';
export const missions: Mission[] = [
  {
    code: 'SURVIVE_3Y',
    title: '3년 버티기',
    description: '12분기 동안 가게를 지키세요.',
    targetLabel: '12분기',
  },
  {
    code: 'PROFIT_100M',
    title: '누적 순이익 1억',
    description: '누적 순이익 1억 원을 달성하세요.',
    targetLabel: '1억 원',
  },
  {
    code: 'AREA_TOP3',
    title: '동네 5위 안',
    description: '상권 내 같은 업종 5위 안에 들어보세요.',
    targetLabel: '5위 이내',
  },
  {
    code: 'BLACK_4',
    title: '4분기 연속 흑자',
    description: '4분기 연속으로 순이익을 남기세요.',
    targetLabel: '4분기 연속',
  },
  {
    code: 'SECOND_SHOP',
    title: '2호점 열기',
    description: '매장을 2곳 이상으로 늘리세요.',
    targetLabel: '2곳',
  },
];
function missionLabel(code: MissionState['code'], current: number | null): string {
  switch (code) {
    case 'PROFIT_100M':
      return money(current ?? 0) + ' / 1억 원';
    case 'AREA_TOP3':
      return (current !== null ? current + '위' : '순위 없음') + ' / 5위 이내';
    case 'SURVIVE_3Y':
      return (current ?? 0) + ' / 12분기';
    case 'BLACK_4':
      return (current ?? 0) + ' / 4분기';
    case 'SECOND_SHOP':
      return (current ?? 0) + ' / 2곳';
  }
}
function mockPoint(turn: number, branchMission = false): TurningPoint {
  if (branchMission && turn % 4 === 2)
    return {
      gameTurningPointId: turn,
      code: 'TP_BRANCH_OFFER',
      title: '2호점 제안',
      description: '두 번째 가게를 열 기회가 왔어요.',
      tier: 'MAJOR',
      source: 'STORY',
      dataNote: null,
      options: [
        {
          optionId: 1,
          label: '2호점을 연다',
          successRatePct: 100,
          onSuccess: '매장 수 +1',
          onFail: '변화 없음',
        },
        {
          optionId: 2,
          label: '지금 가게를 유지한다',
          successRatePct: 100,
          onSuccess: '변화 없음',
          onFail: '변화 없음',
        },
      ],
    };
  const major = turn % 4 === 2;
  const data = !major && turn % 3 === 1;
  const sales = data && turn % 2 === 0;
  const labels = data
    ? sales
      ? ['가격 인하', '메뉴 정비', '버티기']
      : ['차별화 마케팅', '단골 이벤트', '그대로']
    : ['행사에 참여한다', '가게 운영에 집중한다'];
  return {
    gameTurningPointId: turn,
    code: data ? (sales ? 'SALES_DOWN' : 'NEW_STORES') : 'LOCAL_EVENT',
    tier: major ? 'MAJOR' : 'MINOR',
    source: data ? 'DATA' : 'STORY',
    dataNote: data ? '연습용 가상 상권 데이터입니다. 실제 서울시 통계가 아닙니다.' : null,
    title: data
      ? sales
        ? '같은 업종 매출이 줄었습니다'
        : '같은 업종 가게가 새로 열었습니다'
      : '동네 행사 참여 제안',
    description: data
      ? sales
        ? '이 상권의 매출이 12% 줄었습니다. 하락분은 결산에 반영되어 있으며, 선택은 대응 효과만 더합니다.'
        : '같은 업종 가게가 3곳 열렸습니다. 우리 가게의 대응을 골라 주세요.'
      : '이웃에게 가게를 알릴 기회가 찾아왔습니다.',
    options: labels.map((label, index) => ({
      optionId: index + 1,
      label,
      successRatePct: index === 0 ? 70 : 100,
      onSuccess:
        index === 0 ? '보유금 +300만 원' : data && index === 1 ? '보유금 +100만 원' : '변화 없음',
      onFail: index === 0 ? '보유금 -100만 원' : '변화 없음',
    })),
  };
}
function initialMission(code = 'SURVIVE_3Y'): MissionState {
  const definition = missions.find((m) => m.code === code);
  if (!definition)
    throw Object.assign(new Error('목표를 확인해 주세요.'), {
      status: 400,
      code: 'VALIDATION_FAILED',
    });
  const index = missions.indexOf(definition);
  const current = index === 2 ? null : index === 4 ? 1 : 0;
  return {
    code: definition.code,
    title: definition.title,
    description: definition.description,
    achieved: false,
    achievedTurn: null,
    progress: {
      current,
      target: [12, 100000000, 5, 4, 2][index],
      unit: (['QUARTER', 'KRW', 'RANK', 'STREAK', 'SHOP'] as const)[index],
      label: missionLabel(definition.code, current),
    },
  };
}
export const industries: Industry[] = [
  '한식음식점',
  '중식음식점',
  '일식음식점',
  '양식음식점',
  '제과점',
  '패스트푸드점',
  '치킨전문점',
  '분식전문점',
  '호프-간이주점',
  '커피-음료',
].map((name, i) => ({
  serviceCode: `CS1000${String(i + 1).padStart(2, '0')}`,
  name,
  category: 'FOOD',
  playable: true,
}));
export const areas: Area[] = [
  {
    areaCode: 'demo-1',
    name: '망원동 연습 상권',
    districtName: '마포구',
    areaTypeName: '연습용',
    centroid: { lng: 126.905, lat: 37.556 },
  },
  {
    areaCode: 'demo-2',
    name: '성수동 연습 상권',
    districtName: '성동구',
    areaTypeName: '연습용',
    centroid: { lng: 127.055, lat: 37.544 },
  },
];
export const polygons: AreaCollection = {
  type: 'FeatureCollection',
  truncated: false,
  features: areas.map((a) => ({
    type: 'Feature',
    properties: a,
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [a.centroid.lng - 0.003, a.centroid.lat - 0.002],
          [a.centroid.lng + 0.003, a.centroid.lat - 0.002],
          [a.centroid.lng + 0.003, a.centroid.lat + 0.002],
          [a.centroid.lng - 0.003, a.centroid.lat + 0.002],
          [a.centroid.lng - 0.003, a.centroid.lat - 0.002],
        ],
      ],
    },
  })),
};
export function candidates(background: Background, seed: number): Candidate[] {
  const bases = {
    OFFICE_WORKER: [35, 40, 50, 48, 37, 30],
    CULINARY: [65, 35, 35, 30, 45, 30],
    PART_TIMER: [35, 55, 35, 30, 55, 30],
    LOCAL: [35, 40, 35, 35, 35, 60],
  };
  return [0, 1, 2].map((i) => {
    const values = [...bases[background]];
    const change = ((seed + i * 7) % 15) - 7;
    values[i] += change;
    values[(i + 3) % 6] -= change;
    return {
      candidateId: `c${i + 1}`,
      stats: Object.fromEntries(
        ['cooking', 'service', 'management', 'marketing', 'stamina', 'network'].map((s, j) => [
          s,
          values[j],
        ]),
      ) as Candidate['stats'],
      total: 240,
    };
  });
}
export const sampleResult: QuarterResult = {
  missionEvent: null,
  turn: 0,
  quarter: '20231',
  headline: { label: '이번 분기 순이익', amount: 12400000 },
  revenue: 58200000,
  visitors: 4130,
  avgTicket: 14100,
  costs: {
    rent: 9000000,
    ingredients: 20370000,
    labor: 12000000,
    marketing: 4430000,
    total: 45800000,
  },
  profit: 12400000,
  cashAfter: 62400000,
  areaRank: { rank: 4, of: 12 },
  statChanges: [{ stat: 'cooking', before: 49, after: 52 }],
  areaNews: {
    openings: 2,
    closings: 1,
    source: '서울시 상권분석서비스 20231 (목 예시, 실제 조회 아님)',
  },
  moment: null,
  reactions: [],
  dataNotes: [
    '목 데이터로 실행 중입니다. 실제 상권의 매출이나 순위를 의미하지 않습니다.',
    '유동인구는 길단위인구 분기 집계를 서울 상권과 비교한 상위 비율로 표시합니다.',
  ],
};
const records: RecordSnapshot[] = [
  {
    gameId: 101,
    endingType: 'LONG_RUNNING',
    serviceCode: 'CS100010',
    serviceName: '커피-음료',
    areaCode: '3110123',
    areaName: '망원역',
    survivedQuarters: 14,
    totalProfit: 182000000,
    shopName: '가상 구름모래 찻집',
    ownerName: '가상 사장 하루',
    shareUrl: '/share/101',
  },
  {
    gameId: 102,
    endingType: 'SOLD',
    serviceCode: 'CS100008',
    serviceName: '분식전문점',
    areaCode: '3110123',
    areaName: '망원역',
    survivedQuarters: 8,
    totalProfit: 45000000,
    shopName: '가상 초승달 분식',
    ownerName: '가상 사장 나래',
    shareUrl: '/share/102',
  },
  {
    gameId: 103,
    endingType: 'CLOSED',
    serviceCode: 'CS100010',
    serviceName: '커피-음료',
    areaCode: '3110837',
    areaName: '성수역',
    survivedQuarters: 4,
    totalProfit: -17000000,
    shopName: '가상 파란행성 다방',
    ownerName: '가상 사장 바다',
    shareUrl: '/share/103',
  },
];
export const legacyRecord: RecordSnapshot = {
  ...records[0],
  gameId: 106,
  shopName: '가상 오래된 골목 찻집',
  shareUrl: '/share/106',
};
const legacyBestQuarterProfit = 0;
const demoRecords = [
  ...records,
  legacyRecord,
  { ...records[0], gameId: 104, shopName: '가상 별빛우체국 찻집', shareUrl: '/share/104' },
  { ...records[0], gameId: 105, shopName: '가상 달빛정원 찻집', shareUrl: '/share/105' },
];
export { records as seedBoardRecords };
const storageKey = 'sss-mock-games-v2';
function load(): Record<
  string,
  {
    game: GameState;
    turns: QuarterResult[];
    decision?: Decision;
    shopCount?: number;
    weeklyUser?: number;
    initialOwner?: GameState['owner'];
    keys: Record<string, { path: string; result: unknown }>;
  }
> {
  try {
    return JSON.parse(localStorage.getItem(storageKey) || '{}');
  } catch {
    return {};
  }
}
function save(db: ReturnType<typeof load>) {
  localStorage.setItem(storageKey, JSON.stringify(db));
}
function weeklyEntries(db: ReturnType<typeof load>, week: string): RankingEntry[] {
  const scored = Object.values(db).flatMap(
    ({ game, weeklyUser, initialOwner, turns, shopCount }) => {
      if (game.weekly?.weekStart !== week || !game.endingType || !game.shop) return [];
      const entry: RankingEntry = {
        rank: 0,
        gameId: game.gameId,
        nickname: '연습 사장님',
        ownerName: game.owner.name,
        shopName: game.shop.shopName,
        areaName: game.shop.areaName,
        serviceName: game.shop.serviceName,
        endingType: game.endingType,
        survivedQuarters: turns.length,
        totalProfit: turns.reduce((sum, turn) => sum + turn.profit, 0),
        missionCode: game.mission.code,
        missionTitle: game.mission.title,
        missionAchieved: game.mission.achieved,
        challengeable: Boolean(initialOwner),
        recordPostId: mockRecordPostId(game.gameId),
      };
      return [
        {
          entry,
          user: weeklyUser ?? 1,
          best: turns.length ? Math.max(...turns.map((turn) => turn.profit)) : 0,
          shops: shopCount ?? 1,
        },
      ];
    },
  );
  const compare = (a: (typeof scored)[number], b: (typeof scored)[number]) =>
    b.entry.survivedQuarters - a.entry.survivedQuarters ||
    b.entry.totalProfit - a.entry.totalProfit ||
    b.best - a.best ||
    b.shops - a.shops;
  const known = new Set<number>();
  const best = scored
    .sort((a, b) => compare(a, b) || a.entry.gameId - b.entry.gameId)
    .filter((result) => {
      if (known.has(result.user)) return false;
      known.add(result.user);
      return true;
    });
  return best
    .map((result, i) => ({
      ...result.entry,
      rank: i && compare(result, best[i - 1]) === 0 ? 0 : i + 1,
    }))
    .map((entry, i, all) => ({
      ...entry,
      rank:
        entry.rank ||
        all
          .slice(0, i)
          .reverse()
          .find((prev) => prev.rank)?.rank ||
        1,
    }));
}

export function mockEndingRecord(id: number): RecordSnapshot | 'PLAYING' | undefined {
  const row = load()[id];
  if (!row) return demoRecords.find((record) => record.gameId === id);
  const { game, turns } = row;
  if (game.status !== 'ENDED') return 'PLAYING';
  if (!game.shop || !game.endingType) return undefined;
  const { shopName, areaCode, areaName, serviceCode, serviceName } = game.shop;
  return {
    gameId: id,
    endingType: game.endingType,
    ownerName: game.owner.name,
    shopName,
    areaCode,
    areaName,
    serviceCode,
    serviceName,
    survivedQuarters: turns.length,
    totalProfit: turns.reduce((sum, turn) => sum + turn.profit, 0),
    shareUrl: `/share/${id}`,
  };
}
export async function mockRequest<T>(
  url: string,
  method: string,
  body?: unknown,
  key?: string,
  token: string | null = null,
): Promise<T> {
  const db = load();
  for (const row of Object.values(db)) {
    row.game.weekly ??= null;
    row.game.mission ||= initialMission();
    row.game.mission.progress.label = missionLabel(
      row.game.mission.code,
      row.game.mission.progress.current,
    );
  }
  if (url === '/missions') return structuredClone(missions) as T;
  const path = url.split('?')[0];
  const query = new URLSearchParams(url.split('?')[1]);
  let result: unknown;
  if (path === '/weekly' || path === '/weekly/rankings') {
    const dates = weekDates();
    const weekStart = dates[0];
    if (path.endsWith('/rankings')) {
      const target = query.get('week') ?? weekStart;
      const limit = Number(query.get('limit') ?? 50);
      if (!dates.includes(target) || !Number.isInteger(limit) || limit < 1 || limit > 100)
        throw Object.assign(new Error('주차 또는 조회 개수를 확인해 주세요.'), {
          status: 400,
          code: 'VALIDATION_FAILED',
        });
      return { weekStart: target, entries: weeklyEntries(db, target).slice(0, limit) } as T;
    }
    const seed = Number(weekStart.replaceAll('-', ''));
    const area = areas[seed % areas.length];
    const industry = industries[seed % industries.length];
    const background = 'CULINARY';
    const stats = candidates(background, seed)[seed % 3].stats;
    const focusStats: Stat[] = ['cooking', 'service'];
    const mission = missions[seed % missions.length];
    const startQuarter = '20231';
    if (method === 'GET') {
      const preview: WeeklyPreview = {
        weekStart,
        weekEnd: new Date(Date.parse(weekStart) + 6 * 86400000).toISOString().slice(0, 10),
        areaName: area.name,
        serviceName: industry.name,
        startQuarter,
        mission,
        background,
        stats,
        focusStats,
        recordCount: Object.values(db).filter(
          ({ game }) => game.weekly?.weekStart === weekStart && game.status === 'ENDED',
        ).length,
        leader: weeklyEntries(db, weekStart)[0] ?? null,
      };
      return preview as T;
    }
    const user = mockUser(token);
    if (!user)
      throw Object.assign(new Error('인증이 필요합니다.'), { status: 401, code: 'UNAUTHORIZED' });
    const names = (body ?? {}) as { weekStart?: string; ownerName?: string; shopName?: string };
    if (
      !names.weekStart ||
      !/^\d{4}-\d{2}-\d{2}$/.test(names.weekStart) ||
      !key?.trim() ||
      key.length > 100 ||
      (names.ownerName?.length ?? 0) > 40 ||
      (names.shopName?.length ?? 0) > 80
    )
      throw Object.assign(new Error('주차, 이름 또는 요청 키를 확인해 주세요.'), {
        status: 400,
        code: 'VALIDATION_FAILED',
      });
    if (names.weekStart !== weekStart)
      throw Object.assign(new Error('주간 도전이 바뀌었어요. 새 조건을 확인해 주세요.'), {
        status: 409,
        code: 'WEEK_CHANGED',
      });
    const requestKey = `weekly:${weekStart}:${user.userId}:${key}`;
    const cached = Object.values(db).find((row) => row.keys[requestKey])?.keys[requestKey];
    if (cached) return cached.result as T;
    const gameId = Math.max(Date.now(), ...Object.keys(db).map((id) => Number(id) + 1));
    const owner = {
      name: names.ownerName?.trim() ? names.ownerName : '사장님',
      background,
      stats,
      focusStats,
    } as const;
    const game: GameState = {
      gameId,
      version: 1,
      status: 'PLAYING',
      endingType: null,
      currentTurn: 0,
      startQuarter,
      currentQuarter: startQuarter,
      lastQuarter: '20262',
      cash: 50000000,
      owner,
      weekly: { weekStart },
      challenge: null,
      mission: initialMission(mission.code),
      shop: {
        shopName: names.shopName?.trim() ? names.shopName : '우리 가게',
        areaCode: area.areaCode,
        areaName: area.name,
        serviceCode: industry.serviceCode,
        serviceName: industry.name,
        ...area.centroid,
        rivalCount: 3,
      },
      pendingDecision: true,
      pendingTurningPoint: false,
    };
    db[gameId] = {
      game,
      initialOwner: owner,
      turns: [],
      weeklyUser: user.userId,
      keys: { [requestKey]: { path, result: game } },
    };
    save(db);
    return game as T;
  }
  const challengeMatch = /^\/challenges\/(\d+)$/.exec(path);
  if (challengeMatch) {
    const sourceId = Number(challengeMatch[1]);
    const source = db[sourceId];
    const snapshot = mockEndingRecord(sourceId);
    if (!snapshot || snapshot === 'PLAYING')
      throw Object.assign(new Error('도전할 기록을 찾을 수 없습니다.'), {
        status: 404,
        code: 'NOT_FOUND',
      });
    const preview: ChallengePreview = {
      challenge: {
        sourceGameId: sourceId,
        bestQuarterProfit: source?.turns.length
          ? Math.max(...source.turns.map((turn) => turn.profit))
          : source
            ? 0
            : legacyBestQuarterProfit,
        shopCount: source?.shopCount ?? 1,
        nickname: source ? '연습 사장님' : snapshot.ownerName,
        ownerName: snapshot.ownerName,
        shopName: snapshot.shopName,
        survivedQuarters: snapshot.survivedQuarters,
        totalProfit: snapshot.totalProfit,
        endingType: snapshot.endingType,
        missionAchieved: source?.game.mission.achieved ?? false,
      },
      areaName: snapshot.areaName,
      serviceName: snapshot.serviceName,
      startQuarter: source?.game.startQuarter ?? '20231',
      mission: source?.game.mission ?? null,
      replayable: Boolean(source?.initialOwner),
    };
    if (method === 'GET') return preview as T;
    if (!key?.trim() || key.length > 100)
      throw Object.assign(new Error('Idempotency-Key가 필요합니다.'), { status: 400 });
    if (!source?.initialOwner || !source.game.shop)
      throw Object.assign(new Error('창업 당시 능력치가 없는 기록입니다.'), { status: 409 });
    const names = (body ?? {}) as { ownerName?: string; shopName?: string };
    if ((names.ownerName?.length ?? 0) > 40 || (names.shopName?.length ?? 0) > 80)
      throw Object.assign(new Error('이름 길이를 확인해 주세요.'), { status: 400 });
    const requestKey = `challenge:${key}`;
    if (source.keys[requestKey]?.path === path) return source.keys[requestKey].result as T;
    const gameId = Math.max(
      Date.now(),
      ...Object.keys(db)
        .map(Number)
        .map((id) => id + 1),
    );
    const initialOwner = {
      ...structuredClone(source.initialOwner),
      name: names.ownerName?.trim() ? names.ownerName : snapshot.ownerName,
    };
    const game: GameState = {
      ...source.game,
      gameId,
      status: 'PLAYING',
      endingType: null,
      version: 1,
      currentTurn: 0,
      currentQuarter: source.game.startQuarter,
      cash: 50000000,
      owner: structuredClone(initialOwner),
      shop: {
        ...source.game.shop,
        shopName: names.shopName?.trim() ? names.shopName : snapshot.shopName,
      },
      mission: initialMission(source.game.mission.code),
      pendingDecision: true,
      pendingTurningPoint: false,
      challenge: preview.challenge,
      weekly: null,
    };
    db[gameId] = { game, initialOwner, turns: [], keys: {} };
    source.keys[requestKey] = { path, result: game };
    save(db);
    return game as T;
  }
  const catalogRoutes = [
    {
      matches: () => path === '/guest',
      handle: function handleCatalogRoute0() {
        result = { guestToken: 'mock-guest', userId: 1, nickname: '연습 사장님' };
      },
    },
    {
      matches: () => path === '/rankings',
      handle: function handleCatalogRoute1() {
        const date = query.get('date');
        const today = new Date(Date.now() + 9 * 3600000).toISOString().slice(0, 10);
        const oldest = new Date(Date.now() + 9 * 3600000 - 6 * 86400000).toISOString().slice(0, 10);
        if (date && (date < oldest || date > today))
          throw Object.assign(new Error('최근 7일만 조회할 수 있어요.'), { status: 400 });
        const kind = query.get('kind') || 'ALL';
        type RankedRecord = RankingEntry & {
          areaCode?: string;
          serviceCode?: string;
          bestQuarterProfit: number;
        };
        const entries = Object.values(db)
          .filter(({ game }) => game.status === 'ENDED' && game.endingType !== null)
          .map<RankedRecord>(({ game, turns, initialOwner }) => ({
            challengeable: Boolean(initialOwner),
            recordPostId: mockRecordPostId(game.gameId),
            rank: 0,
            gameId: game.gameId,
            missionCode: game.mission.code,
            missionTitle: game.mission.title,
            missionAchieved: game.mission.achieved,
            nickname: '연습 사장님',
            ownerName: game.owner.name,
            shopName: game.shop?.shopName || '연습 가게',
            areaCode: game.shop?.areaCode,
            areaName: game.shop?.areaName || '',
            serviceCode: game.shop?.serviceCode,
            serviceName: game.shop?.serviceName || '',
            endingType: game.endingType!,
            survivedQuarters: turns.length,
            totalProfit: turns.reduce((n, t) => n + t.profit, 0),
            bestQuarterProfit: Math.max(0, ...turns.map((t) => t.profit)),
          }));
        entries.push({
          challengeable: false,
          recordPostId: mockRecordPostId(legacyRecord.gameId),
          gameId: legacyRecord.gameId,
          ownerName: legacyRecord.ownerName,
          shopName: legacyRecord.shopName,
          areaName: legacyRecord.areaName,
          areaCode: legacyRecord.areaCode,
          serviceName: legacyRecord.serviceName,
          serviceCode: legacyRecord.serviceCode,
          endingType: legacyRecord.endingType,
          survivedQuarters: legacyRecord.survivedQuarters,
          totalProfit: legacyRecord.totalProfit,
          rank: 0,
          nickname: legacyRecord.ownerName,
          missionCode: null,
          missionTitle: null,
          missionAchieved: false,
          bestQuarterProfit: legacyBestQuarterProfit,
        });
        const compare = (a: RankedRecord, b: RankedRecord) =>
          b.survivedQuarters - a.survivedQuarters ||
          b.totalProfit - a.totalProfit ||
          b.bestQuarterProfit - a.bestQuarterProfit;
        const ranked = entries
          .filter(() => !date || date === today)
          .filter(
            (r) =>
              kind === 'ALL' ||
              (kind === 'INDUSTRY' ? r.serviceCode : r.areaCode) === query.get('key'),
          )
          .sort(compare)
          .map((row, _, sorted) => {
            const { bestQuarterProfit, areaCode, serviceCode, ...entry } = row;
            void bestQuarterProfit;
            void areaCode;
            void serviceCode;
            entry.rank = sorted.findIndex((other) => compare(row, other) === 0) + 1;
            return entry;
          });
        result = {
          date: query.get('date') || new Date(Date.now() + 9 * 3600000).toISOString().slice(0, 10),
          refreshedAt: new Date().toISOString(),
          kind,
          entries: ranked.slice(0, Number(query.get('limit')) || ranked.length),
        };
      },
    },
    {
      matches: () => path === '/industries',
      handle: function handleCatalogRoute2() {
        result = industries;
      },
    },
    {
      matches: () => path === '/owners/candidates',
      handle: function handleCatalogRoute3() {
        result = {
          background: query.get('background'),
          candidates: candidates(query.get('background') as Background, Number(query.get('seed'))),
        };
      },
    },
    {
      matches: () => path === '/areas',
      handle: function handleCatalogRoute4() {
        result = polygons;
      },
    },
    {
      matches: () => path === '/areas/search',
      handle: function handleCatalogRoute5() {
        result = areas.filter((a) => a.name.includes(query.get('q') || ''));
      },
    },
    {
      matches: () => path.startsWith('/areas/'),
      handle: function handleCatalogRoute6() {
        const a = areas.find((a) => a.areaCode === path.split('/')[2]) || areas[0];
        if (path.endsWith('/report'))
          result = {
            areaCode: a.areaCode,
            name: a.name,
            quarter: query.get('quarter') || '20231',
            floatingPopulation: 433442,
            floatingPopulationTopPct: 35,
            industries: industries.map((i) => {
              // 목 데이터 임의 지정: 집계가 0인 업종과 매출만 집계된 업종을 제공한다.
              const zeroStores = i.serviceCode === 'CS100001';
              const salesOnly = i.serviceCode === 'CS100002';
              return {
                ...i,
                storeCount: salesOnly ? null : zeroStores ? 0 : 42,
                franchiseCount: salesOnly ? null : zeroStores ? 0 : 9,
                openingRatePct: salesOnly ? null : zeroStores ? 0 : 3,
                closingRatePct: salesOnly ? null : zeroStores ? 0 : 2,
                quarterSales: zeroStores ? 0 : 1820000000,
                salesEstimated: !salesOnly,
              };
            }),
          } satisfies Report;
        else if (path.endsWith('/stores')) {
          const lng = Number(query.get('lng'));
          const lat = Number(query.get('lat'));
          result = {
            count: 3,
            stores: [0, 1, 2].map((i) => ({
              storeId: `mock-${i}`,
              name: `가상 경쟁점 ${i + 1}`,
              lng: lng + (i - 1) * 0.0007,
              lat: lat + 0.0005,
              distanceM: 80 + i * 45,
            })),
          } satisfies Stores;
        } else result = a;
      },
    },
    {
      matches: () => /^\/games\/\d+\/summary$/.test(path) && !db[path.split('/')[2]],
      handle: function handleCatalogRoute7() {
        const id = Number(path.split('/')[2]);
        const record = demoRecords.find((r) => r.gameId === id);
        if (!record)
          throw Object.assign(new Error('인증할 게임을 찾을 수 없어요'), {
            status: 404,
            code: 'NOT_FOUND',
          });
        const summary: GameSummary = {
          weekly: null,
          weeklyRank: null,
          challengeable: false,
          ...record,
          mission: id === legacyRecord.gameId ? null : initialMission(),
          bestQuarterProfit: id === legacyRecord.gameId ? legacyBestQuarterProfit : 0,
          shopCount: 1,
        };
        return summary as T;
      },
    },
    {
      matches: () => path === '/games' && method === 'POST',
      handle: function handleCatalogRoute8() {
        const b = body as OwnerInput;
        let gameId = Math.max(0, ...Object.keys(db).map(Number)) + 1;
        while (demoRecords.some((r) => r.gameId === gameId)) gameId++;
        const game: GameState = {
          gameId,
          mission: initialMission(b.missionCode),
          version: 0,
          status: 'PLAYING',
          endingType: null,
          currentTurn: 0,
          currentQuarter: b.startQuarter || '20231',
          startQuarter: b.startQuarter || '20231',
          lastQuarter: '20262',
          cash: 50000000,
          owner: {
            name: b.ownerName,
            background: b.background,
            stats: candidates(b.background, b.candidateSeed).find(
              (c) => c.candidateId === b.candidateId,
            )!.stats,
            focusStats: b.focusStats,
          },
          shop: null,
          pendingTurningPoint: false,
          weekly: null,
          pendingDecision: true,
        };
        db[gameId] = { game, initialOwner: structuredClone(game.owner), turns: [], keys: {} };
        result = game;
      },
    },
  ];
  const matched1 = catalogRoutes.find((route) => route.matches());
  if (matched1) {
    const direct = matched1.handle();
    if (direct !== undefined) return direct as T;
  } else {
    const id = path.split('/')[2];
    const row = db[id];
    if (!row) throw new Error('게임을 찾을 수 없습니다. 새 창업을 시작해 주세요.');
    if (key && row.keys[key]) {
      if (row.keys[key].path !== path)
        throw Object.assign(new Error('다른 작업에 사용한 요청 키입니다.'), {
          status: 409,
          code: 'IDEMPOTENCY_KEY_REUSED',
        });
      return structuredClone(row.keys[key].result) as T;
    }
    const gameRoutes = [
      {
        matches: () => path.endsWith('/turning-point/choice'),
        handle: function handleGameRoute0() {
          if (!row.game.pendingTurningPoint)
            throw Object.assign(new Error('대기 중인 전환점이 없습니다.'), { status: 409 });
          const optionId = (body as { optionId: number }).optionId;
          const point = mockPoint(row.game.currentTurn, row.game.mission.code === 'SECOND_SHOP');
          const option = point.options.find((o) => o.optionId === optionId);
          if (!option) throw new Error('선택지를 확인해 주세요.');
          const success = optionId !== 1 || row.game.currentTurn % 4 === 2;
          row.game.pendingTurningPoint = false;
          row.game.version++;
          if (optionId === 1 && point.code !== 'TP_BRANCH_OFFER')
            row.game.cash += success ? 3000000 : -1000000;
          if (point.source === 'DATA' && optionId === 2) row.game.cash += 1000000;
          let missionEvent: QuarterResult['missionEvent'] = null;
          const mission = row.game.mission;
          if (success && point.code === 'TP_BRANCH_OFFER' && optionId === 1) {
            row.shopCount = (row.shopCount ?? 1) + 1;
            if (mission.code === 'SECOND_SHOP') {
              mission.progress.current = row.shopCount;
              mission.progress.label = missionLabel(mission.code, row.shopCount);
              if (!mission.achieved) {
                mission.achieved = true;
                mission.achievedTurn = row.game.currentTurn - 1;
                missionEvent = {
                  code: mission.code,
                  title: mission.title,
                  text: '목표 달성! ' + mission.title,
                };
              }
            }
          }
          result = {
            success,
            resultText:
              option.label + ' 선택의 결과입니다. ' + (success ? option.onSuccess : option.onFail),
            effects: [{ label: '대응 효과', value: success ? option.onSuccess : option.onFail }],
            game: row.game,
            missionEvent,
          };
        },
      },
      {
        matches: () => path.endsWith('/turning-point'),
        handle: function handleGameRoute1() {
          result = row.game.pendingTurningPoint
            ? mockPoint(row.game.currentTurn, row.game.mission.code === 'SECOND_SHOP')
            : null;
        },
      },
      {
        matches: () => path.endsWith('/sell'),
        handle: function handleGameRoute2() {
          if ((body as { expectedVersion: number })?.expectedVersion !== row.game.version)
            throw Object.assign(new Error('최신 게임을 다시 불러와 주세요.'), { status: 409 });
          if (row.game.pendingTurningPoint)
            throw Object.assign(new Error('전환점을 먼저 선택해 주세요.'), {
              status: 409,
              code: 'TURNING_POINT_PENDING',
            });
          if (row.game.status === 'ENDED')
            throw Object.assign(new Error('이미 마친 창업입니다.'), { status: 409 });
          if (row.turns.length < 4)
            throw Object.assign(new Error('4분기 이상 운영한 뒤 매각할 수 있어요.'), {
              status: 400,
            });
          row.game.status = 'ENDED';
          row.game.endingType = 'SOLD';
          row.game.pendingTurningPoint = false;
          row.game.version++;
          result = row.game;
        },
      },
      {
        matches: () => path.endsWith('/summary'),
        handle: function handleGameRoute3() {
          if (row.game.status !== 'ENDED')
            throw Object.assign(new Error('아직 종료되지 않은 창업입니다.'), {
              status: 409,
              code: 'GAME_NOT_ENDED',
            });
          const stats = (entry: typeof row) => [
            entry.turns.length,
            entry.turns.reduce((sum, t) => sum + t.profit, 0),
            entry.turns.length ? Math.max(...entry.turns.map((t) => t.profit)) : 0,
            entry.shopCount ?? 1,
          ];
          const reference = row.game.challenge;
          const original = reference ? db[reference.sourceGameId] : undefined;
          let challengeComparison: GameSummary['challengeComparison'] = null;
          if (original) {
            const mine = stats(row),
              theirs = stats(original);
            const order =
              mine.map((value, index) => value - theirs[index]).find((diff) => diff !== 0) ?? 0;
            challengeComparison = {
              survivedQuarters: mine[0],
              totalProfit: mine[1],
              result: order > 0 ? 'WIN' : order < 0 ? 'LOSS' : 'TIE',
            };
          }
          result = {
            challengeable: Boolean(row.initialOwner),
            weekly: row.game.weekly ?? null,
            weeklyRank: row.game.weekly
              ? (weeklyEntries(db, row.game.weekly.weekStart).find(
                  (item) => item.gameId === row.game.gameId,
                )?.rank ?? null)
              : null,
            challenge: reference ?? null,
            challengeComparison,
            mission: row.game.mission,
            gameId: row.game.gameId,
            endingType: row.game.endingType,
            ownerName: row.game.owner.name,
            shopName: row.game.shop?.shopName || '연습 가게',
            areaName: row.game.shop?.areaName || '',
            serviceName: row.game.shop?.serviceName || '',
            survivedQuarters: row.turns.length,
            totalProfit: row.turns.reduce((n, t) => n + t.profit, 0),
            bestQuarterProfit: row.turns.length ? Math.max(...row.turns.map((t) => t.profit)) : 0,
            shopCount: row.shopCount ?? (row.game.shop ? 1 : 0),
            shareUrl: '/share/' + row.game.gameId,
          };
        },
      },
      {
        matches: () => path.endsWith('/shop'),
        handle: function handleGameRoute4() {
          const b = body as ShopInput;
          row.game.shop = {
            ...b,
            areaName: areas.find((a) => a.areaCode === b.areaCode)?.name || '선택 상권',
            serviceName: industries.find((i) => i.serviceCode === b.serviceCode)?.name || '외식',
            rivalCount: 3,
          };
          row.game.version++;
          result = row.game;
        },
      },
      {
        matches: () => path.endsWith('/decision'),
        handle: function handleGameRoute5() {
          row.decision = body as Decision;
          row.game.pendingDecision = false;
          result = { turn: row.game.currentTurn, saved: true };
        },
      },
      {
        matches: () => path.endsWith('/advance'),
        handle: function handleGameRoute6() {
          if ((body as { expectedVersion: number }).expectedVersion !== row.game.version)
            throw Object.assign(new Error('최신 게임을 다시 불러왔습니다. 결정을 확인해 주세요.'), {
              status: 409,
            });
          if (row.game.status === 'ENDED')
            throw Object.assign(new Error('이미 마친 창업입니다.'), { status: 409 });
          if (row.game.pendingTurningPoint)
            throw Object.assign(new Error('전환점을 먼저 선택해 주세요.'), { status: 409 });
          if (!row.decision) throw new Error('운영 결정을 먼저 저장해 주세요.');
          const stat: Stat = row.game.owner.focusStats[0] || 'cooking';
          const before = row.game.owner.stats[stat];
          const costs = {
            rent: 9000000,
            ingredients: 20370000,
            labor: row.decision.staff * 6000000,
            marketing: row.decision.marketingBudget,
            total: 0,
          };
          costs.total = costs.rent + costs.ingredients + costs.labor + costs.marketing;
          const profit = sampleResult.revenue - costs.total;
          const quarter = row.game.currentQuarter;
          const r: QuarterResult = {
            ...sampleResult,
            moment: {
              title: '단골손님이 친구들을 데려왔어요',
              text: '꾸준한 노력이 이웃에게 전해졌어요.',
              stat,
              success: true,
            },
            reactions: [
              {
                kind: 'REVIEW',
                author: '동네 주민',
                rating: 4,
                text: '편안하게 들를 수 있는 가게예요.',
                likes: 12,
              },
              {
                kind: 'COMMUNITY',
                author: '동네 커뮤니티',
                text: '우리 동네에 이야기 나눌 공간이 생겼어요.',
                likes: 31,
              },
            ],
            quarter,
            turn: row.game.currentTurn,
            profit,
            headline: { ...sampleResult.headline, amount: profit },
            cashAfter: row.game.cash + profit,
            costs,
            statChanges: [{ stat, before, after: before + 3 }],
          };
          row.turns.push(r);
          row.game.cash = r.cashAfter;
          row.game.owner.stats[stat] += 3;
          row.game.currentTurn++;
          const mission = row.game.mission;
          const total = row.turns.reduce((sum, t) => sum + t.profit, 0);
          let streak = 0;
          for (const turn of [...row.turns].reverse()) {
            if (turn.profit <= 0) break;
            streak++;
          }
          const current =
            mission.code === 'SURVIVE_3Y'
              ? row.turns.length
              : mission.code === 'PROFIT_100M'
                ? total
                : mission.code === 'AREA_TOP3'
                  ? r.areaRank.rank
                  : mission.code === 'BLACK_4'
                    ? streak
                    : (row.shopCount ?? 1);
          mission.progress.current = current;
          mission.progress.label = missionLabel(mission.code, current);
          if (
            !mission.achieved &&
            (mission.code === 'AREA_TOP3'
              ? current > 0 && current <= mission.progress.target
              : current >= mission.progress.target)
          ) {
            mission.achieved = true;
            mission.achievedTurn = r.turn;
            r.missionEvent = {
              code: mission.code,
              title: mission.title,
              text: '목표 달성! ' + mission.title,
            };
          }
          row.game.version++;
          row.game.pendingDecision = true;
          const year = Number(quarter.slice(0, 4)),
            q = Number(quarter[4]);
          row.game.pendingTurningPoint = row.game.currentTurn < 12;
          if (row.game.currentTurn >= 12 || quarter === row.game.lastQuarter) {
            row.game.status = 'ENDED';
            row.game.endingType = 'LONG_RUNNING';
            row.game.pendingTurningPoint = false;
          } else row.game.currentQuarter = q === 4 ? `${year + 1}1` : `${year}${q + 1}`;
          delete row.decision;
          result = { result: r, game: row.game };
        },
      },
      {
        matches: () => path.endsWith('/turns'),
        handle: function handleGameRoute7() {
          result = row.turns;
        },
      },
    ];
    const matched0 = gameRoutes.find((route) => route.matches());
    if (matched0) {
      const direct = matched0.handle();
      if (direct !== undefined) return direct as T;
    } else result = row.game;
  }
  if (key && path.startsWith('/games/'))
    db[path.split('/')[2]].keys[key] = { path, result: structuredClone(result) };
  save(db);
  return structuredClone(result) as T;
}
