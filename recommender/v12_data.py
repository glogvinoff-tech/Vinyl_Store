"""Читает учебные таблицы, созданные миграцией V12.1."""
import os
import sqlite3
from contextlib import closing
from pathlib import Path


SQL_FILE = "V12_1__synthetic_training_data.sql"
LOCAL_MIGRATION = Path(__file__).resolve().parents[1] / "backend/src/main/resources/db/migration" / SQL_FILE


def training_migration_path():
    packaged_migration = Path(__file__).with_name(SQL_FILE)
    return packaged_migration if packaged_migration.is_file() else LOCAL_MIGRATION


def read_rows(query):
    host = os.environ.get("RECOMMENDER_DB_HOST")
    if host:
        import psycopg

        with psycopg.connect(
            host=host,
            port=os.environ.get("RECOMMENDER_DB_PORT", "5432"),
            dbname=os.environ["RECOMMENDER_DB_NAME"],
            user=os.environ["RECOMMENDER_DB_USER"],
            password=os.environ["RECOMMENDER_DB_PASSWORD"],
            connect_timeout=3,
            options="-c default_transaction_read_only=on",
        ) as db:
            return db.execute(query).fetchall()

    # При отдельном запуске и в тестах выполняем ту же SQL-миграцию в памяти.
    with closing(sqlite3.connect(":memory:")) as db:
        db.execute("PRAGMA foreign_keys = ON")
        db.executescript(training_migration_path().read_text(encoding="utf-8"))
        return db.execute(query).fetchall()
