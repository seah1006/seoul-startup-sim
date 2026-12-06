export type UserMe = {
  userId: number;
  loginId: string | null;
  nickname: string;
  role: 'GUEST' | 'MEMBER';
  createdAt: string;
  kakaoLinked: boolean;
  hasPassword: boolean;
};
type Member = {
  user: UserMe;
  password: string | null;
  failures: number;
  firstFailure: number;
  lockedUntil: number;
  deleted?: boolean;
};
type Db = { members: Member[]; sessions: Record<string, number>; next: number };
const key = 'sss-mock-auth-v1';
function load(): Db {
  return JSON.parse(localStorage.getItem(key) || '{"members":[],"sessions":{},"next":2}');
}
function save(db: Db) {
  localStorage.setItem(key, JSON.stringify(db));
}
function fail(status: number, code: string, message: string): never {
  throw Object.assign(new Error(message), { status, code });
}
export function mockUser(token: string | null): UserMe | undefined {
  if (token === 'mock-guest')
    return {
      userId: 1,
      loginId: null,
      nickname: '연습 사장님',
      role: 'GUEST',
      createdAt: '2026-11-18T00:00:00Z',
      kakaoLinked: false,
      hasPassword: false,
    };
  const db = load();
  const member = db.members.find((m) => !m.deleted && m.user.userId === db.sessions[token || '']);
  if (!member) return;
  return {
    ...member.user,
    hasPassword: member.user.hasPassword ?? Boolean(member.password),
    kakaoLinked: member.user.kakaoLinked ?? false,
  };
}
const kakaoStateKey = 'sss-mock-kakao-state';
let deletionProof: { session: string | null; value: string; expires: number } | undefined;
export function mockAuth(
  path: string,
  method: string,
  token: string | null,
  body?: unknown,
): unknown {
  const db = load(),
    b = (body || {}) as Record<string, string> & { agreeTerms?: boolean },
    user = mockUser(token),
    member = db.members.find((m) => m.user.userId === user?.userId);
  const issue = (m: Member) => {
    const next = 'mock-member-' + m.user.userId + '-' + db.next++;
    db.sessions[next] = m.user.userId;
    save(db);
    return { token: next, user: m.user };
  };
  if (path === '/public-config')
    return { kakaoEnabled: true, contactName: '', contactEmail: '', termsVersion: '2026-12-06' };
  if (path === '/auth/kakao/authorize') {
    if ((b.mode === 'link' || b.mode === 'reauth') && !member)
      fail(403, 'MEMBER_REQUIRED', '회원 인증이 필요해요.');
    if (b.mode === 'link' && member) {
      if (!member.password) fail(400, 'PASSWORD_REQUIRED', '확인할 비밀번호가 없습니다.');
      if (member.lockedUntil > Date.now())
        fail(423, 'ACCOUNT_LOCKED', '잠시 후 다시 시도해 주세요.');
      if (member.password !== b.currentPassword) {
        if (Date.now() - member.firstFailure > 900000) {
          member.failures = 0;
          member.firstFailure = Date.now();
        }
        if (++member.failures >= 5) member.lockedUntil = Date.now() + 900000;
        save(db);
        if (member.lockedUntil > Date.now())
          fail(423, 'ACCOUNT_LOCKED', '잠시 후 다시 시도해 주세요.');
        fail(401, 'INVALID_CREDENTIALS', '아이디 또는 비밀번호를 확인해 주세요.');
      }
      member.failures = 0;
      save(db);
    }
    if (b.mode === 'reauth' && (!member?.user.kakaoLinked || member.password))
      fail(400, 'KAKAO_REAUTH_REQUIRED', '카카오로 다시 인증해 주세요.');
    const state = crypto.randomUUID();
    sessionStorage.setItem(
      kakaoStateKey,
      JSON.stringify({ state, token, mode: b.mode, expires: Date.now() + 600000 }),
    );
    return { url: '/auth/kakao/callback?' + new URLSearchParams({ code: 'mock-kakao', state }) };
  }
  if (path === '/auth/kakao/callback') {
    const pending = JSON.parse(sessionStorage.getItem(kakaoStateKey) ?? 'null');
    if (
      !pending ||
      b.state !== pending.state ||
      b.code !== 'mock-kakao' ||
      token !== pending.token ||
      pending.expires <= Date.now()
    )
      fail(400, 'INVALID_KAKAO_STATE', '카카오 로그인을 처음부터 다시 시작해 주세요.');
    sessionStorage.removeItem(kakaoStateKey);
    // 목 모드는 하나의 가상 카카오 계정을 사용한다.
    const existing = db.members.find((m) => !m.deleted && m.user.kakaoLinked);
    if (pending.mode === 'reauth') {
      if (!member || existing !== member)
        fail(403, 'KAKAO_ACCOUNT_MISMATCH', '가입할 때 사용한 카카오 계정으로 인증해 주세요.');
      deletionProof = { session: token, value: crypto.randomUUID(), expires: Date.now() + 300000 };
      return { token: null, user: member.user, deletionToken: deletionProof.value };
    }
    if (pending.mode === 'link') {
      if (!member) fail(403, 'MEMBER_REQUIRED', '회원 인증이 필요해요.');
      if (existing && existing !== member)
        fail(409, 'KAKAO_ALREADY_LINKED', '이미 연결된 카카오 계정이 있어요.');
      member.user.kakaoLinked = true;
      save(db);
      return { token: null, user: member.user };
    }
    if (existing) return issue(existing);
    if (user?.role === 'MEMBER') fail(409, 'ALREADY_MEMBER', '내 계정에서 카카오를 연결해 주세요.');
    if (b.agreeTerms !== true) {
      if (!pending.consent)
        sessionStorage.setItem(
          kakaoStateKey,
          JSON.stringify({ ...pending, consent: true, expires: Date.now() + 300000 }),
        );
      fail(409, 'TERMS_REQUIRED', '약관과 개인정보처리방침에 동의해 주세요.');
    }
    const m: Member = {
      user: {
        userId: user?.userId ?? db.next++,
        loginId: null,
        nickname: user?.nickname ?? '손님-' + pending.state.slice(0, 6),
        role: 'MEMBER',
        createdAt: new Date().toISOString(),
        kakaoLinked: true,
        hasPassword: false,
      },
      password: null,
      failures: 0,
      firstFailure: 0,
      lockedUntil: 0,
    };
    db.members.push(m);
    return issue(m);
  }
  if (path === '/auth/signup') {
    if (b.agreeTerms !== true)
      fail(400, 'TERMS_REQUIRED', '약관과 개인정보처리방침에 동의해 주세요.');
    if (user?.role === 'MEMBER') fail(409, 'ALREADY_MEMBER', '이미 가입한 회원입니다.');
    if (
      !/^[a-z0-9_]{4,20}$/.test(b.loginId) ||
      !validPassword(b.password) ||
      b.nickname.trim().length < 2 ||
      b.nickname.trim().length > 12
    )
      fail(400, 'VALIDATION_FAILED', '입력 형식을 확인해 주세요.');
    if (db.members.some((m) => m.user.loginId === b.loginId))
      fail(409, 'LOGIN_ID_TAKEN', '이미 사용 중인 아이디예요.');
    if (db.members.some((m) => !m.deleted && m.user.nickname === b.nickname.trim()))
      fail(409, 'NICKNAME_TAKEN', '이미 사용 중인 닉네임이에요.');
    const m: Member = {
      user: {
        userId: user?.role === 'GUEST' ? user.userId : db.next++,
        loginId: b.loginId,
        nickname: b.nickname.trim(),
        role: 'MEMBER',
        createdAt: new Date().toISOString(),
        kakaoLinked: false,
        hasPassword: true,
      },
      password: b.password,
      failures: 0,
      firstFailure: 0,
      lockedUntil: 0,
    };
    db.members.push(m);
    if (token) delete db.sessions[token];
    return issue(m);
  }
  if (path === '/auth/login') {
    const m = db.members.find((m) => !m.deleted && m.user.loginId === b.loginId);
    if (m && m.lockedUntil > Date.now())
      fail(423, 'ACCOUNT_LOCKED', '로그인이 15분 동안 잠겼어요. 잠시 후 다시 시도해 주세요.');
    if (!m || m.password !== b.password) {
      if (m) {
        if (Date.now() - m.firstFailure > 900000) {
          m.failures = 0;
          m.firstFailure = Date.now();
        }
        m.failures++;
        if (m.failures >= 5) m.lockedUntil = Date.now() + 900000;
        save(db);
        if (m.lockedUntil > Date.now()) fail(423, 'ACCOUNT_LOCKED', '로그인이 15분 동안 잠겼어요.');
      }
      fail(401, 'INVALID_CREDENTIALS', '아이디 또는 비밀번호를 확인해 주세요.');
    }
    m.failures = 0;
    return issue(m);
  }
  if (!user) fail(401, 'UNAUTHORIZED', '로그인이 필요해요');
  if (path === '/auth/logout') {
    delete db.sessions[token!];
    save(db);
    return null;
  }
  if (method === 'GET') return user;
  if (!member) fail(403, 'MEMBER_REQUIRED', '로그인이 필요해요');
  if (method === 'PATCH') {
    if (b.nickname.trim().length < 2 || b.nickname.trim().length > 12)
      fail(400, 'VALIDATION_FAILED', '닉네임은 2~12자예요.');
    if (db.members.some((m) => !m.deleted && m !== member && m.user.nickname === b.nickname.trim()))
      fail(409, 'NICKNAME_TAKEN', '이미 사용 중인 닉네임이에요.');
    member.user.nickname = b.nickname.trim();
    save(db);
    return member.user;
  }
  if (path === '/auth/me/kakao') {
    if (!member.user.hasPassword) fail(400, 'PASSWORD_REQUIRED', '다른 로그인 수단이 없어요.');
    member.user.kakaoLinked = false;
    for (const t in db.sessions)
      if (t !== token && db.sessions[t] === user.userId) delete db.sessions[t];
    save(db);
    return null;
  }
  if (!member.user.hasPassword) {
    if (method === 'PUT') fail(400, 'PASSWORD_REQUIRED', '변경할 비밀번호가 없어요.');
    if (
      !deletionProof ||
      deletionProof.session !== token ||
      deletionProof.value !== b.deletionToken ||
      deletionProof.expires <= Date.now()
    )
      fail(400, 'KAKAO_REAUTH_REQUIRED', '카카오로 다시 인증해 주세요.');
    deletionProof = undefined;
  } else if (member.password !== (b.currentPassword || b.password))
    fail(401, 'INVALID_CREDENTIALS', '비밀번호를 확인해 주세요.');
  if (method === 'PUT') {
    if (!validPassword(b.newPassword))
      fail(400, 'VALIDATION_FAILED', '비밀번호는 8~64자, 영문과 숫자를 포함해 주세요.');
    member.password = b.newPassword;
    for (const t in db.sessions)
      if (t !== token && db.sessions[t] === user.userId) delete db.sessions[t];
  }
  if (method === 'DELETE') {
    member.deleted = true;
    member.user.kakaoLinked = false;
    member.user.nickname = '탈퇴한 사장님';
    for (const t in db.sessions) if (db.sessions[t] === user.userId) delete db.sessions[t];
  }
  save(db);
  return null;
}
export function validPassword(value: string) {
  return (
    typeof value === 'string' &&
    value.length >= 8 &&
    value.length <= 64 &&
    /[a-zA-Z]/.test(value) &&
    /[0-9]/.test(value)
  );
}
