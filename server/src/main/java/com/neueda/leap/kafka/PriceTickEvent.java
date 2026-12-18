package com.neueda.leap.kafka;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

/** A price observation on prices.ticks, keyed by symbol. Ticks are ephemeral and carry no event id. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PriceTickEvent(String symbol, BigDecimal price, String ts) {}
