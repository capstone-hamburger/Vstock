import React, {useEffect, useState} from 'react';

/** 장 시간 연장 켜기·끄기. 시장 전체에 적용된다. 서버에 API가 없으면(이전 버전) 표시하지 않는다. */
export default function MarketHoursToggle({api, session, notify, onSessionLost}) {
  const [hours, setHours] = useState(null), [busy, setBusy] = useState(false);
  useEffect(() => {
    let active = true;
    api.fetchMarketHours().then(value => { if (active) setHours(value); }).catch(() => {});
    return () => { active = false; };
  }, [api]);
  if (typeof hours?.extended !== 'boolean') return null;

  async function toggle() {
    setBusy(true);
    try {
      const next = await api.updateMarketHours(!hours.extended, session);
      setHours(next);
      notify(`장 시간을 ${next.openTime}~${next.closeTime}로 바꿨어요.`);
    } catch (failure) {
      if (failure.status === 401 || failure.code === 'USER_MISMATCH') onSessionLost(failure);
      else notify(failure.message, 'error');
    } finally { setBusy(false); }
  }
  return <button className={`button secondary small market-hours ${hours.extended ? 'on' : ''}`} role="switch" aria-checked={hours.extended}
    aria-label="장 시간 연장" title={`현재 장 시간 ${hours.openTime}~${hours.closeTime}`} onClick={toggle} disabled={busy}>
    장 시간 연장 <b>{hours.extended ? 'ON' : 'OFF'}</b><span>{hours.openTime}~{hours.closeTime}</span>
  </button>;
}
