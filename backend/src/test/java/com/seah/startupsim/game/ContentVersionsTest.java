package com.seah.startupsim.game;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ContentVersionsTest {
    @Test
    void previouslyPublishedVersionLoadsOnceAndDoesNotRevalidate() {
        var jdbc = mock(JdbcTemplate.class);
        var authoring = mock(EventDefinitionRepository.class);
        var versions = new ContentVersions(jdbc, new ObjectMapper(), authoring);
        String sql = "SELECT snapshot::text FROM content_versions WHERE id = ?";
        when(jdbc.queryForObject(sql, String.class, 15L))
                .thenReturn("{\"turningPoints\":[],\"reactions\":[],\"moments\":[]}");
        assertSame(versions.get(15L), versions.get(15L));
        verify(jdbc, times(1)).queryForObject(sql, String.class, 15L);
        verifyNoInteractions(authoring);
    }
}
