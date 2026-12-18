import os


class Settings:
    service_name = "insights"
    host = os.getenv("INSIGHTS_HOST", "127.0.0.1")
    port = int(os.getenv("INSIGHTS_PORT", "8000"))


settings = Settings()
