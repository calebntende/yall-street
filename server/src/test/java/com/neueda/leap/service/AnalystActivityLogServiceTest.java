package com.neueda.leap.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.neueda.leap.repository.ActivityLogRepository;
import com.neueda.leap.repository.ActivityLogRepository.LogRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class AnalystActivityLogServiceTest {

    private final ActivityLogRepository repository = mock(ActivityLogRepository.class);
    private final AnalystActivityLogService service = new AnalystActivityLogService(repository);

    private static LogRow row(long id) {
        return new LogRow(id, "bob", "BUY", "XOM", BigDecimal.ONE, "EXECUTED", "MARKET", null,
                BigDecimal.TEN, BigDecimal.TEN, false, null, LocalDateTime.of(2026, 12, 8, 10, 0));
    }

    @Test
    void returnsCursorWhenMoreRowsExist() {
        when(repository.findNewest(null, 3)).thenReturn(List.of(row(9), row(8), row(7)));

        var response = service.activityLog(2, null);

        assertThat(response.entries()).extracting(LogRow::id).containsExactly(9L, 8L);
        assertThat(response.nextBeforeId()).isEqualTo(8L);
    }

    @Test
    void lastPageHasNoCursor() {
        when(repository.findNewest(8L, 3)).thenReturn(List.of(row(7)));

        assertThat(service.activityLog(2, 8L).nextBeforeId()).isNull();
    }

    @Test
    void rejectsOutOfRangeLimit() {
        assertThatThrownBy(() -> service.activityLog(101, null)).isInstanceOf(ResponseStatusException.class);
    }
}
