"""Краткий вывод результатов моделей в терминал."""
import logging
import os


LOGGER = logging.getLogger("spin.models")


def trace_enabled():
    return LOGGER.isEnabledFor(logging.INFO) and os.environ.get("RECOMMENDER_TRACE", "1") != "0"


def album_label(record):
    parts = (record.get("artist"), record.get("name"))
    label = " — ".join(" ".join(value.split()) for value in parts if isinstance(value, str) and value.strip())
    return label or record["id"]


def recommendation_trace(result, records):
    picks = {pick["recordId"]: pick for pick in result["items"]}
    deals = {pick["recordId"]: pick for pick in result["promotion"]["items"]}
    catalog = {record["id"]: record for record in records}
    lines = []
    for record_id, pick in (picks | deals).items():
        reason = pick["reason"] + "."
        if record_id in deals:
            reason += " Действующая скидка."
        lines.append(f"{album_label(catalog[record_id])} | score={pick['score']:.6f} | {reason}")
    if lines:
        LOGGER.info("[ИИ: рекомендации]\n%s", "\n".join(lines))


def forecast_trace(result):
    month = result["nextMonth"]
    LOGGER.info("[ИИ: прогноз продаж] %s — %d шт., %.2f ₽", month["period"], month["units"], month["revenue"])
