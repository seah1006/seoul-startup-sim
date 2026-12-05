import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { api, ApiError, useMock } from '../api/client';
import { backgrounds, statLabels } from '../api/types';
import type { Stat, WeeklyPreview, WeeklyRankings } from '../api/types';
import { NumericText } from '../components/NumericText';
import { RankingTable } from '../components/Rankings';
import { money, quarterLabel } from '../components/ResultCard';
import { weekDates } from '../week';

function useWeekly(attempt = 0): { data?: WeeklyPreview; error?: string } {
  const [result, setResult] = useState<{ attempt: number; data?: WeeklyPreview; error?: string }>();
  useEffect(() => {
    let active = true;
    api
      .weekly()
      .then((data) => {
        if (active) setResult({ attempt, data });
      })
      .catch((e: Error) => {
        if (active) setResult({ attempt, error: e.message });
      });
    return () => {
      active = false;
    };
  }, [attempt]);
  return result?.attempt === attempt ? result : {};
}

export function WeeklyCard() {
  const { data, error } = useWeekly();
  return (
    <article className="card">
      <h2>이번 주 도전</h2>
      {data ? (
        <>
          <p>
            {data.areaName} · {data.serviceName} · {quarterLabel(data.startQuarter)} 시작
          </p>
          <p>
            목표: <NumericText value={data.mission.title} />
          </p>
          {data.leader ? (
            <p>
              1위 {data.leader.shopName} · 생존 <NumericText value={data.leader.survivedQuarters} />
              분기 · <NumericText value={money(data.leader.totalProfit)} />
            </p>
          ) : (
            <p>아직 완료한 기록이 없어요.</p>
          )}
        </>
      ) : (
        <p>{error || '주간 도전 조건을 불러오고 있어요…'}</p>
      )}
      <Link className="button" to="/weekly">
        도전하기
      </Link>
    </article>
  );
}

function useWeeklyRankings(week?: string) {
  const [data, setData] = useState<WeeklyRankings | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let active = true;
    api
      .weeklyRankings(week)
      .then((r) => {
        if (active) setData(r);
      })
      .catch((e: Error) => {
        if (active) setError(e.message);
      });
    return () => {
      active = false;
    };
  }, [week]);
  return { data, error };
}

function WeeklyTable({ week }: { week: string }) {
  const { data, error } = useWeeklyRankings(week);
  return data ? (
    <RankingTable data={data} empty="이 주에 완료한 기록이 없어요." />
  ) : (
    <p role={error ? 'alert' : 'status'}>{error || '주간 순위를 불러오고 있어요…'}</p>
  );
}

function WeeklyRankingsSection() {
  const { data, error } = useWeeklyRankings();
  const [selected, setSelected] = useState('');
  const dates = data ? weekDates(new Date(`${data.weekStart}T12:00:00+09:00`)) : [];
  return (
    <section className="card">
      <h2>주간 순위</h2>
      {data ? (
        <>
          <label>
            조회 주차 (최근 4주)
            <select
              value={selected || data.weekStart}
              onChange={(e) => setSelected(e.target.value)}
            >
              {dates.map((date, i) => (
                <option key={date} value={date}>
                  {i === 0 ? '이번 주' : i === 1 ? '지난 주' : `${i}주 전`} ({date})
                </option>
              ))}
            </select>
          </label>
          {!selected || selected === data.weekStart ? (
            <RankingTable data={data} empty="이 주에 완료한 기록이 없어요." />
          ) : (
            <WeeklyTable key={selected} week={selected} />
          )}
        </>
      ) : (
        <p role={error ? 'alert' : 'status'}>{error || '주간 순위를 불러오고 있어요…'}</p>
      )}
    </section>
  );
}

export default function Weekly() {
  const [attempt, setAttempt] = useState(0);
  const { data, error } = useWeekly(attempt);
  const navigate = useNavigate();
  const [ownerName, setOwnerName] = useState('');
  const [shopName, setShopName] = useState('');
  const [startError, setStartError] = useState('');
  const [busy, setBusy] = useState(false);
  const key = useRef<string | null>(null);
  async function start() {
    if (!data || busy) return;
    setBusy(true);
    setStartError('');
    try {
      key.current ??= crypto.randomUUID();
      const game = await api.startWeekly(
        { weekStart: data.weekStart, ownerName, shopName },
        key.current,
      );
      localStorage.setItem(useMock ? 'sss-last-mock' : 'sss-last-real', String(game.gameId));
      navigate(`/games/${game.gameId}`, { replace: true });
    } catch (e) {
      setStartError((e as Error).message);
      if (e instanceof ApiError && e.code === 'WEEK_CHANGED') {
        key.current = null;
        setAttempt((current) => current + 1);
      }
      setBusy(false);
    }
  }
  return (
    <>
      <h1>이번 주 도전</h1>
      <section className="card challenge-receipt">
        <h2>조건 영수증</h2>
        {data ? (
          <>
            <p>
              <NumericText value={data.weekStart} /> ~ <NumericText value={data.weekEnd} />
            </p>
            <p>
              {data.areaName} · {data.serviceName} · {quarterLabel(data.startQuarter)} 시작
            </p>
            <p>
              목표: <NumericText value={data.mission.title} /> · {data.mission.description}
            </p>
            <p>사장님 배경: {backgrounds[data.background]}</p>
            <ul>
              {(Object.keys(statLabels) as Stat[]).map((stat) => (
                <li key={stat}>
                  {statLabels[stat]} <NumericText value={data.stats[stat]} />
                  {data.focusStats.includes(stat) && ' (집중)'}
                </li>
              ))}
            </ul>
            <p>
              완료 기록 <NumericText value={data.recordCount} />건
            </p>
            <form
              className="grid"
              onSubmit={(e) => {
                e.preventDefault();
                void start();
              }}
            >
              <label>
                사장님 이름
                <input
                  placeholder="사장님"
                  value={ownerName}
                  maxLength={40}
                  disabled={busy}
                  onChange={(e) => setOwnerName(e.target.value)}
                />
              </label>
              <label>
                가게 이름
                <input
                  placeholder="우리 가게"
                  value={shopName}
                  maxLength={80}
                  disabled={busy}
                  onChange={(e) => setShopName(e.target.value)}
                />
              </label>
              <button className="primary" disabled={busy}>
                {busy ? '도전을 준비하고 있어요…' : '도전 시작'}
              </button>
            </form>
          </>
        ) : (
          <p role={error ? 'alert' : 'status'}>{error || '조건을 불러오고 있어요…'}</p>
        )}
        {startError && (
          <p role="alert" className="error">
            {startError}
          </p>
        )}
      </section>
      <WeeklyRankingsSection key={attempt} />
    </>
  );
}
