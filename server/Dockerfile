FROM python:3.12-slim
# ffmpeg: Ton umwandeln (AC-3 → AAC) beim Fernsehen im Browser
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg && rm -rf /var/lib/apt/lists/* \
    && useradd -r -u 10001 streamdock && mkdir -p /data && chown streamdock /data
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app ./app
USER streamdock
ENV STREAMDOCK_DB=/data/streamdock.db
EXPOSE 8787
VOLUME ["/data"]
# Keine --proxy-headers: X-Forwarded-For wertet der Server selbst aus, und nur von STREAMDOCK_TRUSTED_PROXIES
CMD ["python", "-m", "uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8787", "--no-proxy-headers"]
