package com.neueda.leap.insights.rules;

import com.neueda.leap.insights.InsightProperties;
import com.neueda.leap.insights.PortfolioAnalytics;
import com.neueda.leap.insights.PortfolioSnapshot;

/** Inputs shared by every rule in one evaluation. */
public record InsightContext(PortfolioSnapshot snapshot, PortfolioAnalytics analytics, InsightProperties props) {}
