package com.neueda.leap.controller;

import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.UserRepository;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/yall/portfolio")
public class PortfolioController {

    private final UserRepository userRepository;
    private final PortfolioPositionRepository positionRepository;

    public PortfolioController(
            UserRepository userRepository, PortfolioPositionRepository positionRepository) {
        this.userRepository = userRepository;
        this.positionRepository = positionRepository;
    }

    @GetMapping
    public PortfolioResponse currentPortfolio(Authentication authentication) {
        User user = userRepository.findByUsername(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<PositionResponse> positions = positionRepository.findAllByUserId(user.getId()).stream()
                .map(position -> new PositionResponse(
                        position.getSymbol(), position.getQuantity(), position.getAveragePrice()))
                .toList();
        return new PortfolioResponse(positions);
    }

    public record PortfolioResponse(List<PositionResponse> positions) {}
    public record PositionResponse(String symbol, BigDecimal quantity, BigDecimal averagePrice) {}
}