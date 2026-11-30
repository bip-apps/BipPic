FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 BIPPIC_DATA=/data
RUN useradd --uid 10001 --create-home bippic && mkdir /data && chown bippic /data
WORKDIR /srv
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY bippic_server ./bippic_server
USER bippic
# Inside the container only; docker-compose publishes it on 127.0.0.1 of the host.
CMD ["uvicorn", "--factory", "bippic_server.main:build_app", "--host", "0.0.0.0", "--port", "8790", "--proxy-headers", "--forwarded-allow-ips", "127.0.0.1"]
