# Client (Angular)

The user interface goes here. It calls the server's `/yall/...` endpoints (see `../api-contract`).
Initialize Angular in this folder when ready.

## Price flash and price feed

- `PriceFlashDirective` (`[appPriceFlash]` + `[priceFlashValue]`) adds a temporary direction cue when the displayed cent value changes. Bind `[priceFlashReset]` to a changing version when applying a snapshot or resynchronizing so it establishes a baseline without implying a market move. `flashMode="sign"` remains available for sign-only changes. Global styles in `src/styles.css` honour `prefers-reduced-motion`.
- `RollingPrice` renders the formatted amount immediately, retargets on each accepted input, and rolls changed digits over 400 ms. It aligns digits from the decimal side, keeps the last valid display if an input is missing or non-finite, and accepts `[resetAnimation]` to apply snapshots without rolling.
- Client quote views use `RealtimeService` for server STOMP price ticks and REST for snapshots. `PriceFeedService` (`src/app/stocks/price-feed.service.ts`) is a separate mock-feed abstraction and is not the active source for those views.
- Run unit tests with `npm test` (Vitest + jsdom).
