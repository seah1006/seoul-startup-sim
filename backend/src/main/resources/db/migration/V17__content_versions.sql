-- 정의는 편집용 원본을 유지하고, 게임은 생성 후 바뀌지 않는 콘텐츠 문서를 참조한다.
-- 테이블·컬럼만 만든다. 첫 버전 게시와 기존 게임·주간 조건 고정은 앱 기동 시 ContentBootstrap이 한다
-- (마이그레이션이 바뀌는 앱 클래스에 의존하지 않고, 큰 테이블을 배타 잠금하지 않기 위해서다).
CREATE TABLE content_versions (
    id bigserial PRIMARY KEY,
    created_at timestamptz NOT NULL DEFAULT now(),
    -- 키를 정렬한 압축 JSON 문서의 SHA-256. 내용이 같으면 새 버전을 만들지 않는 데 쓴다.
    checksum text NOT NULL CHECK (checksum ~ '^[0-9a-f]{64}$'),
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object')
);

-- 게시는 advisory lock으로 직렬화되므로 커밋된 최대 id가 최신 버전이다. 버전이 없으면 NULL(컬럼 기본값용:
-- 이전 앱으로 롤백한 상태에서도 게임 생성이 막히지 않고, NULL 행은 다음 기동 때 부트스트랩이 고정한다).
CREATE FUNCTION latest_content_version_id() RETURNS bigint LANGUAGE sql STABLE AS $$
    SELECT max(id) FROM content_versions
$$;

-- 현재 앱의 게임·주간 조건 생성용. 부트스트랩 전이면 라이브 정의로 대신하지 않도록 오류를 낸다.
CREATE FUNCTION require_content_version_id() RETURNS bigint LANGUAGE plpgsql STABLE AS $$
DECLARE
    latest bigint := latest_content_version_id();
BEGIN
    IF latest IS NULL THEN
        RAISE EXCEPTION 'CONTENT_NOT_BOOTSTRAPPED: 콘텐츠 버전 부트스트랩이 끝나지 않았습니다';
    END IF;
    RETURN latest;
END
$$;

-- NULL 허용: 기능 도입 전 행은 부트스트랩이 첫 버전에 고정한다. 기본값 없이 추가해 테이블 재작성이 없다.
ALTER TABLE games ADD COLUMN content_version_id bigint REFERENCES content_versions(id) ON DELETE RESTRICT;
ALTER TABLE weekly_challenges ADD COLUMN content_version_id bigint REFERENCES content_versions(id) ON DELETE RESTRICT;
-- 컬럼 추가 뒤 따로 거는 기본값은 이후 INSERT에만 적용된다(이전 앱으로 롤백했을 때 새 게임도 최신 버전에 고정).
ALTER TABLE games ALTER COLUMN content_version_id SET DEFAULT latest_content_version_id();
ALTER TABLE weekly_challenges ALTER COLUMN content_version_id SET DEFAULT latest_content_version_id();

-- 선택지 ID는 라이브 정의가 아니라 발생 당시 payload의 식별자다.
ALTER TABLE game_turning_points DROP CONSTRAINT game_turning_points_chosen_option_id_fkey;
