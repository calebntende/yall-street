package com.neueda.leap.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.neueda.leap.model.User;
import com.neueda.leap.model.WatchlistSymbol;
import com.neueda.leap.repository.UserRepository;
import com.neueda.leap.repository.WatchlistSymbolRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WatchlistServiceTest {

    private final WatchlistSymbolRepository watchlists = org.mockito.Mockito.mock(WatchlistSymbolRepository.class);
    private final UserRepository users = org.mockito.Mockito.mock(UserRepository.class);
    private final WatchlistService service = new WatchlistService(watchlists, users);

    @Test
    void addingFifthSymbolRemovesOldestAndPutsNewSymbolFirst() {
        List<WatchlistSymbol> oldestFirst = List.of(
                entry(1L, "GOOGL"), entry(2L, "NVDA"), entry(3L, "AAPL"), entry(4L, "AMZN"));
        List<WatchlistSymbol> newestFirst = List.of(
                entry(5L, "TSLA"), entry(4L, "AMZN"), entry(3L, "AAPL"), entry(2L, "NVDA"));
        when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(org.mockito.Mockito.mock(User.class)));
        when(watchlists.findAllByUserIdOrderById(7L)).thenReturn(oldestFirst);
        when(watchlists.findAllByUserIdOrderByIdDesc(7L)).thenReturn(newestFirst);

        assertEquals(List.of("TSLA", "AMZN", "AAPL", "NVDA"), service.add(7L, "tsla"));

        verify(watchlists).deleteById(1L);
        verify(watchlists).save(any(WatchlistSymbol.class));
    }

    @Test
    void addingExistingSymbolDoesNotDuplicateOrReorderIt() {
        List<WatchlistSymbol> oldestFirst = List.of(entry(1L, "GOOGL"), entry(2L, "NVDA"));
        List<WatchlistSymbol> newestFirst = List.of(entry(2L, "NVDA"), entry(1L, "GOOGL"));
        when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(org.mockito.Mockito.mock(User.class)));
        when(watchlists.findAllByUserIdOrderById(7L)).thenReturn(oldestFirst);
        when(watchlists.findAllByUserIdOrderByIdDesc(7L)).thenReturn(newestFirst);

        assertEquals(List.of("NVDA", "GOOGL"), service.add(7L, "googl"));

        verify(watchlists, never()).save(any(WatchlistSymbol.class));
        verify(watchlists, never()).deleteById(any());
    }

    @Test
    void initializesDefaultsOnlyForAnEmptyWatchlistInDisplayOrder() {
        when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(org.mockito.Mockito.mock(User.class)));
        when(watchlists.findAllByUserIdOrderById(7L)).thenReturn(List.of());

        service.initializeDefaults(7L);

        org.mockito.ArgumentCaptor<WatchlistSymbol> captor =
                org.mockito.ArgumentCaptor.forClass(WatchlistSymbol.class);
        verify(watchlists, org.mockito.Mockito.times(4)).save(captor.capture());
        assertEquals(List.of("AMZN", "AAPL", "NVDA", "GOOGL"),
                captor.getAllValues().stream().map(WatchlistSymbol::getSymbol).toList());
    }

    private static WatchlistSymbol entry(Long id, String symbol) {
        WatchlistSymbol entry = org.mockito.Mockito.mock(WatchlistSymbol.class);
        when(entry.getId()).thenReturn(id);
        when(entry.getSymbol()).thenReturn(symbol);
        return entry;
    }
}
