import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { api, useMock } from '../api/client';
import { backgrounds, statLabels } from '../api/types';
import type { Stat, WeeklyPreview, WeeklyRankings } from '../api/types';
import { NumericText } from '../components/NumericText';
import { RankingTable } from '../components/Rankings';
import { money, quarterLabel } from '../components/ResultCard';
import { weekDates } from '../week';

function useWeekly() {
  const [data, setData] = useState<WeeklyPreview | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let active = true;
    api
      .weekly()
      .then((value) => {
        if (active) setData(value);
      })
      .catch((e: Error) => {
        if (active) setError(e.message);
      });
    return () => {
      active = false;
    };
  }, []);
  return { data, error };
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

function WeeklyTable({ week }: { week: string }) {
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
  return data ? (
    <RankingTable data={data} empty="이 주에 완료한 기록이 없어요." />
  ) : (
    <p role={error ? 'alert' : 'status'}>{error || '주간 순위를 불러오고 있어요…'}</p>
  );
}

export default function Weekly() {
  const { data, error } = useWeekly();
  const navigate = useNavigate();
  const [ownerName, setOwnerName] = useState('');
  const [shopName, setShopName] = useState('');
  const [startError, setStartError] = useState('');
  const [busy, setBusy] = useState(false);
  const [selected, setSelected] = useState('');
  const key = useRef<string | null>(null);
  async function start() {
    if (!data || busy) return;
    setBusy(true);
    setStartError('');
    try {
      key.current ??= crypto.randomUUID();
      const game = await api.startWeekly({ ownerName, shopName }, key.current);
      localStorage.setItem(useMock ? 'sss-last-mock' : 'sss-last-real', String(game.gameId));
      navigate(`/games/${game.gameId}`, { replace: true });
    } catch (e) {
      setStartError((e as Error).message);
      setBusy(false);
    }
  }
  const dates = data ? weekDates(new Date(`${data.weekStart}T12:00:00+09:00`)) : [];
  const week = selected || dates[0];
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
      <section className="card">
        <h2>주간 순위</h2>
        {!!dates.length && (
          <>
            <label>
              조회 주차 (최근 4주)
              <select value={week} onChange={(e) => setSelected(e.target.value)}>
                {dates.map((date, i) => (
                  <option key={date} value={date}>
                    {i === 0 ? '이번 주' : i === 1 ? '지난 주' : `${i}주 전`} ({date})
                  </option>
                ))}
              </select>
            </label>
            <WeeklyTable key={week} week={week} />
          </>
        )}
      </section>
    </>
  );
}
