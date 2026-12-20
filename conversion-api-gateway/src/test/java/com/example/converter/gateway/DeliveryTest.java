package com.example.converter.gateway;

import com.example.converter.gateway.application.CompleteConversionUseCase;
import com.example.converter.gateway.application.SubmitConversionUseCase;
import com.example.converter.gateway.domain.ConversionCompleted;
import com.example.converter.gateway.domain.ConversionRepository;
import com.example.converter.gateway.domain.ConversionStatus;
import com.example.converter.gateway.domain.ConversionSubmitted;
import com.example.converter.gateway.infrastructure.OutboxRelay;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery;DB_CLOSE_DELAY=-1",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "converter.outbox.enabled=false"
})
class DeliveryTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired SubmitConversionUseCase submitter;
    @Autowired CompleteConversionUseCase consumer;
    @Autowired ConversionRepository repository;

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM outbox");
        jdbc.update("DELETE FROM conversions");
    }

    @Test
    void duplicateCompletionHasOneEffect() {
        var request = submitter.submit("<note/>");
        var event = new ConversionCompleted(request.id(), "{}", Instant.now());
        assertTrue(consumer.complete(event));
        var first = repository.findById(request.id()).orElseThrow();
        assertEquals(ConversionStatus.COMPLETED, first.status());
        assertFalse(consumer.complete(event));
        assertFalse(consumer.complete(new ConversionCompleted(request.id(), "null", Instant.now())));
        assertEquals(first, repository.findById(request.id()).orElseThrow());
    }

    @Test
    void outboxFailureRollsBackRequest() {
        jdbc.execute("ALTER TABLE outbox ADD CONSTRAINT reject_insert CHECK (event_type = 'unused')");
        try {
            assertThrows(DataIntegrityViolationException.class, () -> submitter.submit("<note/>"));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM conversions", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM outbox", Integer.class));
        } finally {
            jdbc.execute("ALTER TABLE outbox DROP CONSTRAINT reject_insert");
        }
    }

    @Test
    void crashAfterPublishReplaysRequestAndOnlyFirstResultWins() throws Exception {
        var request = submitter.submit("<note/>");
        assertEquals(request, repository.findById(request.id()).orElseThrow());
        var deliveries = new ArrayList<ConversionSubmitted>();
        var relay = new OutboxRelay(jdbc, mapper, event -> {
            deliveries.add(event);
            throw new IllegalStateException("Crash after broker accepted the message");
        });
        assertThrows(IllegalStateException.class, relay::poll);
        assertEquals(1, deliveries.size());
        assertNull(jdbc.queryForObject("SELECT published_at FROM outbox", Instant.class));

        var restarted = new OutboxRelay(jdbc, mapper, deliveries::add);
        restarted.poll();
        assertNotNull(jdbc.queryForObject("SELECT published_at FROM outbox", Instant.class));
        restarted.poll();
        assertEquals(2, deliveries.size());
        assertEquals(new ConversionSubmitted(request.id(), "<note/>", request.submittedAt()), deliveries.getFirst());
        assertEquals(deliveries.getFirst(), deliveries.getLast());

        int effects = 0;
        for (var event : deliveries) {
            if (consumer.complete(new ConversionCompleted(event.id(), "{}", Instant.now()))) {
                effects++;
            }
        }
        assertEquals(1, effects);
        assertEquals(ConversionStatus.COMPLETED, repository.findById(request.id()).orElseThrow().status());
    }
}
