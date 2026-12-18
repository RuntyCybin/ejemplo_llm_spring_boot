package com.example.llm.api;

import com.example.llm.pipeline.TicketRequest;
import com.example.llm.pipeline.TicketTriagePipeline;
import com.example.llm.pipeline.TriageResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tickets")
public class TriageController {

    private final TicketTriagePipeline pipeline;

    public TriageController(TicketTriagePipeline pipeline) {
        this.pipeline = pipeline;
    }

    @PostMapping("/triage")
    public TriageResult triage(@Valid @RequestBody TicketRequest request) {
        return pipeline.run(request);
    }
}
