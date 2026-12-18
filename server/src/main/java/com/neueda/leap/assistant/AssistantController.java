package com.neueda.leap.assistant;

import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Y'all Street Insights: a rule-based, read-only financial assistant (no generative AI, no external calls). */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {

    public record QueryRequest(@NotBlank @Size(max = 300) String message) {}

    private final UserRepository users;
    private final QueryDispatcher dispatcher;

    public AssistantController(UserRepository users, QueryDispatcher dispatcher) {
        this.users = users;
        this.dispatcher = dispatcher;
    }

    @PostMapping("/query")
    public QueryDispatcher.Reply query(@Valid @RequestBody QueryRequest request, Authentication authentication) {
        User user = users.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return dispatcher.query(request.message(), user);
    }
}
