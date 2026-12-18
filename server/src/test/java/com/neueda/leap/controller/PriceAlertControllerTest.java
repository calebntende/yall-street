package com.neueda.leap.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PriceAlert;
import com.neueda.leap.model.User;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PriceAlertRepository;
import com.neueda.leap.repository.UserRepository;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

class PriceAlertControllerTest {

    private final PriceAlertRepository alerts = mock(PriceAlertRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final MarketQuoteRepository quotes = mock(MarketQuoteRepository.class);
    private final PriceAlertController controller = new PriceAlertController(alerts, users, quotes);
    private final Authentication auth = mock(Authentication.class);

    @BeforeEach
    void setUp() {
        User user = mock(User.class);
        when(user.getId()).thenReturn(42L);
        when(auth.getName()).thenReturn("alice");
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        MarketQuote quote = mock(MarketQuote.class);
        when(quote.getCurrentPrice()).thenReturn(new BigDecimal("100.0000"));
        when(quotes.findById("AAPL")).thenReturn(Optional.of(quote));
        when(alerts.save(any(PriceAlert.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void createsAnAlertForAPriceTheMarketHasNotReached() {
        PriceAlertController.AlertResponse response = controller.create(
                new PriceAlertController.CreateAlert("aapl", "ABOVE", new BigDecimal("105")), auth);

        assertEquals("AAPL", response.symbol());
        assertEquals("ACTIVE", response.status());
    }

    @Test
    void rejectsTargetsTheMarketHasAlreadyReached() {
        ResponseStatusException above = assertThrows(ResponseStatusException.class, () -> controller.create(
                new PriceAlertController.CreateAlert("AAPL", "ABOVE", new BigDecimal("99")), auth));
        ResponseStatusException below = assertThrows(ResponseStatusException.class, () -> controller.create(
                new PriceAlertController.CreateAlert("AAPL", "BELOW", new BigDecimal("101")), auth));

        assertEquals(HttpStatus.BAD_REQUEST, above.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, below.getStatusCode());
        verify(alerts, never()).save(any());
    }

    @Test
    void capsActiveAlertsPerUser() {
        when(alerts.countByUserIdAndStatus(42L, "ACTIVE")).thenReturn((long) PriceAlertController.MAX_ACTIVE_PER_USER);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> controller.create(
                new PriceAlertController.CreateAlert("AAPL", "ABOVE", new BigDecimal("105")), auth));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void unknownSymbolIsNotFound() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> controller.create(
                new PriceAlertController.CreateAlert("NOPE", "ABOVE", new BigDecimal("105")), auth));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void cancellingSomeoneElsesOrFinishedAlertIsNotFound() {
        when(alerts.cancel(7L, 42L)).thenReturn(0);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> controller.cancel(7L, auth));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }
}
