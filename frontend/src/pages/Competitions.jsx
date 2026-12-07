import React, {useState} from 'react';
import {Empty, Icon, PendingFeature} from '../components/common.jsx';
import {fmt, money, pct, direction} from '../lib/format.mjs';
import {pendingApis} from '../api/pending-apis.mjs';

/**
 * 투자 대회. 서버에 대회 API가 없어 실제 연결 화면에서는 준비 상태만 표시하고,
 * 발표용 화면(competitions가 주어진 경우)에서는 가상 순위를 원본 배치 그대로 보여 준다.
 */
export default function Competitions({competitions = null}) {
  const [selected, setSelected] = useState(competitions?.find(c => c.status === 'active')?.id || competitions?.[0]?.id);
  const [cohort, setCohort] = useState('official');
  const hero = <section className="competition-hero"><div><span className="eyebrow">VSTOCK INVESTMENT LEAGUE</span><h2>나만의 투자 전략으로,<br/>이번 대회의 순위를 바꿔 보세요.</h2><p>같은 시장, 서로 다른 판단. 실제 거래 성과가 순위로 이어져요.</p>{competitions && <span className="competition-live"><i/> 발표용 가상 순위</span>}</div><div className="trophy-art"><Icon name="competitions" size={104}/><span>YOUR<br/><b>LEAGUE</b></span></div></section>;
  if (!competitions) return <>{hero}<section className="panel leaderboard-panel"><PendingFeature title="투자 대회 준비 중" apis={[pendingApis.competitions]}>대회·순위 API가 생기면 기간별 리더보드가 표시돼요.</PendingFeature></section></>;

  const competition = competitions.find(c => c.id === selected) || competitions[0];
  const allRows = competition.leaderboard, rows = allRows.filter(row => row.cohort === cohort), me = rows.find(row => row.isUser) || allRows.find(row => row.isUser);
  return <>{hero}
    <div className="competition-stats">
      <div><span>내 순위{me && ` · ${me.cohort === 'late' ? '중도 참가' : '전체기간'}`}</span><strong>{me?.rank || '—'}<small>{me ? '위' : '집계 대기'}</small></strong></div>
      <div><span>내 기간 수익률</span><strong className={me ? direction(me.returnPct) : ''}>{me ? pct(me.returnPct) : '—'}</strong></div>
      <div><span>참가자</span><strong>{competition.participantCount ?? allRows.length}<small>명</small></strong></div>
      <div><span>참가 상태</span><strong className="small-value">자동 참가</strong></div>
    </div>
    <section className="panel leaderboard-panel">
      <div className="panel-heading">
        <div className="period-tabs competition-periods">{competitions.map(c => <button key={c.id} className={competition.id === c.id ? 'active' : ''} onClick={() => setSelected(c.id)}>{c.months === 12 ? '1년' : `${c.months}개월`}</button>)}</div>
        <div className="segmented"><button className={cohort === 'official' ? 'active' : ''} onClick={() => setCohort('official')}>전체기간</button><button className={cohort === 'late' ? 'active' : ''} onClick={() => setCohort('late')}>중도 참가</button></div>
      </div>
      <div className="leaderboard-head"><h2>{competition.label} 리더보드</h2><span>{competition.startDate} ~ {competition.endDate} · 발표용 가상 데이터</span></div>
      {rows.length ? <div className="table-wrap"><table className="data-table leaderboard"><thead><tr><th>순위</th><th>참가자</th><th>평가자산</th><th>기간 수익률</th><th>참여 기간</th></tr></thead><tbody>
        {rows.map((row, i) => <tr key={row.entry} className={row.isUser ? 'my-rank' : ''}>
          <td><span className={`rank ${row.rank <= 3 ? 'top-rank' : ''}`}>{row.rank <= 3 ? ['①', '②', '③'][row.rank - 1] : row.rank}</span></td>
          <td><span className="participant"><span className="avatar" style={{'--avatar-color': row.isUser ? '#3182f6' : ['#6b7db7', '#71a497', '#b79874', '#a18ac4'][i % 4]}}>{row.name.slice(0, 1)}</span><b>{row.name}</b>{row.isUser && <span className="pill">나</span>}</span></td>
          <td>{money(row.equity)}</td>
          <td className={direction(row.returnPct)}><b>{pct(row.returnPct)}</b></td>
          <td className="muted">{fmt(row.days)}거래일</td>
        </tr>)}
      </tbody></table></div> : <Empty title="아직 이 구분의 참가자가 없어요."/>}
      <div className="leaderboard-note"><Icon name="clock" size={15}/>발표용 가상 순위예요. 실제 대회 집계는 서버 대회 API가 준비되면 연결돼요.</div>
    </section>
  </>;
}
