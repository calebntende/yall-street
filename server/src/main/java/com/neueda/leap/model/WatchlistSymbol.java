package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "watchlist_symbols")
public class WatchlistSymbol {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 10)
    private String symbol;

    protected WatchlistSymbol() {}

    public WatchlistSymbol(Long userId, String symbol) {
        this.userId = userId;
        this.symbol = symbol;
    }

    public Long getId() { return id; }
    public String getSymbol() { return symbol; }
}