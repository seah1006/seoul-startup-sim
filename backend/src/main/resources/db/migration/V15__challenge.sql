ALTER TABLE games ADD COLUMN challenge_of bigint REFERENCES games(id),
    ADD COLUMN challenge_owner_stats jsonb;
ALTER TABLE game_records ADD COLUMN challenge_of bigint;
ALTER TABLE shops ADD COLUMN event_area_type jsonb;

-- 첫 정산 전에는 능력치를 바꾸는 경로가 없다. 이미 정산한 이전 게임은 추측해서 복원하지 않는다.
UPDATE games g SET challenge_owner_stats = to_jsonb(o) - 'game_id' - 'name'
FROM owners o WHERE o.game_id = g.id
  AND NOT EXISTS (SELECT 1 FROM turn_results t WHERE t.game_id = g.id);

-- 이전 기록 중 첫 정산을 하지 않은 가게만 현재 카탈로그를 시작 조건으로 고정할 수 있다.
UPDATE shops s SET event_area_type = coalesce(to_jsonb(a.area_type_name), 'null'::jsonb)
FROM games g, trade_areas a WHERE g.id = s.game_id AND a.area_code = s.area_code
  AND g.challenge_owner_stats IS NOT NULL;

CREATE TABLE challenge_requests (
    user_id bigint NOT NULL REFERENCES users(id),
    source_game_id bigint NOT NULL REFERENCES games(id),
    key varchar(100) NOT NULL,
    response jsonb NOT NULL,
    PRIMARY KEY (user_id, source_game_id, key)
);
