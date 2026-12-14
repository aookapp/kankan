FROM python:3.10-slim-bookworm

WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    KANKAN_DB=/state/quality.sqlite \
    KANKAN_RANK_CATALOG=/app/rank-catalog.json \
    KANKAN_QUALITY_PORT=18761

COPY deploy/requirements.txt ./requirements.txt
RUN python -m pip install --no-cache-dir --disable-pip-version-check --only-binary=:all: -r requirements.txt \
    && python -m pip check \
    && mkdir -p /state
COPY quality.py regional_quality.py region_db.py index.html report.js ./

COPY deploy/start.py ./start.py
RUN chmod 0644 ./*.py ./index.html ./report.js

USER 10001:10001
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=60s --timeout=5s --start-period=25s --retries=3 CMD ["python", "-B", "/app/start.py", "health"]
ENTRYPOINT ["python", "-B", "/app/start.py"]
