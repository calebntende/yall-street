from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def test_health_and_readiness():
    assert client.get("/health").json() == {"status": "ok", "service": "insights"}
    assert client.get("/ready").json() == {"status": "ready", "service": "insights"}


def test_classifies_supported_financial_questions():
    examples = {
        "How is my portfolio performing?": "PORTFOLIO_PERFORMANCE",
        "How concentrated is my portfolio?": "ALLOCATION",
        "How does my portfolio compare to the S&P 500?": "BENCHMARK_COMPARISON",
        "What are my best and worst holdings?": "BEST_WORST",
        "How has AAPL price changed?": "STOCK_HISTORY",
        "Compare AAPL and MSFT": "STOCK_COMPARISON",
        "What does volatility mean?": "GLOSSARY",
    }

    for message, expected in examples.items():
        response = client.post("/api/v1/intelligence/classify-intent", json={"message": message})
        assert response.status_code == 200
        assert response.json()["intent"] == expected


def test_unsupported_questions_are_not_guessed():
    response = client.post(
        "/api/v1/intelligence/classify-intent",
        json={"message": "Should I buy a house next year?"},
    )

    assert response.status_code == 200
    assert response.json()["intent"] == "UNKNOWN"
    assert response.json()["confidence"] == 0.0


def test_rejects_empty_or_oversized_messages():
    assert client.post("/api/v1/intelligence/classify-intent", json={"message": ""}).status_code == 422
    assert client.post(
        "/api/v1/intelligence/classify-intent",
        json={"message": "a" * 301},
    ).status_code == 422
