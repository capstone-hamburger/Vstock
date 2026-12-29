import React, {useEffect, useState} from 'react';
import {Empty, Icon} from '../components/common.jsx';
import {fmt, money, pct, direction} from '../lib/format.mjs';

const cohortLabel = cohort => cohort === 'late' ? '중도 참가' : '전체기간';
const rowSign = row => row?.baseAsset != null ? row.equity - row.baseAsset : row?.returnPct;

/** 서버 대회 목록과 선택한 대회·구분의 순위표. loaders = {fetchCompetitions, fetchLeaderboard(id, cohort)}. */
function useLiveCompetitions(loaders, selected, cohort) {
  const [list, setList] = useState({competitions: null, error: ''});
  const [board, setBoard] = useState({key: '', data: null, loading: false, error: ''});
  useEffect(() => {
    if (!loaders) return;
    let active = true;
    loaders.fetchCompetitions()
      .then(competitions => { if (active) setList({competitions, error: ''}); })
      .catch(failure => { if (active) setList({competitions: null, error: failure.message}); });
    return () => { active = false; };
  }, [loaders]);
  const id = selected || list.competitions?.[0]?.id;
  useEffect(() => {
    if (!loaders || !id) return;
    let active = true;
    const key = `${id}:${cohort}`;
    setBoard(previous => ({...previous, key, loading: true, error: ''}));
    loaders.fetchLeaderboard(id, cohort)
      .then(data => { if (active) setBoard({key, data, loading: false, error: ''}); })
      .catch(failure => { if (active) setBoard({key, data: null, loading: false, error: failure.message}); });
    return () => { active = false; };
  }, [loaders, id, cohort]);
  return {...list, board: board.key === `${id}:${cohort}` ? board : {data: null, loading: true, error: ''}};
}

/**
 * 투자 대회. loaders가 있으면 서버(GET /competitions, /competitions/{id}/leaderboard)에서 받고,
 * competitions가 주어지면(발표용 화면) 가상 순위를 그대로 보여 준다.
 */
export default function Competitions({competitions: presentation = null, loaders = null}) {
  const live = Boolean(loaders) && !presentation;
  const [selected, setSelected] = useState(presentation?.find(c => c.status === 'active')?.id || presentation?.[0]?.id);
  const [cohort, setCohort] = useState('official');
  const server = useLiveCompetitions(live ? loaders : null, selected, cohort);
  const competitions = live ? server.competitions : presentation;

  const hero = <section className="competition-hero"><div><span className="eyebrow">VSTOCK INVESTMENT LEAGUE</span><h2>나만의 투자 전략으로,<br/>이번 대회의 순위를 바꿔 보세요.</h2><p>같은 시장, 서로 다른 판단. 실제 거래 성과가 순위로 이어져요.</p>{competitions && <span className="competition-live"><i/> {live ? '실시간 집계' : '발표용 가상 순위'}</span>}</div><div className="trophy-art"><Icon name="competitions" size={104}/><span>YOUR<br/><b>LEAGUE</b></span></div></section>;
  if (!competitions) {
    return <>{hero}<section className="panel leaderboard-panel">
      <Empty title={server.error ? '대회 정보를 불러오지 못했어요.' : '대회 정보를 불러오고 있어요.'}>{server.error || null}</Empty>
    </section></>;
  }
  if (!competitions.length) return <>{hero}<section className="panel leaderboard-panel"><Empty title="진행 중인 대회가 없어요."/></section></>;

  const base = competitions.find(c => c.id === selected) || competitions[0];
  const competition = live ? {...base, ...server.board.data?.competition} : base;
  const rows = live ? server.board.data?.rows ?? [] : base.leaderboard.filter(row => row.cohort === cohort);
  const me = live ? server.board.data?.me ?? null : rows.find(row => row.isUser) || base.leaderboard.find(row => row.isUser);
  const loading = live && server.board.loading && !server.board.data;
  const error = live ? server.board.error : '';
  return <>{hero}
    <div className="competition-stats">
      <div><span>내 순위{me && ` · ${cohortLabel(me.cohort)}`}</span><strong>{me?.rank || '—'}<small>{me ? '위' : '집계 대기'}</small></strong></div>
      <div><span>내 기간 수익률</span><strong className={me ? direction(me.returnPct, rowSign(me)) : ''}>{me ? pct(me.returnPct, rowSign(me)) : '—'}</strong></div>
      <div><span>참가자</span><strong>{competition.participantCount ?? base.leaderboard?.length ?? 0}<small>명</small></strong></div>
      <div><span>참가 상태</span><strong className="small-value">자동 참가</strong></div>
    </div>
    <section className="panel leaderboard-panel">
      <div className="panel-heading">
        <div className="period-tabs competition-periods">{competitions.map(c => <button key={c.id} className={base.id === c.id ? 'active' : ''} aria-pressed={base.id === c.id} onClick={() => setSelected(c.id)}>{c.months === 12 ? '1년' : `${c.months}개월`}</button>)}</div>
        <div className="segmented">{['official', 'late'].map(value => <button key={value} className={cohort === value ? 'active' : ''} aria-pressed={cohort === value} onClick={() => setCohort(value)}>{cohortLabel(value)}</button>)}</div>
      </div>
      <div className="leaderboard-head"><h2>{competition.label} 리더보드</h2><span>{competition.startDate} ~ {competition.endDate} · {live ? competition.status === 'ended' ? '종료' : '진행 중' : '발표용 가상 데이터'}</span></div>
      {error ? <Empty title="순위를 불러오지 못했어요.">{error}</Empty>
        : loading ? <Empty title="순위를 불러오고 있어요."/>
        : rows.length ? <div className="table-wrap"><table className="data-table leaderboard"><thead><tr><th>순위</th><th>참가자</th><th>평가자산</th><th>기간 수익률</th><th>참여 기간</th></tr></thead><tbody>
        {rows.map((row, i) => <tr key={row.entry} className={row.isUser ? 'my-rank' : ''}>
          <td><span className={`rank ${row.rank <= 3 ? 'top-rank' : ''}`}>{row.rank <= 3 ? ['①', '②', '③'][row.rank - 1] : row.rank}</span></td>
          <td><span className="participant"><span className="avatar" style={{'--avatar-color': row.isUser ? '#3182f6' : ['#6b7db7', '#71a497', '#b79874', '#a18ac4'][i % 4]}}>{row.name.slice(0, 1)}</span><b>{row.name}</b>{row.isUser && <span className="pill">나</span>}</span></td>
          <td>{money(row.equity)}</td>
          <td className={direction(row.returnPct, rowSign(row))}><b>{pct(row.returnPct, rowSign(row))}</b></td>
          <td className="muted">{fmt(row.days)}거래일</td>
        </tr>)}
      </tbody></table></div> : <Empty title={`아직 ${cohortLabel(cohort)} 참가자가 없어요.`}>{cohort === 'official' && live ? '대회 시작 전에 가입한 회원이 전체기간 순위에 올라요. 이번 기간에 가입했다면 중도 참가 순위를 확인해 보세요.' : null}</Empty>}
      <div className="leaderboard-note"><Icon name="clock" size={15}/>{live
        ? '모든 회원이 자동 참가해요. 수익률은 대회 시작 직전 거래일의 폐장 자산(없으면 투자 원금) 대비이고, 진행 중인 대회는 실시간 현재가로 계산해요.'
        : '발표용 가상 순위예요.'}</div>
    </section>
  </>;
}
