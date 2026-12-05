import { useEffect, useRef, useState, type ReactNode } from 'react';
import { api, useMock } from '../api/client';
import type { Area, Report, Stores } from '../api/types';
import { NumericText } from '../components/NumericText';
import { money, quarterLabel } from '../components/ResultCard';
import { useComparisonArea, useShopAreaReport } from './shopAreaData';
import './AreaComparison.css';

const STORE_LIMIT = 100; // 기존 경쟁 점포 API의 최대 반환 건수
const count = (n: number) => `${n.toLocaleString('ko-KR')}곳`;
const percent = (n: number) => `${n}%`;
const percentagePoints = (n: number) => `${Number(n.toFixed(2))}%p`;
const signed = (n: number, format: (n: number) => string) => `${n > 0 ? '+' : ''}${format(n)}`;

type Value = number | null | undefined;
const metricRows = [
  { key: 'sales', label: '분기 매출', format: money, difference: money },
  { key: 'stores', label: '점포 수', format: count, difference: count },
  { key: 'franchises', label: '프랜차이즈 수', format: count, difference: count },
  { key: 'opening', label: '개업률', format: percent, difference: percentagePoints },
  { key: 'closing', label: '폐업률', format: percent, difference: percentagePoints },
  {
    key: 'population',
    label: '유동인구 순위',
    format: (n: number) => `서울 상위 ${n}%`,
    difference: percentagePoints,
  },
  {
    key: 'competitors',
    label: '반경 300m 경쟁 점포',
    format: (n: number) => (n >= STORE_LIMIT ? `${count(STORE_LIMIT)} 이상` : count(n)),
    difference: count,
  },
] as const;
type MetricKey = (typeof metricRows)[number]['key'];
type Values = Record<MetricKey, Value>;

function getValues(
  report: Report | null | undefined,
  service: string,
  stores: Stores | null | undefined,
): Values {
  const metric = report?.industries.find((item) => item.serviceCode === service);
  // 리포트는 점포 자료가 없는 경우에도 0을 보낸다. 전부 0/미집계면 0곳으로 단정하지 않는다.
  const countsUnknown =
    metric?.storeCount === 0 &&
    metric.franchiseCount === 0 &&
    metric.openingRatePct == null &&
    metric.closingRatePct == null;
  const missing = report === undefined ? undefined : null;
  return {
    sales: metric?.quarterSales ?? missing,
    stores: countsUnknown ? null : (metric?.storeCount ?? missing),
    franchises: countsUnknown ? null : (metric?.franchiseCount ?? missing),
    opening: metric?.openingRatePct ?? missing,
    closing: metric?.closingRatePct ?? missing,
    population: report?.floatingPopulationTopPct ?? missing,
    competitors: stores === undefined ? undefined : (stores?.count ?? null),
  };
}

function getSalesNote(report: Report | null | undefined, service: string) {
  return report?.industries.find((item) => item.serviceCode === service)?.salesEstimated
    ? '추정치'
    : undefined;
}

function ReceiptLines({
  values,
  salesNote,
  isDifference = false,
}: {
  values: Values;
  salesNote?: string;
  isDifference?: boolean;
}) {
  return (
    <dl className="receipt-lines area-compare-lines">
      {metricRows.map((row) => {
        const value = values[row.key];
        return (
          <div key={row.key}>
            <dt>{row.label}</dt>
            <dd>
              {value === undefined ? (
                '불러오는 중…'
              ) : value === null ? (
                '자료 없음'
              ) : (
                <>
                  <NumericText
                    value={isDifference ? signed(value, row.difference) : row.format(value)}
                  />
                  {row.key === 'sales' && salesNote && <small>{salesNote}</small>}
                </>
              )}
            </dd>
          </div>
        );
      })}
    </dl>
  );
}

function AreaReceipt({
  area,
  detail,
  values,
  salesNote,
  label,
  onChoose,
}: {
  area: Area;
  detail: Area | null | undefined;
  values: Values;
  salesNote?: string;
  label: string;
  onChoose: (area: Area) => void;
}) {
  return (
    <section className="card area-compare-receipt" aria-label={`${label} ${area.name}`}>
      <div className="area-compare-receipt-heading">
        <small>
          {label}
          {area.districtName ? ` · ${area.districtName}` : ''}
        </small>
        <h3>{area.name}</h3>
      </div>
      <ReceiptLines values={values} salesNote={salesNote} />
      <button
        className="primary full"
        type="button"
        onClick={() => onChoose(detail ?? area)}
        aria-label={`${area.name}에서 창업 위치 선택`}
      >
        창업 위치 선택
      </button>
    </section>
  );
}

