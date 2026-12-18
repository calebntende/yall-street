package com.neueda.leap.controller;

import com.neueda.leap.service.MarketIndicesService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/market")
public class MarketIndicesController {

    private final MarketIndicesService indices;

    public MarketIndicesController(MarketIndicesService indices) {
        this.indices = indices;
    }

    @GetMapping("/indices")
    public MarketIndicesService.Snapshot indices() {
        return indices.snapshot();
    }
}
