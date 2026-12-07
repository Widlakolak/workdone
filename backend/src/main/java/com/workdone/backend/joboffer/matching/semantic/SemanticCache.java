package com.workdone.backend.joboffer.matching.semantic;

import javax.sql.DataSource;
import java.util.Arrays;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SemanticCache {
    public static final int MAX_ENTRIES = 10_000;
    private final JdbcTemplate jdbc;

    public SemanticCache(DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(1);
    }

    public Optional<Embedding> get(EmbeddingIdentity identity, String hash, Embedding.Purpose purpose) {
        return jdbc.query("""
                SELECT embedding::text, token_count, truncated FROM semantic_embedding_cache
                WHERE representation_id=? AND input_sha256=? AND purpose=?
                """, (row, index) -> {
            String value = row.getString(1);
            String[] parts = value.substring(1, value.length() - 1).split(",");
            float[] vector = new float[parts.length];
            for (int i = 0; i < vector.length; i++) vector[i] = Float.parseFloat(parts[i]);
            return new Embedding(identity, purpose, row.getInt(2), row.getBoolean(3), vector);
        }, identity.key(), hash, purpose.name()).stream().findFirst();
    }

    @Transactional(timeout = 2)
    public void put(String hash, Embedding result) {
        // Blokada transakcyjna szereguje zapis i usuwanie między instancjami backendu.
        jdbc.query("SELECT pg_advisory_xact_lock(384, 18)", row -> {});
        int inserted = jdbc.update("""
                INSERT INTO semantic_embedding_cache (representation_id, input_sha256, purpose, embedding, token_count, truncated)
                VALUES (?,?,?,?::vector,?,?) ON CONFLICT DO NOTHING
                """, result.identity().key(), hash, result.purpose().name(), Arrays.toString(result.vector()),
                result.tokenCount(), result.truncated());
        if (inserted == 0) return;
        jdbc.update("""
                DELETE FROM semantic_embedding_cache WHERE (representation_id, input_sha256, purpose) IN (
                  SELECT representation_id, input_sha256, purpose FROM semantic_embedding_cache
                  ORDER BY created_at, representation_id, input_sha256, purpose LIMIT 1
                ) AND (SELECT count(*) FROM semantic_embedding_cache) > ?
                """, MAX_ENTRIES);
    }

    public int count() {
        return jdbc.queryForObject("SELECT count(*) FROM semantic_embedding_cache", Integer.class);
    }
}
