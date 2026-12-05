FROM python:3.12-slim
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 RECOMMENDER_HOST=0.0.0.0 OPENBLAS_NUM_THREADS=1 RECOMMENDER_MODEL_DIR=/home/app/models
COPY recommender/requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt && useradd --create-home app && install -d -o app /home/app/models
COPY recommender/server.py recommender/recommendations.py recommender/forecast.py recommender/synthetic_data.py recommender/v12_data.py recommender/model_storage.py recommender/model_trace.py ./
COPY backend/src/main/resources/db/migration/V12_1__synthetic_training_data.sql ./
USER app
EXPOSE 8091
HEALTHCHECK --interval=10s --timeout=3s --retries=5 CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8091/health', timeout=2)"
CMD ["python", "server.py"]