export function AreaComparison({
  first,
  firstReport,
  quarter,
  service,
  industrySelect,
  onCancel,
  onChoose,
}: {
  first: Area;
  firstReport: Report | null | undefined;
  quarter: string;
  service: string;
  industrySelect: ReactNode;
  onCancel: () => void;
  onChoose: (area: Area) => void;
}) {
  const [candidate, setCandidate] = useState<Area | null>(null);
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<Area[] | null>(null);
  const [searchStatus, setSearchStatus] = useState<'idle' | 'loading' | 'failed'>('idle');
  const searchState = useRef({ version: 0 });
  const searchInput = useRef<HTMLInputElement>(null);
  const resultsHeading = useRef<HTMLHeadingElement>(null);
  const firstArea = useComparisonArea(candidate ? first.areaCode : undefined, service);
  const secondArea = useComparisonArea(candidate?.areaCode, service, candidate);
  const secondReport = useShopAreaReport(candidate?.areaCode, quarter);
  useEffect(() => {
    searchInput.current?.focus();
    const state = searchState.current;
    return () => {
      state.version++;
    };
  }, []);
  useEffect(() => {
    if (candidate) resultsHeading.current?.focus();
  }, [candidate]);

  function resetSearch(value: string) {
    searchState.current.version++;
    setQuery(value);
    setResults(null);
    setSearchStatus('idle');
  }

  async function search() {
    const keyword = query.trim();
    if (!keyword) return;
    const state = searchState.current;
    const version = ++state.version;
    setResults(null);
    setSearchStatus('loading');
    try {
      const found = await api.search(keyword);
      if (version !== state.version) return;
      setResults(found.filter((item) => item.areaCode !== first.areaCode));
      setSearchStatus('idle');
    } catch {
      if (version === state.version) setSearchStatus('failed');
    }
  }

  const left = getValues(firstReport, service, firstArea.stores);
  const right = getValues(secondReport, service, secondArea.stores);
  const leftSalesNote = getSalesNote(firstReport, service);
  const rightSalesNote = getSalesNote(secondReport, service);
  const differences = Object.fromEntries(
    metricRows.map(({ key }) => {
      const a = left[key];
      const b = right[key];
      const limitReached =
        key === 'competitors' && ((a ?? 0) >= STORE_LIMIT || (b ?? 0) >= STORE_LIMIT);
      return [
        key,
        a === null || b === null || limitReached
          ? null
          : a === undefined || b === undefined
            ? undefined
            : b - a,
      ];
    }),
  ) as Values;

  return (
    <section className="area-compare" aria-labelledby="area-compare-title">
      <div className="area-compare-header">
        <h1 id="area-compare-title">상권 두 곳 비교</h1>
        <button type="button" onClick={onCancel}>
          비교 해제
        </button>
      </div>
      <div className="card area-compare-search">
        <p>
          기준 상권: <strong>{first.name}</strong>
        </p>
        {industrySelect}
        <form
          className="search"
          onSubmit={(event) => {
            event.preventDefault();
            void search();
          }}
        >
          <input
            ref={searchInput}
            aria-label="두 번째 상권 검색"
            placeholder={candidate ? '다른 상권 이름 검색' : '두 번째 상권 이름 검색'}
            maxLength={100}
            value={query}
            onChange={(event) => resetSearch(event.target.value)}
          />
          <button type="submit" disabled={!query.trim() || searchStatus === 'loading'}>
            검색
          </button>
        </form>
        {searchStatus === 'loading' && <p role="status">상권을 찾는 중입니다.</p>}
        {searchStatus === 'failed' && <p role="alert">검색하지 못했습니다. 다시 시도해 주세요.</p>}
        {results?.length === 0 && <p role="status">비교할 다른 상권이 없습니다.</p>}
        {results && results.length > 0 && (
          <div className="choices">
            {results.map((item) => (
              <button
                type="button"
                key={item.areaCode}
                onClick={() => {
                  setCandidate(item);
                  resetSearch('');
                }}
              >
                {item.name}
                {item.districtName ? ` · ${item.districtName}` : ''}
              </button>
            ))}
          </div>
        )}
        {candidate && (
          <button
            type="button"
            onClick={() => {
              setCandidate(null);
              resetSearch('');
              searchInput.current?.focus();
            }}
          >
            두 번째 상권 해제
          </button>
        )}
      </div>
      {candidate && (
        <>
          <h3 ref={resultsHeading} tabIndex={-1}>
            비교 결과
          </h3>
          <p>
            {quarterLabel(quarter)} 리포트{useMock ? ' · 목 데이터' : ''}
          </p>
          <div className="area-compare-grid">
            <AreaReceipt
              area={first}
              detail={firstArea.detail}
              values={left}
              salesNote={leftSalesNote}
              label="기준 상권"
              onChoose={onChoose}
            />
            <AreaReceipt
              area={candidate}
              detail={secondArea.detail}
              values={right}
              salesNote={rightSalesNote}
              label="두 번째 상권"
              onChoose={onChoose}
            />
            <section className="card area-compare-receipt" aria-label="차이">
              <div className="area-compare-receipt-heading">
                <small>두 번째 상권 − 기준 상권</small>
                <h3>차이</h3>
              </div>
              <ReceiptLines
                values={differences}
                isDifference
                salesNote={leftSalesNote || rightSalesNote ? '추정치 포함' : undefined}
              />
            </section>
          </div>
          <small className="area-compare-note">
            서울시 상권분석서비스와 소상공인 상가정보를 사용합니다. 추정 매출은 자치구 평균을
            바탕으로 계산한 값입니다. 경쟁 점포는 각 상권 중심점에서 반경 300m 안의 같은 업종을
            셉니다. 100곳 이상이면 정확한 차이는 알 수 없습니다.
          </small>
        </>
      )}
    </section>
  );
}
