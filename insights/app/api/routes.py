from fastapi import APIRouter

from app.nlp.classifier import classify_intent
from app.schemas.intelligence import ClassifyIntentRequest, ClassifyIntentResponse, HealthResponse

router = APIRouter()


@router.get("/health", response_model=HealthResponse)
def health() -> HealthResponse:
    return HealthResponse(status="ok", service="insights")


@router.get("/ready", response_model=HealthResponse)
def ready() -> HealthResponse:
    return HealthResponse(status="ready", service="insights")


@router.post(
    "/api/v1/intelligence/classify-intent",
    response_model=ClassifyIntentResponse,
)
def classify(request: ClassifyIntentRequest) -> ClassifyIntentResponse:
    intent, confidence = classify_intent(request.message)
    return ClassifyIntentResponse(intent=intent, confidence=confidence, engine="rules-v1")
