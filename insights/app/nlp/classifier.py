import re
from typing import Tuple

IntentResult = Tuple[str, float]

_DEFINE = re.compile(r"\b(what is|what's|what does|what are|define|meaning of|explain)\b", re.IGNORECASE)
_TICKER = re.compile(r"(?<![A-Za-z])\$?([A-Z]{2,5})(?![A-Za-z])")
_TICKER_STOPWORDS = {
    "ABOUT",
    "AFTER",
    "AND",
    "ARE",
    "BEST",
    "DOES",
    "FOR",
    "FROM",
    "HAVE",
    "HOW",
    "INTO",
    "LOSS",
    "MEAN",
    "MY",
    "OWN",
    "PORTFOLIO",
    "PRICE",
    "SHOW",
    "THAT",
    "THE",
    "THEM",
    "THIS",
    "WHAT",
    "WHEN",
    "WITH",
    "WORST",
    "YOUR",
}
_GLOSSARY_TERMS = (
    "volatility",
    "diversification",
    "drawdown",
    "benchmark",
    "sharpe ratio",
    "beta",
    "liquidity",
)


def classify_intent(message: str) -> IntentResult:
    normalized = " ".join(message.casefold().split())
    if _DEFINE.search(normalized) and any(term in normalized for term in _GLOSSARY_TERMS):
        return "GLOSSARY", 0.9

    if any(term in normalized for term in ("s&p 500", "s&p500", "nasdaq", "benchmark", "the market")):
        return "BENCHMARK_COMPARISON", 0.9

    if any(term in normalized for term in ("best and worst", "best holding", "worst holding", "top holdings", "biggest movers")):
        return "BEST_WORST", 0.9

    if any(term in normalized for term in ("allocation", "concentrat", "diversif", "exposure", "cash percentage")):
        return "ALLOCATION", 0.86

    tickers = {
        match.group(1)
        for match in _TICKER.finditer(message)
        if match.group(1) not in _TICKER_STOPWORDS
    }
    if len(tickers) >= 2 and any(term in normalized for term in ("compare", "versus", " vs ", "correlat")):
        return "STOCK_COMPARISON", 0.9

    if tickers and any(term in normalized for term in ("price", "history", "historical", "stock", "share")):
        return "STOCK_HISTORY", 0.84

    if any(term in normalized for term in ("portfolio", "account", "my holdings")) and any(
        term in normalized for term in ("perform", "return", "gain", "loss", "worth", "healthy", "doing")
    ):
        return "PORTFOLIO_PERFORMANCE", 0.85

    return "UNKNOWN", 0.0
