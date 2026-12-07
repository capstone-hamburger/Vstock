// HTTP 공통 처리. 세션 쿠키(JSESSIONID)와 Spring Security CSRF 토큰을 다룬다.
//
// GET /auth/csrf에서 보안 토큰과 서버가 확인한 회원 정보를 받는다.
// 로그인·로그아웃하면 서버가 세션과 토큰을 바꾸므로 그 뒤에는 토큰을 다시 받아야 한다(clearCsrf).
// 403의 CSRF 재시도는 주문을 요청한 회원과 갱신된 세션이 같을 때만 허용한다.
// session을 넘긴 조회(GET)도 같은 토큰으로 회원을 확인하고, 응답이 온 뒤 다른 탭에서 계정이 바뀌었으면 버린다.

export class ApiError extends Error {
  constructor(message, status = 0, code) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const IDEMPOTENCY_HEADER = 'Idempotency-Key';
export const sessionChanged = () => new ApiError('로그인 세션이 바뀌었어요. 다시 로그인해 주세요.', 409, 'USER_MISMATCH');
export const orderResultUnknown = () => new ApiError('처리 결과 확인 중', 0, 'ORDER_RESULT_UNKNOWN');

const statusMessages = {
  400: '요청 값을 확인해 주세요.',
  401: '로그인이 필요해요.',
  403: '요청 권한을 확인하지 못했어요. 다시 시도해 주세요.',
  404: '대상을 찾지 못했어요.',
  409: '지금 처리할 수 없는 요청이에요.',
  415: '요청 형식이 올바르지 않아요.',
};

export function createApiClient({fetcher = (...args) => fetch(...args), timeoutMs = 15000, isCurrentSession = () => true} = {}) {
  let csrf = null;

  async function fetchCsrf() {
    // 토큰 조회 오류는 주문 서버가 요청을 거절했다는 뜻이 아니다.
    const token = await request('/auth/csrf').catch(error => { throw new ApiError(error.message); });
    if (!token || typeof token.token !== 'string' || typeof token.headerName !== 'string') {
      throw new ApiError('보안 토큰을 받지 못했어요. 잠시 후 다시 시도해 주세요.');
    }
    const {userId, email} = token;
    const anonymous = userId === null && email === null;
    const authenticated = Number.isSafeInteger(userId) && userId > 0 && typeof email === 'string' && email.trim() !== '';
    if (!anonymous && !authenticated) throw new ApiError('서버에서 로그인 계정을 확인하지 못했어요.');
    csrf = token;
    return token;
  }

  async function request(path, options = {}) {
    const {method = 'GET', json, form, headers: extraHeaders, retryCsrf = true, session, idempotencyKey} = options;
    const mutating = method !== 'GET';
    if (session && !isCurrentSession(session)) throw sessionChanged();
    const token = mutating || session ? csrf ?? await fetchCsrf() : null;
    if (session) {
      if (!isCurrentSession(session)) throw sessionChanged();
      if (token?.userId === null) throw new ApiError(statusMessages[401], 401);
      if (token?.userId !== session.userId || session.userId == null) throw sessionChanged();
    }
    const headers = {Accept: 'application/json', ...extraHeaders};
    let body;
    if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
    if (form !== undefined) { headers['Content-Type'] = 'application/x-www-form-urlencoded'; body = new URLSearchParams(form).toString(); }
    if (token && mutating) headers[token.headerName] = token.token;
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
    if (response.status === 403 && mutating && retryCsrf) {
      csrf = null;
      return request(path, {...options, retryCsrf: false});
    }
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

  return {
    request,
    fetchCsrf,
    clearCsrf() { csrf = null; },
  };
}
