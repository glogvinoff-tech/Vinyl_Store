"""Внутренний HTTP API двух моделей. Java передаёт только карточки и жанры."""
import json
import logging
import math
import os
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from uuid import UUID

from forecast import forecast_now
from recommendations import Recommender


MAX_BODY = 24 * 1024 * 1024  # До 10 000 карточек вместе с названиями и исполнителями.
MAX_RECORDS = 10_000
MAX_GENRES = 8
MAX_GENRE_LENGTH = 50


def validate_request(payload):
    if not isinstance(payload, dict):
        raise ValueError("Expected an object")
    records = payload.get("records")
    genres = payload.get("genres", [])
    limit = payload.get("limit", 3)
    if not isinstance(records, list) or len(records) > MAX_RECORDS:
        raise ValueError("Invalid catalog size")
    if not isinstance(genres, list) or len(genres) > MAX_GENRES:
        raise ValueError("Invalid genres")
    if any(not isinstance(genre, str) or len(genre) > MAX_GENRE_LENGTH for genre in genres):
        raise ValueError("Invalid genre")
    if type(limit) is not int or not 1 <= limit <= 12:
        raise ValueError("Invalid limit")

    ids = set()
    for record in records:
        if not isinstance(record, dict) or not isinstance(record.get("id"), str):
            raise ValueError("Invalid record")
        record_id = UUID(record["id"])
        if record_id in ids:
            raise ValueError("Duplicate record")
        ids.add(record_id)

        genre = record.get("genre")
        if not isinstance(genre, str) or len(genre) > MAX_GENRE_LENGTH:
            raise ValueError("Invalid genre")
        price = record.get("price")
        if type(price) not in (int, float) or not 0 < price <= 99_999_999.99 or not math.isfinite(price):
            raise ValueError("Invalid price")
        if type(record.get("stock")) is not int or record["stock"] < 0:
            raise ValueError("Invalid stock")
        if type(record.get("discountPercent")) is not int or not 0 <= record["discountPercent"] <= 90:
            raise ValueError("Invalid discount")
    return records, genres, limit


class RecommendationServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address):
        super().__init__(address, Handler)
        self.model = Recommender()


class Handler(BaseHTTPRequestHandler):
    def log_request(self, code="-", size="-"):
        if code != HTTPStatus.OK:
            super().log_request(code, size)

    def setup(self):
        super().setup()
        self.connection.settimeout(20)

    def reply(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False, allow_nan=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/health":
            self.reply(HTTPStatus.OK, {"status": "ok"})
        elif self.path == "/forecast":
            self.run_model(forecast_now)
        else:
            self.reply(HTTPStatus.NOT_FOUND, {"error": "Not found"})

    def do_POST(self):
        if self.path != "/recommend":
            self.reply(HTTPStatus.NOT_FOUND, {"error": "Not found"})
            return
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= MAX_BODY:
                self.reply(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": "Invalid body size"})
                return
            records, genres, limit = validate_request(json.loads(self.rfile.read(size)))
        except (ValueError, RecursionError):
            self.reply(HTTPStatus.BAD_REQUEST, {"error": "Invalid recommendation request"})
            return
        except (ConnectionError, TimeoutError):
            return

        self.run_model(lambda: self.server.model.recommend(records, genres, limit))

    def run_model(self, predict):
        try:
            self.reply(HTTPStatus.OK, predict())
        except (ConnectionError, TimeoutError):
            return
        except Exception:
            logging.exception("Model failed for %s", self.path)
            self.reply(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "Model unavailable"})


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO)
    address = (os.environ.get("RECOMMENDER_HOST", "127.0.0.1"), int(os.environ.get("RECOMMENDER_PORT", "8091")))
    with RecommendationServer(address) as server:
        print(f"SPIN models: http://{address[0]}:{address[1]}", flush=True)
        server.serve_forever()
