FROM python:3.12.16-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_DISABLE_PIP_VERSION_CHECK=1
WORKDIR /app
COPY service/requirements-production.txt /app/requirements-production.txt
RUN pip install --no-cache-dir -r /app/requirements-production.txt \
    && useradd --uid 10001 --create-home xiaoju \
    && mkdir -p /var/lib/xiaoju \
    && chown 10001:10001 /var/lib/xiaoju
COPY --chown=10001:10001 service /app/service
USER 10001:10001
EXPOSE 8000
CMD ["python", "-m", "uvicorn", "service.production:create_app", "--factory", "--host", "0.0.0.0", "--port", "8000", "--workers", "1", "--no-access-log", "--no-proxy-headers", "--limit-concurrency", "40", "--timeout-keep-alive", "5"]
