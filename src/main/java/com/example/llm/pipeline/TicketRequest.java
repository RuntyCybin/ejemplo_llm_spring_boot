package com.example.llm.pipeline;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TicketRequest(
        @NotBlank String customerId,
        @NotBlank @Size(max = 200) String subject,
        @NotBlank @Size(max = 20_000) String body) {}
