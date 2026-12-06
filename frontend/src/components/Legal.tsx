import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { authApi } from '../api/auth';
import type { PublicConfig } from '../api/auth';

export function usePublicConfig() {
  const [config, setConfig] = useState<PublicConfig>();
  useEffect(() => {
    let active = true;
    void authApi.config().then(
      (value) => {
        if (active) setConfig(value);
      },
      () => {},
    );
    return () => {
      active = false;
    };
  }, []);
  return config;
}

export function Agreement() {
  return (
    <label className="legal-agreement">
      <input type="checkbox" name="agreeTerms" required />
      <span>
        <Link to="/terms" target="_blank" rel="noopener noreferrer">
          이용약관
        </Link>{' '}
        및{' '}
        <Link to="/privacy" target="_blank" rel="noopener noreferrer">
          개인정보처리방침
        </Link>
        에 동의합니다 (필수)
      </span>
    </label>
  );
}

export function Legal({ privacy = false }: { privacy?: boolean }) {
  const config = usePublicConfig();
  const contact =
    config && config.contactName.trim() && config.contactEmail.trim() ? config : undefined;
  return (
    <article className="card">
      <h1>{privacy ? '개인정보처리방침' : '이용약관'}</h1>
      <p>시행일: {config?.termsVersion ?? '2026-12-06'}</p>
      {privacy ? (
        <>
          <h2>수집하는 항목과 이용 목적</h2>
          <p>
            아이디, 닉네임, 비밀번호는 가입·인증·계정 관리에 이용합니다. 비밀번호는 원문을 저장하지
            않고 BCrypt 해시만 저장합니다. 카카오 로그인은 회원번호만 계정에 저장하며, 카카오
            프로필이나 이메일을 수집하지 않습니다.
          </p>
          <p>
            게임 진행·순위·공유 기능에는 게임 기록을, 커뮤니티 운영에는 게시글과 댓글을 이용합니다.
            가입 시 필수 동의 시각과 약관 버전을 저장합니다.
          </p>
          <p>
            가입·로그인 등 일부 요청의 접속 IP는 요청 횟수를 제한하기 위해 서버 메모리에서
            사용합니다. 현재 배포 설정에서는 요청별 접속 로그를 활성화하지 않습니다.
          </p>
          <h2>보관 및 탈퇴</h2>
          <p>
            탈퇴하면 계정을 비활성화하고 닉네임을 ‘탈퇴한 사장님’으로 바꾸며, 카카오 회원번호를
            지우고 로그인 세션을 폐기합니다. 기존 아이디와 비밀번호 해시, 동의 기록, 게임 기록,
            게시글과 댓글은 자동 삭제되지 않으며 별도 자동 삭제 기한이 설정되어 있지 않습니다.
            게시물 본문을 바꾸거나 본문 속 개인정보를 지우지는 않습니다.
          </p>
          <h2>제3자 제공 및 처리 위탁</h2>
          <p>
            개인정보를 제3자에게 제공하지 않습니다. 서버는 Oracle Cloud 춘천 리전에서 운영하며
            카카오 로그인을 선택하시면 카카오의 인증 서비스를 사용합니다.
          </p>
          <h2>브라우저 저장소</h2>
          <p>
            일반 이용자 로그인에는 인증 쿠키 대신 브라우저 로컬 저장소에 서비스 토큰을 보관합니다.
            카카오 로그인 중에는 같은 탭의 세션 저장소로 시작한 인증 요청을 확인합니다.
          </p>
          <h2>이용자 권리와 연락처</h2>
          <p>
            내 계정에서 닉네임 수정 및 탈퇴를 하실 수 있습니다. 개인정보 열람·정정·삭제·처리정지
            요청은 개인정보 보호책임자에게 문의해 주세요.
          </p>
          <p>
            {contact ? (
              <>
                개인정보 보호책임자: {contact.contactName} ({contact.contactEmail})
              </>
            ) : (
              '운영자 연락처 준비 중'
            )}
          </p>
        </>
      ) : (
        <>
          <h2>서비스와 데이터 출처</h2>
          <p>
            골목장부는 서울시 공공데이터를 바탕으로 만든 가상 창업 게임입니다. 서울 열린데이터광장
            상권분석서비스와 공공데이터포털 소상공인 상가정보를 이용합니다. 게임 속 반응과 사건은
            가상이며 결과는 실제 창업·투자 조언이 아닙니다.
          </p>
          <h2>게시물과 계정</h2>
          <p>
            게시글과 댓글을 작성한 이용자는 그 내용에 책임을 집니다. 다른 사람의 권리를 침해하거나
            운영을 방해하는 게시물은 운영자가 숨기거나 삭제할 수 있습니다. 로그인 시도가 반복해서
            실패하면 계정 로그인이 일시 제한될 수 있습니다.
          </p>
          <h2>이용상의 한계</h2>
          <p>
            게임의 추정값이나 결과가 실제 사업 성과를 보장하지 않습니다. 실제 창업 또는 투자 결정을
            내리실 때 게임 결과를 근거로 사용하지 마세요.
          </p>
          <h2>변경 안내</h2>
          <p>약관이 바뀌면 이 페이지에서 변경 내용과 시행일을 안내합니다.</p>
        </>
      )}
    </article>
  );
}
