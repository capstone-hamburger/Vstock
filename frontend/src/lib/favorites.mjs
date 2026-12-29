// 관심 종목. 서버에 저장하지 않고 이 브라우저(localStorage)에만 회원별로 둔다. React와 무관한 순수 함수라 테스트에서 저장소를 주입한다.

/** 회원 구분 전에 쓰던 키. 회원별 값이 없을 때 한 번 이어받는다. */
export const LEGACY_FAVORITES_KEY = 'vstock-favorites';

/** 회원별 저장 키. 같은 브라우저에서 다른 계정으로 로그인해도 목록이 섞이지 않는다. */
export function favoritesKey(userId) {
  return `${LEGACY_FAVORITES_KEY}:${userId}`;
}

/** 저장된 JSON을 종목 ID 목록으로. 형식이 틀리거나 정수가 아닌 값은 버리고, 중복은 한 번만 둔다. */
export function parseFavorites(raw) {
  if (raw == null) return [];
  try {
    const saved = JSON.parse(raw);
    return Array.isArray(saved) ? [...new Set(saved.filter(id => Number.isSafeInteger(id) && id > 0))] : [];
  } catch {
    return [];
  }
}

/** 회원의 관심 종목. 회원별 값이 없으면 예전 키를 쓴다. 저장소를 못 읽으면 빈 목록. */
export function readFavorites(storage, userId) {
  try {
    const own = storage?.getItem(favoritesKey(userId));
    return parseFavorites(own ?? storage?.getItem(LEGACY_FAVORITES_KEY));
  } catch {
    return [];
  }
}

/** @returns 저장했으면 true. 실패하면(저장 공간 부족, 사생활 보호 모드) 이번 화면에서만 유지된다 */
export function writeFavorites(storage, userId, ids) {
  try {
    storage.setItem(favoritesKey(userId), JSON.stringify(ids));
    return true;
  } catch {
    return false;
  }
}

/** 있으면 빼고 없으면 뒤에 넣는다. */
export function toggleFavorite(ids, id) {
  return ids.includes(id) ? ids.filter(value => value !== id) : [...ids, id];
}

/** 지금 거래 가능한 종목 중 관심 종목(관심 등록 순). 상장 폐지 등으로 사라진 종목은 빼고 보여 준다. */
export function favoriteStocks(ids, stocks) {
  return ids.map(id => stocks.find(stock => stock.id === id)).filter(Boolean);
}
