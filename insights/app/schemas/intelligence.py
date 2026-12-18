from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

Intent = Literal[
    "PORTFOLIO_PERFORMANCE",
    "BENCHMARK_COMPARISON",
    "BEST_WORST",
    "ALLOCATION",
    "STOCK_HISTORY",
    "STOCK_COMPARISON",
    "GLOSSARY",
    "UNKNOWN",
]


class ClassifyIntentRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    message: str = Field(min_length=1, max_length=300)


class ClassifyIntentResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    intent: Intent
    confidence: float = Field(ge=0.0, le=1.0)
    engine: Literal["rules-v1"]


class HealthResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    status: Literal["ok", "ready"]
    service: Literal["insights"]
