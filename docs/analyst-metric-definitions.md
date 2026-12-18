# Analyst metric definitions

**Status:** Proposed v1 for product/PM review. These definitions are the implementation
contract for the Analyst dashboard; they are not represented as stakeholder-approved until
the open decisions below are confirmed.

## Business alignment

These metrics support Priya's monthly executive reporting persona in Business Requirements
Specification Leap-BRS-2026-014. BR-16 (Must) calls for analysis by instrument, period, and
client segment without competing with live trading. BR-17 (Should) calls for a small set of
business insights, including trading volumes, active instruments, and client activity trends.

## Shared rules

- **Reporting population:** Instrument activity counts completed orders from every account,
  whatever its role (clients, trading operations, and any newly registered user). Client-segment
  measures cover every user who has an `accounts` row, whatever their role, so the two views
  agree. Staff without an account (admin, analyst) are not counted.
- **Reporting window:** Use a start-inclusive, end-exclusive interval. Daily activity is grouped
  by execution date in the proposed business reporting zone, `America/New_York`, matching the
  market-hours service. The reporting zone needs PM confirmation for multi-market reporting.
- **Completed activity source:** `trade_history` is the source for completed executions. One row
  represents one executed order in the current order flow. Pending, rejected, and cancelled
  `order_history` rows are not trades and must not contribute to execution counts or turnover.
- **Missing classifications or snapshots:** Keep an explicit `Unclassified` or `Unavailable`
  bucket. Do not silently drop records or treat missing values as zero.

## Proposed metrics

The first implemented dashboard slice offers 1D, 1W, 1M, 6M, 1Y and 5Y ranges (1M by default).
It shows the five most-traded instruments as ranked bars, a trend line per instrument, and an
expandable ranking of every instrument compared with the previous equal-length period. Counts
cover completed orders from all accounts.

### Instrument activity over time

- **Primary activity measure:** Count `trade_history` rows by symbol and daily execution date.
  Buy and sell executions each count as one executed order.
- **Value measure:** Sum `trade_history.total_value` by symbol and date, labelled as executed
  trade value. Do not label this monetary sum as comparable turnover across instruments until
  each amount's currency is known and normalized.
- **Display:** Show executed-order count as the default time series. Trade value may be shown
  separately when its currency is identified.

### Most-traded instrument classes

- **Class source:** `companies.asset_type`, normalised for casing (`ETF`, `Equity`). Null,
  blank or unknown values belong in `Unclassified`. Each class shows its instrument count, its top
  instrument, buy/sell split, share, and the count for the previous equal-length period.
- **Primary ranking:** Rank classes by count of executed orders in the selected window, descending.
  Break ties by class name. This measures trading frequency and avoids adding quantities with
  unlike units.
- **Value comparison:** Show executed trade value only within a known currency. Do not sum values
  across currencies or present a cross-class monetary ranking until currency conversion is
  explicitly supported.

### Client segments

- **Account size:** Use the latest `account_value_history.total_account_value` snapshot at or
  before the report cutoff. This represents cash plus market-valued holdings at the snapshot,
  not cash balance or account inception value. If no eligible snapshot exists, classify the size
  as `Unavailable`.
- **Current platform engagement status (proposed):** `Active` means `last_login_at` falls within
  the 30 calendar days before report generation; `Inactive` means an earlier login; `Never logged
  in` means no recorded successful login. This is a current engagement measure, not a persisted
  account status or a historical period metric.
- **Trading activity:** For each client, count their executed `trade_history` rows in the selected
  report window. Report executed trade value separately and only by known currency.
- **Account-size bands (proposed):** Defaults of under $10K, $10K–$50K, $50K–$100K and $100K+
  come from `app.analytics.account-size-bands` and are labelled as proposed in the API and UI.
  Accounts count once; no monetary amounts are summed. Accounts without a snapshot are reported
  as an unavailable count, not placed in a band.
- **Trading-activity buckets:** No orders, 1–2, 3–9 and 10+ completed orders in the window.
  Active traders are accounts with at least one order; orders per active trader is the mean.
- **Privacy:** Segment results are aggregates only; individual clients are never listed.
- **Client trend:** Daily completed orders and the number of accounts that traded that day.
  Distinct-trader counts are daily only and are not summed across days.

## Data limitations and follow-up

- `trade_history.executed_at`, account snapshot timestamps, and user timestamps are stored as
  timezone-free `TIMESTAMP` values and represented by `LocalDateTime`. The order service uses
  `LocalDateTime.now()` for execution time. Before time-based results are treated as reliable,
  the implementation must establish and consistently apply a timezone (or migrate to an
  unambiguous instant representation); the current schema cannot prove that historical values
  are in the proposed reporting zone.
- `trade_history.total_value` has no currency column, and the persisted company model has no
  currency field. Multi-currency values cannot be safely combined or ranked as monetary volume.
- Current seeded company metadata covers equities and ETFs, with asset type assigned to a known
  set of symbols. The business specification also names FX and crypto; the dashboard must not
  imply those classes are covered until instruments and their classifications are supported.
- The schema has `last_login_at` but no account lifecycle status. The proposed login-recency
  measure must not be presented as a formal active/inactive account flag.
- `last_login_at` stores only the latest successful login, not login events. It supports a current
  engagement snapshot but cannot reconstruct login activity at a past report cutoff. Historical
  client trends should use executed trades unless login-event history is added.
- `account_value_history` may not contain a snapshot for every client at every cutoff. Missing
  snapshots stay unavailable; they must not be replaced with current values in historical
  reports.
- Reporting implementation must meet BR-16's isolation requirement. These definitions do not
  authorize expensive analytical scans on the live order path.
- The instrument-activity API reads a daily projection maintained in bounded background batches;
  it does not aggregate raw trade history on dashboard requests. A second daily projection
  (`analyst_daily_client_activity`) holds per-account counts and is written by the same job in the
  same transaction; account and engagement reads touch only small account tables. The projection currently shares
  the operational PostgreSQL instance, so physical capacity isolation via a read replica or
  separate reporting store remains a deployment-level follow-up for larger workloads.
- New order timestamps are now written using the market reporting zone before storage. Existing
  timezone-free rows remain ambiguous and are grouped by their stored calendar date; historical
  dates cannot be normalized reliably without knowing the timezone used when they were written.

## Decisions requiring business confirmation

1. Approve or change the 30-day login-recency threshold for current platform engagement.
2. Approve account-size band thresholds and the account currency/basis for those bands.
3. Confirm executed-order count as the primary class ranking, or require normalized monetary
   turnover as the primary ranking.
4. Confirm `America/New_York` as the reporting calendar for the supported markets.
5. Confirm the initial dashboard scope is limited to the currently classified equities and ETFs,
   with FX and crypto called out as unsupported pending later work.
