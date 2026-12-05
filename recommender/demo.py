"""Экспортирует учебные примеры рекомендаций и прогноз продаж из V12."""
import argparse
import json
from datetime import date
from pathlib import Path
from urllib.request import urlopen
from uuid import UUID

from forecast import build_forecast, dates, forecast_now
from recommendations import Recommender, recommendation_examples
from synthetic_data import DATASET, purchase_history, seed_orders


def load_catalog(base_url):
    records, page = [], 0
    while True:
        with urlopen(f"{base_url.rstrip('/')}/api/catalog?size=100&page={page}", timeout=10) as response:
            result = json.load(response)
        records.extend(result["content"])
        page += 1
        if page >= result["totalPages"]:
            return records


def sample_catalog():
    return list({
        order.record_id: {
            "id": order.record_id,
            "genre": order.genre,
            "price": order.catalog_price_kopecks / 100,
            "discountPercent": 15 if UUID(order.record_id).int % 3 == 0 else 0,
            "stock": 10,
        }
        for order in seed_orders()
    }.values())


def exposure_json(exposure):
    return {
        "recordId": exposure.record.record_id,
        "profileId": exposure.profile_id,
        "occurredAt": exposure.occurred_at.isoformat(),
        "genres": sorted(exposure.tastes),
        "recordGenre": exposure.record.genre,
        "price": exposure.record.price,
        "discountPercent": exposure.record.discount_percent,
        "quantity": exposure.quantity,
    }


def forecast_purchases_json(forecast):
    history = purchase_history()
    start = date.fromisoformat(forecast["historyStart"])
    end = date.fromisoformat(forecast["forecastStart"])
    return [
        {
            "sourceOrderId": purchase.order_id,
            "profileId": purchase.profile_id,
            "recordId": purchase.record_id,
            "genre": purchase.genre,
            "occurredAt": purchase.occurred_at.isoformat(),
            "quantity": purchase.quantity,
            "discountPercent": purchase.discount_percent,
            "revenueKopecks": purchase.revenue_kopecks,
            "generated": purchase.generated,
        }
        for day in dates(start, end)
        for purchase in history.for_day(day)
    ]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sample", action="store_true", help="Использовать каталог V12 без запущенного магазина")
    parser.add_argument("--shop", default="http://127.0.0.1:8080")
    parser.add_argument("--forecast-month", metavar="YYYY-MM", help="Месяц начала прогноза. По умолчанию текущий.")
    parser.add_argument("--output", type=Path, default=Path("exports/neural-demo.json"))
    args = parser.parse_args()
    try:
        forecast_month = date.fromisoformat(f"{args.forecast_month}-01") if args.forecast_month else None
    except ValueError:
        parser.error("Месяц прогноза нужно указать в формате YYYY-MM, например 2026-11")
    records = sample_catalog() if args.sample else load_catalog(args.shop)
    if not records:
        parser.error("В каталоге нет пластинок")

    train, validation = recommendation_examples()
    result = Recommender().recommend(records, ["Rock"])
    forecast = build_forecast(forecast_month.isoformat()) if forecast_month else forecast_now()
    forecast_purchases = forecast_purchases_json(forecast)
    payload = {
        "dataSource": "SYNTHETIC",
        "dataset": DATASET,
        "catalog": records,
        "history": {"training": [exposure_json(row) for row in train],
                    "validation": [exposure_json(row) for row in validation]},
        "example": result,
        "forecastPurchases": forecast_purchases,
        "salesForecast": forecast,
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", encoding="utf-8") as file:
        json.dump(payload, file, ensure_ascii=False, indent=2)
    print(f"Экспортировано {len(train) + len(validation)} показов и {len(forecast_purchases)} покупок. Файл {args.output}")
