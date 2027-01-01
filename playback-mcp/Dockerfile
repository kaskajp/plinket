FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir --require-hashes -r requirements.txt && pip uninstall --yes pip && mkdir /state && chown 10003:10003 /state
COPY authorization.py players.py gateway.py ./
USER 10003:10003
ENV PLINKET_DATABASE=/state/players.sqlite3
EXPOSE 8765
HEALTHCHECK --interval=30s --start-period=10s --timeout=5s --retries=3 CMD ["python", "-c", "import os, urllib.request; r=urllib.request.Request('http://127.0.0.1:8765/.well-known/oauth-authorization-server',headers={'Host':os.environ['PLINKET_ORIGIN'].split('://')[1]}); urllib.request.urlopen(r,timeout=3).close()"]
CMD ["python", "-B", "gateway.py"]
