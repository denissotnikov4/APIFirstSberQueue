package com.example.converter.gateway.infrastructure;

import com.example.converter.gateway.domain.ConversionQueuePublisher;
import com.example.converter.gateway.domain.ConversionSubmitted;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class OutboxRelay {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ConversionQueuePublisher publisher;

    public OutboxRelay(JdbcTemplate jdbc, ObjectMapper mapper, ConversionQueuePublisher publisher) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${converter.outbox.delay-ms:500}")
    public void poll() throws JsonProcessingException {
        var entries = jdbc.query("""
                SELECT id, payload FROM outbox
                WHERE published_at IS NULL AND event_type = 'ConversionSubmitted'
                ORDER BY created_at, id LIMIT 16
                """, (rs, row) -> new Entry(rs.getObject("id", UUID.class), rs.getString("payload")));
        for (var entry : entries) {
            publisher.publish(mapper.readValue(entry.payload(), ConversionSubmitted.class));
            jdbc.update("UPDATE outbox SET published_at = CURRENT_TIMESTAMP WHERE id = ? AND published_at IS NULL",
                    entry.id());
        }
    }

    private record Entry(UUID id, String payload) {}
}
