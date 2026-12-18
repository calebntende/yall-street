package com.neueda.leap.controller;

import com.neueda.leap.service.AnalystActivityLogService;
import com.neueda.leap.service.AnalystActivityLogService.ActivityLogResponse;
import com.neueda.leap.service.AnalystAnalyticsService;
import com.neueda.leap.service.AnalystClientSegmentsService;
import com.neueda.leap.service.AnalystClientSegmentsService.ClientSegmentsResponse;
import com.neueda.leap.service.AnalystAnalyticsService.InstrumentClassResponse;
import com.neueda.leap.service.AnalystAnalyticsService.InstrumentActivityResponse;
import com.neueda.leap.service.AnalystAnalyticsService.InstrumentRankingResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/yall/analytics")
public class AnalystAnalyticsController {

    private final AnalystAnalyticsService analyticsService;

    private final AnalystClientSegmentsService segmentsService;

    private final AnalystActivityLogService activityLogService;

    public AnalystAnalyticsController(
            AnalystAnalyticsService analyticsService, AnalystClientSegmentsService segmentsService,
            AnalystActivityLogService activityLogService) {
        this.analyticsService = analyticsService;
        this.segmentsService = segmentsService;
        this.activityLogService = activityLogService;
    }

    @GetMapping("/instrument-activity")
    public InstrumentActivityResponse instrumentActivity(
            @RequestParam(defaultValue = "30") int days) {
        return analyticsService.instrumentActivity(days);
    }

    @GetMapping("/instrument-ranking")
    public InstrumentRankingResponse instrumentRanking(
            @RequestParam(defaultValue = "30") int days) {
        return analyticsService.instrumentRanking(days);
    }

    @GetMapping("/instrument-classes")
    public InstrumentClassResponse instrumentClasses(@RequestParam(defaultValue = "30") int days) {
        return analyticsService.instrumentClasses(days);
    }

    @GetMapping("/client-segments")
    public ClientSegmentsResponse clientSegments(@RequestParam(defaultValue = "30") int days) {
        return segmentsService.clientSegments(days);
    }

    @GetMapping("/activity-log")
    public ActivityLogResponse activityLog(
            @RequestParam(defaultValue = "5") int limit,
            @RequestParam(required = false) Long beforeId) {
        return activityLogService.activityLog(limit, beforeId);
    }
}
