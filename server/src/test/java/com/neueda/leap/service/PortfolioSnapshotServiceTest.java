package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.AccountBalance;
import com.neueda.leap.model.MarketQuote;
import com.neueda.leap.model.PortfolioPosition;
import com.neueda.leap.model.PortfolioSnapshot;
import com.neueda.leap.model.PortfolioSnapshotPosition;
import com.neueda.leap.repository.AccountBalanceRepository;
import com.neueda.leap.repository.MarketQuoteRepository;
import com.neueda.leap.repository.PortfolioPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotPositionRepository;
import com.neueda.leap.repository.PortfolioSnapshotRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PortfolioSnapshotServiceTest {

    private final AccountBalanceRepository balances = mock(AccountBalanceRepository.class);
    private final PortfolioPositionRepository positions = mock(PortfolioPositionRepository.class);
    private final MarketQuoteRepository quotes = mock(MarketQuoteRepository.class);
    private final PortfolioSnapshotRepository snapshots = mock(PortfolioSnapshotRepository.class);
    private final PortfolioSnapshotPositionRepository snapshotPositions = mock(PortfolioSnapshotPositionRepository.class);
    private final PortfolioSnapshotService service = new PortfolioSnapshotService(
            balances, positions, quotes, snapshots, snapshotPositions);

    @Test
    void recordsCashAndPricedPositionsAtTheTradeTime() {
        when(balances.findById(42L)).thenReturn(Optional.of(new AccountBalance(42L, new BigDecimal("500"))));
        when(positions.findAllByUserId(42L))
                .thenReturn(List.of(new PortfolioPosition(42L, "AAPL", new BigDecimal("2"), new BigDecimal("100"))));
        MarketQuote quote = mock(MarketQuote.class);
        when(quote.getSymbol()).thenReturn("AAPL");
        when(quote.getCurrentPrice()).thenReturn(new BigDecimal("120"));
        when(quotes.findAllBySymbolIn(List.of("AAPL"))).thenReturn(List.of(quote));
        PortfolioSnapshot saved = mock(PortfolioSnapshot.class);
        when(saved.getId()).thenReturn(77L);
        when(snapshots.save(any(PortfolioSnapshot.class))).thenReturn(saved);

        service.record(42L, 19L, LocalDateTime.parse("2026-01-05T10:00:00"));

        ArgumentCaptor<PortfolioSnapshot> header = ArgumentCaptor.forClass(PortfolioSnapshot.class);
        verify(snapshots).save(header.capture());
        assertEquals(new BigDecimal("500"), header.getValue().getCashBalance());
        assertEquals(new BigDecimal("240.0000"), header.getValue().getEquityValue());
        assertEquals(new BigDecimal("740.0000"), header.getValue().getTotalAccountValue());
        verify(snapshotPositions).saveAll(argThat(rows -> {
            var iterator = rows.iterator();
            if (!iterator.hasNext()) return false;
            PortfolioSnapshotPosition row = iterator.next();
            return !iterator.hasNext()
                    && row.getSnapshotId().equals(77L)
                    && row.getMarketValue().equals(new BigDecimal("240.0000"));
        }));
    }

    @Test
    void skipsSnapshotWhenAnyHeldPositionCannotBePriced() {
        when(positions.findAllByUserId(42L))
                .thenReturn(List.of(new PortfolioPosition(42L, "AAPL", BigDecimal.ONE, BigDecimal.TEN)));
        when(quotes.findAllBySymbolIn(List.of("AAPL"))).thenReturn(List.of());

        service.record(42L, 19L, LocalDateTime.parse("2026-01-05T10:00:00"));

        verify(snapshots, never()).save(any(PortfolioSnapshot.class));
        verify(snapshotPositions, never()).saveAll(any());
    }
}
