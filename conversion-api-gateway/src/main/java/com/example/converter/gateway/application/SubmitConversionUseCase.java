package com.example.converter.gateway.application;

import com.example.converter.gateway.domain.ConversionRepository;
import com.example.converter.gateway.domain.ConversionRequest;
import com.example.converter.gateway.domain.ConversionSubmitted;
import com.example.converter.gateway.domain.XmlValidator;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
public class SubmitConversionUseCase {
    private final ConversionRepository repository;
    private final XmlValidator validator;

    public SubmitConversionUseCase(ConversionRepository repository, XmlValidator validator) {
        this.repository = repository;
        this.validator = validator;
    }

    public ConversionRequest submit(String xml) {
        validator.validate(xml);
        var request = ConversionRequest.pending(UUID.randomUUID(), Instant.now());
        repository.saveWithOutbox(new ConversionSubmitted(request.id(), xml, request.submittedAt()));
        return request;
    }
}
