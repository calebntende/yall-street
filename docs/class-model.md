# Trading platform data model

The current relational model supports registration, the authenticated user's account
summary, portfolio, watchlist, order history, and executed-trade history. The Flyway migration in
`server/src/main/resources/db/migration/` is the authoritative database schema.

```mermaid
classDiagram
    direction LR

    class User {
        +Long id
        +String username
        +String email
        +String passwordHash
        +Role role
        +LocalDateTime createdAt
        +LocalDateTime lastLoginAt
    }

    class Account {
        +Long userId
        +BigDecimal cashBalance
        +LocalDateTime updatedAt
    }

    class PortfolioPosition {
        +Long id
        +String symbol
        +BigDecimal quantity
        +BigDecimal averagePrice
    }

    class WatchlistSymbol {
        +Long id
        +String symbol
    }

    class MarketQuote {
        +String symbol
        +BigDecimal currentPrice
        +BigDecimal dailyChangePercent
        +LocalDateTime priceAsOf
        +String source
    }

    class TradeHistory {
        +Long id
        +String side
        +String symbol
        +BigDecimal quantity
        +BigDecimal unitPrice
        +BigDecimal totalValue
        +LocalDateTime executedAt
    }

    class OrderHistory {
        +Long id
        +String side
        +String symbol
        +BigDecimal quantity
        +String status
        +BigDecimal unitPrice
        +BigDecimal totalValue
        +LocalDateTime submittedAt
        +LocalDateTime executedAt
    }

    class AccountValueHistory {
        +Long id
        +BigDecimal cashBalance
        +BigDecimal equityValue
        +BigDecimal totalAccountValue
        +LocalDateTime recordedAt
    }

    User "1" --> "1" Account : owns
    User "1" --> "0..*" PortfolioPosition : holds
    User "1" --> "0..*" WatchlistSymbol : selects
    User "1" --> "0..*" TradeHistory : executes
    User "1" --> "0..*" OrderHistory : places
    User "1" --> "0..*" AccountValueHistory : snapshots
    PortfolioPosition "0..*" --> "0..1" MarketQuote : valued by
    WatchlistSymbol "0..*" --> "0..1" MarketQuote : displays
```

Registration creates a `User` with the `CLIENT` role and a zero-balance `Account`.
Staff roles are assigned outside public registration. Quantities and monetary values use
decimal precision rather than floating-point storage.

`OrderHistory` records order outcomes and lifecycle statuses, including pending, rejected,
cancelled, and executed orders. `TradeHistory` records completed executions only. Analytics
about completed trading should therefore use `TradeHistory`, not count all `OrderHistory`
records.
