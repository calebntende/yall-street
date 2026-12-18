package com.neueda.leap.controller;

import com.neueda.leap.service.AdminMetricsPublisher;
import com.neueda.leap.service.AdminService;
import com.neueda.leap.service.OrderService;
import com.neueda.leap.exception.ApiErrorResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/yall/admin")
public class AdminController {

    private final AdminService adminService;
    private final HomeController homeController;
    private final AdminMetricsPublisher metricsPublisher;

    public AdminController(AdminService adminService, HomeController homeController,
            AdminMetricsPublisher metricsPublisher) {
        this.metricsPublisher = metricsPublisher;
        this.adminService = adminService;
        this.homeController = homeController;
    }

    @GetMapping("/clients")
    public ResponseEntity<?> searchClients(
            @RequestParam(defaultValue = "") @Size(max = 50) String query) {
        return ResponseEntity.ok(adminService.searchClients(query));
    }

    @GetMapping("/metrics")
    public ResponseEntity<AdminService.DashboardMetrics> dashboardMetrics() {
        return ResponseEntity.ok(adminService.getDashboardMetrics());
    }

    @GetMapping("/metrics/snapshot")
    public ResponseEntity<AdminMetricsPublisher.Snapshot> metricsSnapshot() {
        return ResponseEntity.ok(metricsPublisher.current());
    }

    @GetMapping("/alerts")
    public ResponseEntity<List<AdminService.AdminAlert>> alerts() {
        return ResponseEntity.ok(adminService.getAlerts());
    }

    @GetMapping("/trades")
    public ResponseEntity<List<AdminService.AdminTrade>> recentTrades() {
        return ResponseEntity.ok(adminService.getRecentTrades());
    }

    @GetMapping("/volume")
    public ResponseEntity<List<AdminService.VolumePoint>> volumeHistory(
            @RequestParam(defaultValue = "1D") String range) {
        return ResponseEntity.ok(adminService.getVolumeHistory(range));
    }

    @GetMapping("/clients/{username}/home")
    public HomeController.HomeResponse clientHome(
            @PathVariable String username,
            @RequestParam(defaultValue = "true") boolean includeChartHistory,
            @RequestParam(defaultValue = "5") @Positive @Max(1000) int positionLimit) {
        return homeController.homeFor(adminService.requireClient(username), includeChartHistory, positionLimit);
    }

    @GetMapping("/clients/{username}/chart-history")
    public HomeController.ChartHistoryResponse clientChartHistory(
            @PathVariable String username,
            @RequestParam(defaultValue = "1D") String range) {
        return homeController.chartHistoryFor(adminService.requireClient(username), range);
    }

    @GetMapping("/clients/{username}/account")
    public AdminService.ClientAccount clientAccount(@PathVariable String username) {
        return adminService.getClientAccount(username);
    }

    @GetMapping("/clients/{username}/profile")
    public AdminService.ClientProfile clientProfile(@PathVariable String username) {
        return adminService.getClientProfile(username);
    }

    @PutMapping("/clients/{username}/account/status")
    public AdminService.ClientAccount setClientAccountStatus(
            @PathVariable String username,
            @RequestBody AccountStatusRequest request) {
        return adminService.setClientAccountDisabled(username, request.disabled());
    }

    public record AccountStatusRequest(boolean disabled) {}

    @GetMapping("/clients/{username}/orders/history")
    public ResponseEntity<?> clientOrderHistory(
            @PathVariable String username,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String side,
            @RequestParam(required = false) String instrumentType) {
        if (page < 0) {
            return ResponseEntity.badRequest().body(ApiErrorResponse.of(
                    "INVALID_PAGINATION", "Page must be non-negative."));
        }
        OrderService.OrderPage result = adminService.getClientOrders(username, page, symbol,
                blankToNull(side), blankToNull(instrumentType));
        return ResponseEntity.ok(result);
    }

    @GetMapping("/orders/open-limit")
    public ResponseEntity<List<AdminService.AdminLimitOrder>> openLimitOrders() {
        return ResponseEntity.ok(adminService.getOpenLimitOrders());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() || "ALL".equalsIgnoreCase(value) ? null : value.trim();
    }

    @GetMapping("/orders/{orderId}")
    public ResponseEntity<AdminService.OrderLookupResult> findClientOrder(
            @PathVariable @Positive Long orderId) {
        return ResponseEntity.ok(adminService.findClientOrder(orderId));
    }
}
