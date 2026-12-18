package com.neueda.leap.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "companies")
public class Company {

    @Id
    private String symbol;

    private String name;

    private String exchange;

    @Column(name = "asset_type")
    private String type;

    protected Company() {}

    public Company(String symbol, String name, String exchange) {
        this(symbol, name, exchange, null);
    }

    public Company(String symbol, String name, String exchange, String type) {
        this.symbol = symbol;
        this.name = name;
        this.exchange = exchange;
        this.type = type;
    }

    public String getSymbol() { return symbol; }
    public String getName() { return name; }
    public String getExchange() { return exchange; }
    public String getType() { return type; }
}
