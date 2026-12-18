# Y’all Street price highlighting and odometer animation audit

**Audit date:** 2026-12-08

**Scope:** client-facing Angular screens and the market-data paths feeding them. This document records the pre-implementation audit; production behavior was unchanged at that point. The implementation follow-up below supersedes recommendations addressed by subsequent changes.

## Executive summary

There are two reusable client mechanisms, not separate per-screen animation implementations:

- [`PriceFlashDirective`](../client/app/src/app/dashboards/price-flash.directive.ts#L13) compares successive finite numeric inputs and applies `flash-up` or `flash-down`.
- [`RollingPrice`](../client/app/src/app/stocks/rolling-price.ts#L18) formats a value and animates changed digit glyphs. It is a standalone OnPush component with its own throttle and timer.

They are composed together in some quote views, used separately in others, and absent from several financial values. In particular, Account Overview total value and cash roll but do not flash; its holding rows roll but do not flash; the portfolio summary does neither. Search suggestions contain no prices, and this client has no separate trending-stocks component.

The strongest correctness risk is source arbitration: live ticks and REST snapshots can update the same displayed quote without comparing their timestamps. A delayed snapshot can therefore overwrite a newer tick and cause the flash/roll to follow that stale value. Reconnects also reset tick sequence guards but do not reset visual comparison baselines, so the first post-reconnect value is rendered as an ordinary movement. These are client rendering/data-order concerns; the backend already suppresses duplicate unchanged price values and rate-limits STOMP publication.

## 1. Current implementation and relevant surfaces

### Flash behavior

`PriceFlashDirective` ignores its first finite value, ignores equality, and compares each later finite value with the last finite value. `null`, `NaN`, and infinities reset the comparison baseline. A changed value clears the prior flash, forces layout with `offsetWidth`, and adds exactly one direction class. `animationend` removes the class; a 1.2-second timer is the fallback and both the listener and timer are cleaned up on destruction ([directive](../client/app/src/app/dashboards/price-flash.directive.ts#L25), [global styles](../client/app/src/styles.css#L35)).

It has an unused `flashMode="sign"` option: that compares `Math.sign(value)` and only flashes on a sign flip. No current template supplies that mode.

### Odometer behavior

`RollingPrice` keeps the prior formatted text and numeric value. It applies the first value immediately, then allows at most one applied display change per second. During that interval later inputs are coalesced: the timer reads the latest component input rather than queueing every intermediate value. Equal formatted text is a no-op. On an applied change, it creates old/new glyph pairs for changed digits, sets a whole-value up/down direction, and increments a key to restart the CSS animation ([component](../client/app/src/app/stocks/rolling-price.ts#L32), [apply/format](../client/app/src/app/stocks/rolling-price.ts#L57), [digit animation](../client/app/src/app/stocks/rolling-price.css#L7)).

The digits animate as a two-position old/new strip; they do not spin through all intervening digits. The old digit is matched by a string offset based on the formatted text length, so punctuation, grouping, and a newly introduced leading digit affect the mapping. Values still render from the latest input after the throttle, but intermediate values are intentionally not shown.

### Client-facing use

| Surface | Current behavior |
|---|---|
| Account Overview total value and buying power | Rolling digits only; no temporary flash ([template](../client/app/src/app/dashboards/client-dashboard.html#L29)). |
| Account Overview current positions | Price and market value roll; no flash ([template](../client/app/src/app/dashboards/client-dashboard.html#L92)). |
| Account Overview watchlist / “On your horizon” | Raw-price flash only; amount is ordinary formatted text ([template](../client/app/src/app/dashboards/client-dashboard.html#L74)). |
| Separate Portfolio view | Holding row and selected-detail quote flash; no rolling digits. Total portfolio value is formatted plain text ([summary](../client/app/src/app/dashboards/client-portfolio.html#L35), [quotes](../client/app/src/app/dashboards/client-portfolio.html#L63)). |
| Market indices/ticker | Index value flashes and rolls; signed point/percent changes roll and use persistent up/down/flat styling ([template](../client/app/src/app/shared/market-ticker.html#L29)). |
| Stock detail page and Horizon sidebar | Quote flashes and rolls; daily change is a separate persistent color/sign ([stock template](../client/app/src/app/stocks/stock-details.html#L27), [horizon template](../client/app/src/app/stocks/horizon-sidebar.html#L40)). |
| Search suggestions | Symbol/name/type only; no price is rendered ([search template](../client/app/src/app/shared/symbol-search.html#L1)). |
| Trending stocks | No separate client-facing trending-stocks component or price list found. |

Persistent daily return/change colors are distinct from flashes: they are bound to daily change, selected-chart direction, or holding return and remain until the underlying data changes. For example, the ticker tones its change values, not the temporary flash ([ticker CSS](../client/app/src/app/shared/market-ticker.css#L34)); the portfolio uses sign-bearing labels and theme tokens ([portfolio template](../client/app/src/app/dashboards/client-portfolio.html#L36), [portfolio CSS](../client/app/src/app/dashboards/client-portfolio.css#L41), [theme CSS](../client/app/src/styles.css#L1)).

## 2. Real-time data flow

1. **External quotes:** `FauxnanceQuoteRefresher` batches external API quote requests and stores results on a 30-second schedule ([refresher](../server/src/main/java/com/neueda/leap/fauxnance/FauxnanceQuoteRefresher.java#L43)); `FauxnanceClient` performs the authenticated HTTP request ([client](../server/src/main/java/com/neueda/leap/fauxnance/FauxnanceClient.java#L45)). The market-indices service separately fetches proxy quotes and publishes changed snapshots roughly once a minute ([service](../server/src/main/java/com/neueda/leap/service/MarketIndicesService.java#L82)).
2. **Synthetic price ticks:** during market hours, `SyntheticTickService` computes smoothed prices each second and emits them ([service](../server/src/main/java/com/neueda/leap/fauxnance/SyntheticTickService.java#L40)). With Kafka enabled it publishes to the price topic and `PriceTickConsumer` forwards to `PriceStreamer`; otherwise it publishes directly to STOMP. This audit does not change the Kafka feature flag or routing.
3. **STOMP:** `PriceStreamer` drops unchanged prices, coalesces over-rate updates to the latest pending price, and publishes `/topic/prices.{symbol}` with sequence and timestamp fields ([streamer](../server/src/main/java/com/neueda/leap/ws/PriceStreamer.java#L38)). The browser uses one shared STOMP client and ref-counted per-symbol subscriptions. It rejects malformed, repeated/older sequence, and older-timestamp ticks within a connection ([service](../client/app/src/app/shared/realtime.service.ts#L150), [tick guard](../client/app/src/app/shared/realtime.service.ts#L280)).
4. **Angular views:** Stock Details and Portfolio subscribe to price ticks and also use REST quote snapshots; MarketTicker combines an HTTP snapshot with STOMP market-index snapshots. Account Overview loads `/yall/home` from REST on a one-second timer and refetches after reconnect or a portfolio snapshot ([dashboard](../client/app/src/app/dashboards/client-dashboard.ts#L51)). The backend derives account equity and total value from current stored quotes ([HomeController](../server/src/main/java/com/neueda/leap/controller/HomeController.java#L98)).
5. **Trades:** with Kafka enabled, `ClientPortfolioConsumer` sends committed account snapshots to the user queue ([consumer](../server/src/main/java/com/neueda/leap/kafka/ClientPortfolioConsumer.java#L55)); with Kafka disabled, `OrderEventPublisher` sends order and position notifications after commit ([publisher](../server/src/main/java/com/neueda/leap/ws/OrderEventPublisher.java#L30)). Client views then refetch account/position data. Neither path directly tells the flash directive that a market price moved.

The separate `PriceFeedService` is a mock random-walk abstraction and is not referenced by the client components; the documented production UI path is the server polling/STOMP path ([feed](../client/app/src/app/stocks/price-feed.service.ts#L9), [client README](../client/README.md#L9)).

## 3. Findings by severity

### Critical

None found in the reviewed animation or client market-data paths.

### High

- **A stale REST result can replace a newer live price.** `StockDetails.onTick` updates the quote from a tick, while `pollDetail` replaces the same detail from a REST response without checking `priceAsOf` ([tick handler](../client/app/src/app/stocks/stock-details.ts#L143), [REST handler](../client/app/src/app/stocks/stock-details.ts#L163)). Portfolio has the same pattern: `applyTick` mutates `position.detail`, while `refreshQuotes` later assigns the REST response without comparing timestamps ([REST handler](../client/app/src/app/dashboards/client-portfolio.ts#L158), [tick handler](../client/app/src/app/dashboards/client-portfolio.ts#L203)). MarketIndicesService accepts HTTP and STOMP snapshots with unconditional `data.set`, without ordering by `updatedAt` ([STOMP handler](../client/app/src/app/shared/market-indices.service.ts#L19), [HTTP handler](../client/app/src/app/shared/market-indices.service.ts#L32)). A late snapshot can reverse the displayed value and produce a false-direction flash/roll.
- **Reconnect resynchronization is not distinguished from a new market movement.** RealtimeService resets per-topic sequence/timestamp guards at connect and accepts the first post-reconnect tick; the UI components keep their previous flash/rolling baselines ([reconnect](../client/app/src/app/shared/realtime.service.ts#L230)). That first value is compared to the last pre-outage value. It may represent a genuine net move during the outage, but the client cannot distinguish that from a reconnect snapshot and can present it as a fresh directional event.

### Medium

- **Animation coverage and synchronization vary by surface.** Some values flash only, some roll only, some do both, and portfolio total does neither (table above). The amount shown can therefore respond differently to the same underlying update depending on the page.
- **REST/market-data arrival can be mistaken for a market event.** The flash directive intentionally compares values, not event provenance. Trade-triggered refetches do not directly flash a BUY/SELL state, but if the quote returned by that refetch differs from the currently displayed quote, it flashes as though it were a new price tick. Aggregate account-value rolls can also reflect a position/cash change rather than appreciation/depreciation.
- **Flash and roll use different display-change criteria.** The flash compares the raw number, while RollingPrice compares formatted text. A sub-cent tick can flash green/red although a two-decimal displayed amount remains unchanged. Conversely, an input format/currency change that alters formatted text can animate digit glyphs even when the numeric value is unchanged; direction then defaults to “down” because it is not greater than the prior value.
- **Digit transitions are not a full odometer.** Changed digits move between only the old and new glyph; newly introduced leading digits may appear without rolling. Formatting is currently covered for grouping, decimals, and negatives, but there is no test that verifies visual digit correspondence across all sign/currency/punctuation boundaries.

### Low

- **Potential width/layout movement:** `RollingPrice` is inline-block, nowrap, and tabular-numeric, but does not reserve a width based on the formatted value. Crossing a digit/grouping boundary can alter the component width; the stock-detail price has a minimum width, but Account Overview summary values do not.
- **Flash restarts force synchronous layout:** `offsetWidth` in the directive intentionally restarts rapid animations. It is a per-flashing-element forced layout; simultaneous updates across many holdings can cause avoidable layout work. Color/background keyframes also repaint while active. Rolling glyph movement itself uses CSS transforms and avoids JavaScript animation loops.
- **Invalid input does not cancel an active flash:** `null` or a non-finite value resets the comparison baseline, but does not immediately remove a class/timer already started by a prior valid movement. That previous highlight can remain visible until `animationend` or the 1.2-second fallback.
- **Mock feed documentation can mislead readers:** the mock provider is not the active source for the live quote surfaces. The client README does state that Horizon uses the server poll, but the abstraction’s “live feed” name can still suggest otherwise.

## 4. Visual consistency, accessibility, and performance

- Light and dark themes use different persistent positive/negative text tokens. Temporary flashes use the same fixed dark green/red backgrounds in both themes with white text. WCAG contrast calculations for those semi-opaque flash backgrounds composited over the theme surface give 4.54:1 (green) and 4.88:1 (red) in light mode, and 6.12:1 (green) and 6.43:1 (red) in dark mode. Reduced-motion turns the flash into a static color cue and disables rolling animations; RollingPrice also checks `matchMedia` before constructing rolling glyphs ([global styles](../client/app/src/styles.css#L35), [rolling component](../client/app/src/app/stocks/rolling-price.ts#L73)).
- Flash duration is 1,000 ms in CSS with a 1,200 ms cleanup fallback. Digit rolls are 320 ms. The two effects can run together, but their durations differ by design and there is no shared timing/configuration mechanism.
- RollingPrice is OnPush, ignores unchanged formatted output, throttles to one applied display update per second, coalesces intermediate values, and clears its timer at destruction. PriceFlashDirective clears its fallback timer and event listener at destruction. RealtimeService ref-counts price subscriptions; the reviewed page components unsubscribe their tracked tick subscriptions at destruction.
- Numeric alignment uses tabular figures and each digit has a fixed `1ch` cell. Width still varies with digit count, currency symbols, grouping, and sign. Accessible ticker text includes a verbal direction and signed figures; the animated glyph layer is `aria-hidden`.

## 5. Existing tests and added characterization

Existing focused tests cover:

- Flash: initial load, increase/decrease, equality, rapid direction replacement, animation-end/fallback cleanup, null reset, sign mode, and destruction ([directive tests](../client/app/src/app/dashboards/price-flash.directive.spec.ts#L23), [lifecycle tests](../client/app/src/app/dashboards/price-flash.lifecycle.spec.ts#L20)).
- STOMP: duplicate/old tick rejection, reconnect and sequence reset, ref-count cleanup, malformed frames, snapshot event deduplication and timestamp ordering ([realtime tests](../client/app/src/app/shared/realtime.service.spec.ts#L1)).
- RollingPrice: formatting, digit-count change, unchanged display, throttle/coalescing, reduced motion, and timer cleanup ([rolling tests](../client/app/src/app/stocks/rolling-price.spec.ts#L23)).

At audit time, I added characterization cases for non-finite flash inputs and the requested currency transitions, including unchanged display ([flash spec](../client/app/src/app/dashboards/price-flash.directive.spec.ts#L69), [rolling spec](../client/app/src/app/stocks/rolling-price.spec.ts#L87)). No production functionality or existing assertion was changed in that audit.

**Execution result:** the client test command could not start. `cd client/app && npm test -- --watch=false` exits before test discovery because the available Node.js is `v18.20.8`; the Angular CLI requires Node `v22.22.3`, `v24.15.0`, or `v26.0.0`. No test cases were executed, so there are no passing or failing assertions to report. A direct TypeScript spec check also could not run because `client/app/node_modules/.bin/tsc` is absent. Re-run the suite in the project’s supported Node environment after dependencies are available. The initial root-level `npm test` attempt was also made from the repository root, which has no `package.json`; it is not a test failure.

Not currently covered by client animation tests: reconnect-to-flash integration behavior, REST-vs-tick stale response ordering, trade-driven refresh versus market tick semantics, computed light/dark flash contrast, and actual CSS animation lifecycle in a browser. Existing tests do cover the underlying primitive cases for duplicate/out-of-order ticks, reconnection signaling, destruction, formatting, and reduced motion.

## 6. Recommendations

1. **Establish source ordering before animating.** Compare quote `priceAsOf`/tick timestamps (and sequence within a connection) before applying updates. Prevent a REST response older than the current live tick from overwriting it. Apply equivalent ordering to market-index HTTP and STOMP snapshots.
2. **Make resynchronization semantics explicit.** On reconnect or initial snapshot, establish a new visual baseline without a movement flash; resume flashes only for subsequent accepted price changes. Keep genuine net movement during outages available through the daily/change indicator rather than treating a resync snapshot as a newly observed tick.
3. **Define which displayed financial values animate.** Apply existing mechanisms consistently to the intended quote and aggregate values; keep daily returns and cost-basis returns as persistent semantics, and do not bind BUY/SELL events to price-direction classes.
4. **Align flash and rolling inputs with visible precision.** Decide whether sub-cent movements should flash while the displayed amount is unchanged. If not, compare the same normalized precision used by the rendered amount. Avoid digit rolling on presentation-only format changes.
5. **Preserve the current simple architecture unless load tests justify centralization.** Keep the existing directive/component as shared primitives; address event provenance and ordering at the update boundary rather than adding a global animation service. Consider reserved widths only on values where measured layout shift is material.
6. **Add integration/browser tests once the runtime is available.** Cover first snapshot after reconnect, stale REST responses arriving after ticks, market snapshot ordering, no transaction-only price flash, all requested boundary values, computed contrast in both themes, reduced motion, and cleanup. Use a real browser for CSS timing/contrast/layout assertions; keep unit tests for pure value and event-order behavior.

## 7. Proposed implementation plan

1. Add timestamp/source ordering guards at each REST-plus-WS merge point and a reconnect resync baseline.
2. Add integration tests for those regressions before changing UI behavior.
3. Document the intended animation matrix for account totals, holdings, indices, and quote surfaces; apply only existing shared primitives where appropriate.
4. Normalize comparison to displayed precision where the design requires visible changes, and decide whether the two-glyph transition is sufficient or a true digit-wheel transition is required.
5. Validate theme contrast, reduced-motion behavior, stable width, and simultaneous-tick performance in a supported browser/runtime.

No critical finding requires an immediate stop-ship change based solely on this audit; the stale-value race should be addressed before treating the animations as production-grade financial feedback.

## 8. Implementation follow-up

The shared mechanisms were refined rather than replaced. `RollingPrice` now applies each value immediately, matches digits from the decimal side, skips presentation-only rolls, preserves the last valid display, and supports a snapshot reset input. `PriceFlashDirective` compares cent precision, preserves its last valid baseline, supports reset-without-flash, and uses the existing theme-aware reduced-motion styles with a 700 ms cue.

Account Overview now combines per-symbol STOMP ticks with REST snapshots; portfolio and stock-detail quote consumers reject stale timestamps. The home response now includes each watchlist quote’s `priceAsOf`, and market-index snapshots are ordered by `updatedAt`. Reconnect and snapshot values reset both flash and odometer baselines; accepted live ticks resume synchronized movement cues. Account totals remain server-authoritative and are not derived from animated digits.

Focused source and spec TypeScript checks pass, and the backend compiles with Java 21. The Angular CLI/Vitest tests could not start because this environment has Node 18.20.8 while the installed Angular CLI requires Node 22.22.3 or newer. The backend suite ran 170 tests with no assertion failures and one Kafka integration error: `KafkaPipelineTest.poisonMessageIsDeadLetteredAndTheNextMessageStillProcesses` could not obtain its expected listener partition assignment. No browser benchmark was available; performance effects are therefore expected, not measured.

Remaining limitations: the forced layout read used to restart a flash remains; browser-level reduced-motion, contrast, layout-shift, and simultaneous-update measurements are not covered here. Trade and account balance changes continue through the existing REST/Kafka/WebSocket flows and do not receive market-direction flash cues.
