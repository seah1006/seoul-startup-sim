import { useCallback, useEffect, useState } from 'react';
import { api, request } from '../api/client';
import type { Area, Report, Stores } from '../api/types';

export const lookupFailed = Symbol('lookupFailed');
export type LookupValue<T> = T | null | undefined | typeof lookupFailed;
export type Lookup<T> = { value: LookupValue<T>; retry: () => void };

// undefined = 요청 중, null = 자료 없음. 조건이나 재시도 회차가 바뀌면 이전 결과를 숨긴다.
function useLookup<T>(load: () => Promise<T> | null): Lookup<T> {
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<{
    load: typeof load;
    attempt: number;
    value: LookupValue<T>;
  }>();
  useEffect(() => {
    let active = true;
    load()?.then(
      (value) => {
        if (active) setResult({ load, attempt, value });
      },
      () => {
        if (active) setResult({ load, attempt, value: lookupFailed });
      },
    );
    return () => {
      active = false;
    };
  }, [attempt, load]);
  return {
    value: result?.load === load && result.attempt === attempt ? result.value : undefined,
    retry: () => setAttempt((previous) => previous + 1),
  };
}

export function useShopAreaReport(code: string | undefined, quarter: string) {
  return useLookup(useCallback(() => (code ? api.report(code, quarter) : null), [code, quarter]));
}

export function reportedShopCount(value: number | null | undefined) {
  // CatalogService의 COALESCE 때문에 리포트의 0은 실제 0인지 미집계인지 구분할 수 없다.
  return value === 0 ? null : (value ?? null);
}

export function reportedPopulationRank(report: Report) {
  // 원자료가 NULL인 행도 백엔드 순위 SQL에서는 상위권으로 나올 수 있다.
  return report.floatingPopulation == null ? null : (report.floatingPopulationTopPct ?? null);
}

export function useComparisonArea(
  code: string | undefined,
  service: string,
  fromSearch?: Area | null,
): { detail: Area | null | undefined; stores: Lookup<Stores> } {
  // 검색 결과에는 공식 중심점이 있다. 지도에서 골랐을 수 있는 기준 상권만 직접 조회한다.
  const detailCode = fromSearch ? undefined : code;
  const loaded = useLookup(
    useCallback(
      () => (detailCode ? request<Area>(`/areas/${encodeURIComponent(detailCode)}`) : null),
      [detailCode],
    ),
  );
  const detail = fromSearch ?? (loaded.value === lookupFailed ? undefined : loaded.value);
  const { lng, lat } = detail?.centroid ?? {};
  const hasCenter = Number.isFinite(lng) && Number.isFinite(lat);
  const stores = useLookup(
    useCallback(
      () =>
        code && lng != null && lat != null && hasCenter
          ? api.stores(code, service, lng, lat)
          : null,
      [code, service, lng, lat, hasCenter],
    ),
  );
  if (loaded.value === lookupFailed) {
    return { detail, stores: { value: lookupFailed, retry: loaded.retry } };
  }
  return {
    detail,
    stores: detail !== undefined && !hasCenter ? { ...stores, value: null } : stores,
  };
}
