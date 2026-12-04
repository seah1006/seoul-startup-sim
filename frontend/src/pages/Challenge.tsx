import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { api } from '../api/client';
import type { ChallengePreview } from '../api/types';
import { NumericText } from '../components/NumericText';
import { money, quarterLabel } from '../components/ResultCard';

export default function Challenge() {
  const { id = '' } = useParams();
  return <ChallengeReceipt key={id} id={id} />;
}

function ChallengeReceipt({ id }: { id: string }) {
  const navigate = useNavigate();
  const [record, setRecord] = useState<ChallengePreview | null>(null);
  const [ownerName, setOwnerName] = useState('');
  const [shopName, setShopName] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const key = useRef<string | null>(null);
  useEffect(() => {
    let active = true;
    api.challenge(id).then((preview) => {
      if (!active) return;
      setRecord(preview);
      setOwnerName(preview.challenge.ownerName);
      setShopName(preview.challenge.shopName);
    }).catch((e: Error) => { if (active) setError(e.message); });
    return () => { active = false; };
  }, [id]);
  async function start() {
    setBusy(true);
    setError('');
    try {
      key.current ??= crypto.randomUUID();
      const game = await api.startChallenge(id, { ownerName, shopName }, key.current);
      navigate(`/games/${game.gameId}`, { replace: true });
    } catch (e) {
      setError((e as Error).message);
      setBusy(false);
    }
  }
  const endings = { CLOSED: '폐업', SOLD: '매각', LONG_RUNNING: '장기 운영' };
  return (
    <section className="card challenge-receipt">
      <h1>같은 조건으로 도전</h1>
      {record ? (
        <>
          <h2>{record.challenge.shopName}</h2>
          <p>{record.challenge.nickname} · {record.challenge.ownerName} 사장님</p>
          <p>{record.areaName} · {record.serviceName} · {quarterLabel(record.startQuarter)} 시작</p>
          <p>{endings[record.challenge.endingType]} · 생존 <NumericText value={record.challenge.survivedQuarters} />분기 · 누적 순이익 <NumericText value={money(record.challenge.totalProfit)} /></p>
          {record.mission && <p>목표: {record.mission.title} · {record.mission.achieved ? '달성' : '미달성'}</p>}
          {record.replayable ? (
            <form className="grid" onSubmit={(e) => { e.preventDefault(); void start(); }}>
              <label>사장님 이름<input maxLength={40} value={ownerName} disabled={busy} onChange={(e) => { setOwnerName(e.target.value); }} /></label>
              <label>가게 이름<input maxLength={80} value={shopName} disabled={busy} onChange={(e) => { setShopName(e.target.value); }} /></label>
              <button className="primary" disabled={busy}>{busy ? '도전을 준비하고 있어요…' : '도전 시작'}</button>
            </form>
          ) : <p>창업 당시 조건이 남아 있지 않아 도전할 수 없어요.</p>}
        </>
      ) : !error && <p role="status">원본 기록을 불러오는 중이에요…</p>}
      {error && <p role="alert" className="error">{error}</p>}
      <Link className="button" to="/rankings">랭킹 보기</Link>
    </section>
  );
}
