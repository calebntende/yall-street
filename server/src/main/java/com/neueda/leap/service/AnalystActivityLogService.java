package com.neueda.leap.service;

import com.neueda.leap.repository.ActivityLogRepository;
import com.neueda.leap.repository.ActivityLogRepository.LogRow;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Chronological list of every order outcome (executed, pending, rejected, cancelled) for analysts. */
@Service
public class AnalystActivityLogService {

    static final int MAX_LIMIT = 100;

    private final ActivityLogRepository repository;

    public AnalystActivityLogService(ActivityLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public ActivityLogResponse activityLog(int limit, Long beforeId) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Limit must be between 1 and " + MAX_LIMIT + ".");
        }
        List<LogRow> rows = repository.findNewest(beforeId, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<LogRow> page = hasMore ? rows.subList(0, limit) : rows;
        Long nextBeforeId = hasMore ? page.get(page.size() - 1).id() : null;
        return new ActivityLogResponse(page, nextBeforeId);
    }

    public record ActivityLogResponse(List<LogRow> entries, Long nextBeforeId) {}
}
