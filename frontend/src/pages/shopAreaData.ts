import { useCallback, useEffect, useState } from 'react';
import { api, request } from '../api/client';
import type { Area } from '../api/types';

// undefined = 요청 중, null = 조회할 수 없음. 이전 조건의 결과는 노출하지 않는다.
function useLookup<T>(load: () => Promise<T> | null) {
  const [result, setResult] = useState<{ load: typeof load; value: T | null }>();
  useEffect(() => {
    let active = true;
    load()?.then(
      (value) => {
        if (active) setResult({ load, value });
      },
      () => {
        if (active) setResult({ load, value: null });
      },
    );
    return () => {
      active = false;
    };
  }, [load]);
  return result?.load === load ? result.value : undefined;
}

export function useShopAreaReport(code: string | undefined, quarter: string) {
  return useLookup(useCallback(() => (code ? api.report(code, quarter) : null), [code, quarter]));
}

export function useComparisonArea(
  code: string | undefined,
  service: string,
  fromSearch?: Area | null,
) {
  // 검색 결과에는 공식 중심점이 있다. 지도에서 골랐을 수 있는 기준 상권만 직접 조회한다.
  const detailCode = fromSearch ? undefined : code;
  const loaded = useLookup(
    useCallback(
      () => (detailCode ? request<Area>(`/areas/${encodeURIComponent(detailCode)}`) : null),
      [detailCode],
    ),
  );
  const detail = fromSearch ?? loaded;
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
  return { detail, stores: detail !== undefined && !hasCenter ? null : stores };
}
