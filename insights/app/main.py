from fastapi import FastAPI

from app.config import settings
from app.api.routes import router

app = FastAPI(title="Y'all Street Insights", version="0.1.0")
app.include_router(router)


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host=settings.host, port=settings.port)
