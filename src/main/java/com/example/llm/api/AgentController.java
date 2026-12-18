package com.example.llm.api;

import com.example.llm.agent.AgentResponse;
import com.example.llm.agent.SupportAgent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    public record AgentRequest(@NotBlank String customerId, @NotBlank String message) {}

    private final ObjectProvider<SupportAgent> agent;

    public AgentController(ObjectProvider<SupportAgent> agent) {
        this.agent = agent;
    }

    @PostMapping("/chat")
    public AgentResponse chat(@Valid @RequestBody AgentRequest req) {
        SupportAgent a = agent.getIfAvailable();
        if (a == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "El agente necesita un modelo real: arranca con LLM_MODE=anthropic y ANTHROPIC_API_KEY");
        }
        return a.run(req.customerId(), req.message());
    }
}
