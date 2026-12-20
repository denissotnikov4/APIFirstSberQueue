package com.example.converter.gateway.infrastructure;

import com.example.converter.gateway.domain.ConversionCompleted;
import com.example.converter.gateway.domain.ConversionRepository;
import com.example.converter.gateway.domain.ConversionRequest;
import com.example.converter.gateway.domain.ConversionStatus;
import com.example.converter.gateway.domain.ConversionSubmitted;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcConversionRepository implements ConversionRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcConversionRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    @Transactional
    public void saveWithOutbox(ConversionSubmitted event) {
        jdbc.update("INSERT INTO conversions (id, status, submitted_at) VALUES (?, 'PENDING', ?)",
                event.id(), event.submittedAt());
        try {
            jdbc.update("INSERT INTO outbox (id, event_type, payload) VALUES (?, 'ConversionSubmitted', ?)",
                    UUID.randomUUID(), mapper.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize conversion " + event.id(), e);
        }
    }

    @Override
    public Optional<ConversionRequest> findById(UUID id) {
        return jdbc.query("SELECT * FROM conversions WHERE id = ?", (rs, row) ->
                new ConversionRequest(id, ConversionStatus.valueOf(rs.getString("status")),
                        rs.getObject("submitted_at", Instant.class),
                        rs.getObject("completed_at", Instant.class), rs.getString("json_result")), id)
                .stream().findFirst();
    }

    @Override
    public boolean completeIfPending(ConversionCompleted event) {
        return jdbc.update("""
                UPDATE conversions SET status = 'COMPLETED', json_result = ?, completed_at = ?
                WHERE id = ? AND status = 'PENDING'
                """, event.jsonResult(), event.completedAt(), event.id()) == 1;
    }
}
