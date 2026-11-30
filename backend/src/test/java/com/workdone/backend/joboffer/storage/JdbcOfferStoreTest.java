package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Types;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class JdbcOfferStoreTest {

    @Test
    void stagesUnscoredPriorityAsSqlNullThroughJdbcTemplate() throws Exception {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeUpdate()).thenReturn(1, 0);
        var store = new JdbcOfferStore(new JdbcTemplate(source), new ObjectMapper());
        var staged = JobOfferRecord.builder().sourceUrl("https://fixture.test/job")
                .fingerprint("fixture").status(OfferStatus.NEW).matchingScore(55.0).build();

        assertThat(store.upsert(staged)).isTrue();
        verify(statement).setObject(6, 55.0, Types.DOUBLE);
        verify(statement).setObject(7, null, Types.DOUBLE);
        assertThat(store.upsert(staged)).isFalse();
    }
}
