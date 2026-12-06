import { KakaoCallback } from './components/Kakao';
import { Legal } from './components/Legal';
import BoardList from './components/BoardList';
import BoardDetail from './components/BoardDetail';
import { BoardEdit, BoardWrite } from './components/BoardEditor';
import { AuthHeader, Login, MyAccount, MemberOnly } from './components/Auth';
import { BrowserRouter, Link, Route, Routes } from 'react-router-dom';
import { useMock } from './api/client';
import { RankingsScreen } from './components/Rankings';
import Home from './pages/Home';
import NewOwner from './pages/NewOwner';
import Game from './pages/GamePage';
import Challenge from './pages/Challenge';
import Weekly from './pages/Weekly';
function AppShell() {
  return (
    <>
      <header>
        <div className="site-container header-inner">
          <Link className="brand" to="/">
            골목장부
          </Link>
          <nav className="header-links" aria-label="상단 메뉴">
            <Link to="/board">커뮤니티</Link>
            <AuthHeader />
            <span className={useMock ? 'badge mock-badge' : 'badge'}>
              {useMock ? '연습 모드 · 목 데이터' : '실제 데이터 모드'}
            </span>
          </nav>
        </div>
      </header>
      <main className="site-container">
        <Routes>
          <Route path="/login" element={<Login key="login" />} />
          <Route path="/signup" element={<Login key="signup" signup />} />
          <Route path="/auth/kakao/callback" element={<KakaoCallback />} />
          <Route path="/privacy" element={<Legal privacy />} />
          <Route path="/terms" element={<Legal />} />
          <Route path="/me" element={<MyAccount />} />
          <Route path="/" element={<Home />} />
          <Route path="/board" element={<BoardList />} />
          <Route path="/board/posts/:postId" element={<BoardDetail />} />
          <Route
            path="/board/write"
            element={
              <MemberOnly>
                <BoardWrite />
              </MemberOnly>
            }
          />
          <Route
            path="/board/posts/:postId/edit"
            element={
              <MemberOnly>
                <BoardEdit />
              </MemberOnly>
            }
          />
          <Route
            path="/board/me"
            element={
              <MemberOnly>
                <BoardList key="mine" mine />
              </MemberOnly>
            }
          />
          <Route path="/rankings" element={<RankingsScreen />} />
          <Route path="/weekly" element={<Weekly />} />
          <Route path="/new" element={<NewOwner />} />
          <Route path="/challenge/:id" element={<Challenge />} />
          <Route path="/games/:id" element={<Game />} />
          <Route
            path="*"
            element={
              <section>
                <h1>페이지를 찾을 수 없어요</h1>
                <p>주소를 확인하거나 홈에서 다시 시작해 주세요.</p>
                <Link to="/">홈으로 돌아가기</Link>
              </section>
            }
          />
        </Routes>
      </main>
      <footer>
        <nav aria-label="서비스 정책">
          <Link to="/privacy">개인정보처리방침</Link>
          {' · '}
          <Link to="/terms">이용약관</Link>
        </nav>
        출처: 서울 열린데이터광장 상권분석서비스 · 공공데이터포털 소상공인 상가정보. 게임 속 반응과
        이벤트는 가상입니다.
      </footer>
    </>
  );
}
export default function App() {
  return (
    <BrowserRouter>
      <AppShell />
    </BrowserRouter>
  );
}
