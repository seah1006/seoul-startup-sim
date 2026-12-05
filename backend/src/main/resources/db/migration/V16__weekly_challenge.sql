CREATE TABLE weekly_challenges (
    week_start date PRIMARY KEY CHECK (extract(isodow FROM week_start) = 1),
    seed bigint NOT NULL,
    start_quarter char(5) NOT NULL,
    last_quarter char(5) NOT NULL,
    initial_capital bigint NOT NULL,
    settings jsonb NOT NULL,
    area_code text NOT NULL,
    area_name text NOT NULL,
    district_code text,
    service_code text NOT NULL,
    service_name text NOT NULL,
    geom geometry(Point,4326) NOT NULL,
    area_m2 numeric,
    event_area_type jsonb NOT NULL,
    challenge_owner_stats jsonb NOT NULL,
    mission_code text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE weekly_data_pins (
    week_start date REFERENCES weekly_challenges(week_start),
    source text NOT NULL,
    version_id bigint NOT NULL REFERENCES data_versions(id),
    PRIMARY KEY (week_start, source, version_id)
);
CREATE INDEX weekly_data_pins_version ON weekly_data_pins (version_id);
CREATE TABLE weekly_rivals (
    week_start date REFERENCES weekly_challenges(week_start),
    sbiz_store_id text,
    is_virtual boolean NOT NULL DEFAULT false,
    service_code text NOT NULL,
    geom geometry(Point,4326) NOT NULL,
    is_franchise boolean NOT NULL DEFAULT false,
    opened_turn int NOT NULL DEFAULT 0,
    PRIMARY KEY (week_start, sbiz_store_id)
);
ALTER TABLE games ADD COLUMN weekly_of date REFERENCES weekly_challenges(week_start);
ALTER TABLE game_records ADD COLUMN weekly_of date REFERENCES weekly_challenges(week_start);
CREATE INDEX game_records_weekly_scores ON game_records
    (weekly_of, user_id, survived_quarters DESC, total_profit DESC, best_quarter_profit DESC, shop_count DESC, game_id)
    WHERE weekly_of IS NOT NULL;
CREATE TABLE weekly_requests (
    user_id bigint REFERENCES users(id),
    week_start date REFERENCES weekly_challenges(week_start),
    key varchar(100),
    response jsonb NOT NULL,
    PRIMARY KEY (user_id, week_start, key)
);
-- 상권 메타 변경이 자치구 평균 대체값을 바꾸지 않도록 함께 고정한다.
CREATE TABLE weekly_district_averages (
    week_start date REFERENCES weekly_challenges(week_start),
    quarter char(5),
    average_sales bigint,
    PRIMARY KEY (week_start, quarter)
);
-- 주간 원본의 재도전은 시장 스냅샷만 이어받고 주간 랭킹에 들어가지 않는다.
ALTER TABLE games ADD COLUMN weekly_market_of date REFERENCES weekly_challenges(week_start);
