package db.migration;

import com.seah.startupsim.game.ContentVersions;
import com.seah.startupsim.game.EventDefinitionRepository;
import com.seah.startupsim.game.EventDefinitionValidator;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.json.JsonMapper;

/** V16의 사용 시 검증을 한 번 적용해 기존 게임과 주간 조건을 초기 버전에 고정한다. */
public class V17_1__pin_initial_content extends BaseJavaMigration {
    @Override
    public void migrate(Context context) {
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        // 이전 애플리케이션 쓰기가 남아 있어도 백필과 NOT NULL 사이에 NULL 핀이 들어오지 않는다.
        jdbc.execute("LOCK TABLE weekly_challenges, games IN ACCESS EXCLUSIVE MODE");
        var json = JsonMapper.builder().build();
        var definitions = new EventDefinitionRepository(jdbc, json, new EventDefinitionValidator());
        long initial = new ContentVersions(jdbc, json, definitions).publish();
        jdbc.update("UPDATE games SET content_version_id = ? WHERE content_version_id IS NULL", initial);
        jdbc.update("UPDATE weekly_challenges SET content_version_id = ? WHERE content_version_id IS NULL", initial);
        jdbc.execute("""
                ALTER TABLE games ALTER COLUMN content_version_id SET NOT NULL,
                    ALTER COLUMN content_version_id SET DEFAULT latest_content_version_id()
                """);
        jdbc.execute("""
                ALTER TABLE weekly_challenges ALTER COLUMN content_version_id SET NOT NULL,
                    ALTER COLUMN content_version_id SET DEFAULT latest_content_version_id()
                """);
    }
}
