package com.example.converter.gateway.application;

import com.example.converter.gateway.domain.ConversionCompleted;
import com.example.converter.gateway.domain.ConversionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class CompleteConversionUseCase {
    private static final Logger log = LoggerFactory.getLogger(CompleteConversionUseCase.class);
    private final ConversionRepository repository;

    public CompleteConversionUseCase(ConversionRepository repository) {
        this.repository = repository;
    }

    public boolean complete(ConversionCompleted event) {
        boolean applied = repository.completeIfPending(event);
        if (!applied) {
            log.warn("Ignoring completion for unknown or non-pending conversion {}", event.id());
        }
        return applied;
    }
}
