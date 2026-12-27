// HTTP 공통 처리. 로그인하면 받는 액세스 토큰(JWT)을 Authorization: Bearer 헤더로 보낸다.
//
// 토큰은 tokenStore에 회원 ID·이메일·만료 시각과 함께 저장한다. 기본값은 메모리이고, 화면은 localStorage를 넘겨
// 여러 탭이 같은 로그인을 쓴다(이전 세션 쿠키와 같은 동작). 다른 탭이 다른 계정으로 로그인하면 저장된 토큰의 회원이
// 바뀌므로, session을 넘긴 요청은 화면이 아는 회원과 토큰의 회원이 같을 때만 보낸다.
// 토큰은 인증이 필요한 요청(session 또는 auth)에만 싣는다. 만료된 토큰을 공개 API에 보내면 서버가 401을 주기 때문이다.

export class ApiError extends Error {
  constructor(message, status = 0, code) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const IDEMPOTENCY_HEADER = 'Idempotency-Key';
export const TOKEN_KEY = 'vstock-access-token';
export const sessionChanged = () => new ApiError('로그인 세션이 바뀌었어요. 다시 로그인해 주세요.', 409, 'USER_MISMATCH');
export const orderResultUnknown = () => new ApiError('처리 결과 확인 중', 0, 'ORDER_RESULT_UNKNOWN');
const loginRequired = () => new ApiError('로그인이 필요해요.', 401);

const statusMessages = {
  400: '요청 값을 확인해 주세요.',
  401: '로그인이 필요해요.',
  403: '요청 권한을 확인하지 못했어요. 다시 시도해 주세요.',
  404: '대상을 찾지 못했어요.',
  409: '지금 처리할 수 없는 요청이에요.',
  415: '요청 형식이 올바르지 않아요.',
};

const positiveId = value => Number.isSafeInteger(value) && value > 0;

function isToken(value) {
  return typeof value?.accessToken === 'string' && value.accessToken !== '' && positiveId(value.userId)
    && typeof value.email === 'string' && value.email !== '' && Number.isFinite(value.expiresAt);
}

/** 메모리 토큰 저장소. 테스트와 Web Storage를 쓸 수 없는 환경에서 쓴다. */
export function createMemoryTokenStore(initial = null) {
  let value = initial;
  return {get: () => value, set(next) { value = next; }, remove() { value = null; }};
}

/** Web Storage(localStorage 등) 토큰 저장소. 읽기·쓰기에 실패하면 로그인되지 않은 것으로 본다. */
export function createStorageTokenStore(storage) {
  return {
    get() {
      try { return JSON.parse(storage?.getItem(TOKEN_KEY)); } catch { return null; }
    },
    set(value) {
      try { storage?.setItem(TOKEN_KEY, JSON.stringify(value)); } catch { /* 무시 */ }
    },
    remove() {
      try { storage?.removeItem(TOKEN_KEY); } catch { /* 무시 */ }
    },
  };
}

export function createApiClient({
  fetcher = (...args) => fetch(...args), timeoutMs = 15000, isCurrentSession = () => true,
  tokenStore = createMemoryTokenStore(), now = () => Date.now(),
} = {}) {
  /** 저장된 토큰. 형식이 다르거나 만료됐으면 지우고 null을 반환한다. */
  function currentToken() {
    const token = tokenStore.get();
    if (token == null) return null;
    if (!isToken(token) || token.expiresAt <= now()) {
      tokenStore.remove();
      return null;
    }
    return token;
  }

  /** POST /auth/login 응답을 저장하고 토큰의 회원을 반환한다. */
  function saveToken(response) {
    const {accessToken, tokenType, expiresIn, userId, email} = response ?? {};
    const token = {accessToken, userId, email, expiresAt: now() + expiresIn * 1000};
    if (tokenType !== 'Bearer' || !Number.isFinite(expiresIn) || expiresIn <= 0 || !isToken(token)) {
      throw new ApiError('로그인 응답을 읽지 못했어요. 잠시 후 다시 시도해 주세요.');
    }
    tokenStore.set(token);
    return {userId, email};
  }

  /** session 회원의 토큰만 지운다. 다른 탭이 다른 계정으로 로그인했으면 그 토큰은 남기고 USER_MISMATCH를 던진다. */
  function clearToken(session) {
    const token = currentToken();
    if (session && token && token.userId !== session.userId) throw sessionChanged();
    tokenStore.remove();
  }

  async function request(path, options = {}) {
    const {method = 'GET', json, headers: extraHeaders, session, auth = false, idempotencyKey} = options;
    const mutating = method !== 'GET';
    if (session && !isCurrentSession(session)) throw sessionChanged();
    let token = null;
    if (session || auth) {
      if (session && session.userId == null) throw sessionChanged();
      token = currentToken();
      if (!token) throw loginRequired();
      if (session && token.userId !== session.userId) throw sessionChanged();
    }
    const headers = {Accept: 'application/json', ...extraHeaders};
    let body;
    if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
    if (token) headers.Authorization = `Bearer ${token.accessToken}`;
    if (idempotencyKey) headers[IDEMPOTENCY_HEADER] = idempotencyKey;

    let response;
    try {
      response = await fetcher(path, {
        method, headers, body, credentials: 'same-origin', cache: 'no-store',
        signal: typeof AbortSignal?.timeout === 'function' ? AbortSignal.timeout(timeoutMs) : undefined,
      });
    } catch {
      if (idempotencyKey) throw orderResultUnknown();
      throw new ApiError('서버와 연결하지 못했어요. 연결을 확인하고 다시 시도해 주세요.');
    }

    if (session && !mutating && !isCurrentSession(session)) throw sessionChanged();
    // 만료·위조된 토큰은 지운다. 그사이 다른 탭이 새로 로그인했으면 새 토큰은 그대로 둔다.
    if (token && response.status === 401 && tokenStore.get()?.accessToken === token.accessToken) tokenStore.remove();
    if (idempotencyKey && response.status === 408) throw orderResultUnknown();

    let raw;
    try { raw = await response.text(); }
    catch (error) {
      if (idempotencyKey && (response.ok || response.status >= 500)) throw orderResultUnknown();
      if (!idempotencyKey) throw error;
    }
    let data = null;
    if (raw) {
      try { data = JSON.parse(raw); } catch { data = null; }
    }
    if (!response.ok) {
      // ResponseStatusException은 기본 설정에서 message를 비워 보낸다. 상태 코드별 문구로 보완한다.
      const message = (data && typeof data.message === 'string' && data.message) || statusMessages[response.status]
        || `요청을 처리하지 못했어요. (${response.status})`;
      throw new ApiError(message, response.status, data?.code);
    }
    return data;
  }

  return {request, currentToken, saveToken, clearToken};
}
