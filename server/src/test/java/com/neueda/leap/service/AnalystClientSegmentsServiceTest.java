package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.neueda.leap.repository.ClientActivityProjectionRepository;
import com.neueda.leap.repository.ClientActivityProjectionRepository.AccountSnapshot;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class AnalystClientSegmentsServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 12, 0);

    private final ClientActivityProjectionRepository repository = mock(ClientActivityProjectionRepository.class);
    private final AnalystClientSegmentsService service =
            new AnalystClientSegmentsService(repository, List.of(10_000L, 50_000L, 100_000L));

    @Test
    void bucketsAccountSizeEngagementAndTradingActivity() {
        when(repository.findAccountSnapshots(any(), any(), any())).thenReturn(List.of(
                new AccountSnapshot(1, NOW.minusDays(1), new BigDecimal("100000"), 12),
                new AccountSnapshot(2, NOW.minusDays(40), new BigDecimal("20000"), 2),
                new AccountSnapshot(3, null, null, 0),
                new AccountSnapshot(4, NOW.minusDays(30), new BigDecimal("9999.99"), 5)));
        when(repository.findDailyBetween(any(), any())).thenReturn(List.of());

        var response = service.clientSegments(30, NOW);

        assertEquals(4, response.totalAccounts());
        assertEquals(3, response.activeTraders());
        assertEquals(19, response.totalOrders());
        assertEquals(6.3, response.averageOrdersPerTrader());
        assertEquals(1, response.accountSize().unavailable());
        assertEquals(List.of("Under $10K", "$10K–$50K", "$50K–$100K", "$100K+"),
                response.accountSize().bands().stream().map(s -> s.label()).toList());
        assertEquals(List.of(1L, 1L, 0L, 1L),
                response.accountSize().bands().stream().map(s -> s.count()).toList());
        assertEquals(List.of(2L, 1L, 1L),
                response.engagement().stream().map(s -> s.count()).toList());
        assertEquals(List.of(1L, 1L, 1L, 1L),
                response.tradingActivity().stream().map(s -> s.count()).toList());
    }

    @Test
    void rejectsUnsupportedRanges() {
        assertThrows(ResponseStatusException.class, () -> service.clientSegments(3, NOW));
    }
}
