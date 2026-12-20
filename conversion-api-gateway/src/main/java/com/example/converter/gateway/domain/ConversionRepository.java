package com.example.converter.gateway.domain;

import java.util.Optional;
import java.util.UUID;

public interface ConversionRepository {
    void saveWithOutbox(ConversionSubmitted event);

    Optional<ConversionRequest> findById(UUID id);

    boolean completeIfPending(ConversionCompleted event);
}
