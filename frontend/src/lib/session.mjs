const CHANGE_KEY = 'vstock-session-change';

export function randomId() {
  return crypto.randomUUID?.() ?? crypto.getRandomValues(new Uint32Array(4)).join('-');
}

export function createSessionSync(tab) {
  function revision() {
    try { return tab.localStorage.getItem(CHANGE_KEY); } catch { return null; }
  }

  return {
    revision,
    announce() {
      const next = randomId();
      try { tab.localStorage.setItem(CHANGE_KEY, next); } catch { return revision(); }
      return next;
    },
    subscribe(onChange) {
      const listener = event => {
        if (event.key === CHANGE_KEY || event.key === null) onChange();
      };
      tab.addEventListener('storage', listener);
      return () => tab.removeEventListener('storage', listener);
    },
  };
}
