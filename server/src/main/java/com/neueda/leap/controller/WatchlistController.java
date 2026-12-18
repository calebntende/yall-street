package com.neueda.leap.controller;

import com.neueda.leap.model.User;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.service.WatchlistService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/yall/watchlist")
public class WatchlistController {

    private final WatchlistService watchlists;
    private final UserRepository users;

    public WatchlistController(WatchlistService watchlists, UserRepository users) {
        this.watchlists = watchlists;
        this.users = users;
    }

    @GetMapping
    public List<String> get(Authentication authentication) {
        return watchlists.getSymbols(currentUser(authentication).getId());
    }

    @PostMapping
    public List<String> add(Authentication authentication, @Valid @RequestBody SymbolRequest request) {
        return watchlists.add(currentUser(authentication).getId(), request.symbol());
    }

    @DeleteMapping("/{symbol}")
    public List<String> remove(Authentication authentication, @PathVariable String symbol) {
        return watchlists.remove(currentUser(authentication).getId(), symbol);
    }

    private User currentUser(Authentication authentication) {
        return users.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record SymbolRequest(
            @NotBlank @Pattern(regexp = "(?i)[A-Z.\\-]{1,10}") String symbol) {}
}
