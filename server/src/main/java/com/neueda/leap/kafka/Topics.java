package com.neueda.leap.kafka;

/** Topic and consumer-group names; kept constant so they can be used in annotations. */
public final class Topics {

    public static final String ORDERS_PLACED = "orders.placed";
    public static final String ORDERS_FILLED = "orders.filled";
    public static final String ORDERS_REJECTED = "orders.rejected";
    public static final String ORDERS_CANCELLED = "orders.cancelled";
    public static final String TRADES_EXECUTED = "trades.executed";
    public static final String PRICES_TICKS = "prices.ticks";
    public static final String ALERTS_TRIGGERED = "alerts.triggered";

    public static final String GROUP_NOTIFICATIONS = "leap-notifications";
    public static final String GROUP_TRADE_NOTIFICATIONS = "leap-trade-notifications";
    public static final String GROUP_ADMIN_TRADING = "leap-admin-trading";
    public static final String GROUP_AUDIT = "leap-audit";
    public static final String GROUP_SNAPSHOTS = "leap-snapshots";
    public static final String GROUP_ALERTS = "leap-alerts";
    public static final String GROUP_ALERT_NOTIFICATIONS = "leap-alert-notifications";
    public static final String GROUP_PORTFOLIO = "yall-street-portfolio-consumer";
    public static final String GROUP_INSIGHTS = "yall-street-insights-consumer";
    public static final String GROUP_INSIGHT_REFRESH = "leap-insight-refresh";

    public static final String DLT_SUFFIX = ".dlt";

    private Topics() {}
}
