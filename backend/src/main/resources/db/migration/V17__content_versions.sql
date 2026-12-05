-- 정의는 편집용 원본을 유지하고, 게임은 생성 후 바뀌지 않는 콘텐츠 문서를 참조한다.
CREATE TABLE content_versions (
    id bigserial PRIMARY KEY,
    created_at timestamptz NOT NULL DEFAULT now(),
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object')
);

-- 관리자 저장과 신규 생성은 커밋된 최신 버전만 관측한다. V17.1에서 초기 버전을 채운다.
CREATE FUNCTION latest_content_version_id() RETURNS bigint LANGUAGE sql STABLE AS $$
    SELECT max(id) FROM content_versions
$$;

ALTER TABLE games ADD COLUMN content_version_id bigint REFERENCES content_versions(id) ON DELETE RESTRICT;
ALTER TABLE weekly_challenges ADD COLUMN content_version_id bigint REFERENCES content_versions(id) ON DELETE RESTRICT;

-- 선택지 ID는 라이브 정의가 아니라 발생 당시 payload의 식별자다.
ALTER TABLE game_turning_points DROP CONSTRAINT game_turning_points_chosen_option_id_fkey;
