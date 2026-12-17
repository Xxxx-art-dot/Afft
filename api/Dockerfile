# Companion FastAPI service (Python 3.12, slim, non-root).
# Base image pinned by tag + Docker Hub manifest digest.
FROM python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64 AS builder

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /build

RUN python3 -m venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"

COPY pyproject.toml /build/pyproject.toml
COPY app /build/app
RUN pip install --no-cache-dir .


FROM python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:$PATH"

RUN groupadd -g 10002 api \
    && useradd -u 10002 -g 10002 -M -s /usr/sbin/nologin api

COPY --from=builder /opt/venv /opt/venv

WORKDIR /app
COPY app /app/app
RUN chmod -R a+rX /app

USER 10002:10002

EXPOSE 8010

CMD ["sh", "-c", "exec uvicorn app.main:app --host 0.0.0.0 --port 8010 --workers \"${API_WORKERS:-1}\""]
