-- Keep the displayed story consistent with the scaled cash effects.
UPDATE turning_points
SET description = '단골손님이 요즘 일이 끊겼다며 한 달만 외상을 부탁합니다. 당장은 돈이 없지만 일자리를 구하면 다음 달에 갚겠다고 합니다.'
WHERE code = 'MI_CREDIT_TAB';

UPDATE turning_point_options o
SET label = '일부만 외상, 나머진 다음에'
FROM turning_points p
WHERE o.turning_point_id = p.id AND p.code = 'MI_CREDIT_TAB' AND o.order_no = 2;

UPDATE turning_point_options o
SET on_success = o.on_success || '[{"type":"STAT","stat":"network","delta":-1}]'::jsonb,
    success_text = '제시간에 회식을 마쳤습니다. 팀장님은 다음 회식은 다른 곳을 알아보겠다고 했습니다.'
FROM turning_points p
WHERE o.turning_point_id = p.id AND p.code = 'MI_OFFICE_DINNER' AND o.order_no = 3;

UPDATE turning_point_options o
SET on_success = o.on_success || '[{"type":"CASH","amount":-125000,"memo":"단골 서비스 준비비"}]'::jsonb,
    success_text = '단골손님을 위해 간단한 서비스를 준비했습니다. 손님들이 한결 반갑게 인사했습니다.'
FROM turning_points p
WHERE o.turning_point_id = p.id AND p.code = 'MD_FOOT_TRAFFIC_DOWN' AND o.order_no = 2;

-- Do not erase actual missions from games created earlier but finished after V14.
ALTER TABLE game_records ALTER COLUMN mission_code DROP NOT NULL, ALTER COLUMN mission_code DROP DEFAULT;
UPDATE game_records r SET mission_code = NULL
FROM games g, flyway_schema_history h
WHERE r.game_id = g.id AND NOT (g.settings ? 'event.minor.enabled')
  AND h.version = '14' AND h.success
  AND r.ended_at < (h.installed_on AT TIME ZONE current_setting('TimeZone'))
  AND r.mission_code = 'SURVIVE_3Y' AND NOT r.mission_achieved AND r.mission_achieved_turn IS NULL;
