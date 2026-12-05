"""Прогноз SPIN. Покупки по дням → признаки даты → обучение → будущие продажи."""
import calendar
import math
from collections import defaultdict
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from functools import lru_cache
from threading import Lock

import numpy as np

from model_storage import load_model, model_directory, model_signature, restore_weights, save_model, serialize_weights
from model_trace import forecast_trace, trace_enabled
from synthetic_data import DATASET, MOSCOW, SEED, purchase_history


# 1. История. Собираем количество и выручку за каждый день.
HISTORY_MONTHS = 36   # Берём только завершённые месяцы.
FORECAST_MONTHS = 13  # Текущий месяц и следующие 12.
VALIDATION_DAYS = 90  # Последние дни истории, по которым считаем ошибку.


@dataclass(frozen=True)
class DailySales:
    day: date
    units: int
    revenue_kopecks: int
    orders: int = 0

    def as_response(self):
        return {"period": self.day.isoformat(), "units": self.units, "revenue": self.revenue_kopecks / 100}


def month_shift(day, offset):
    # offset — сдвиг в месяцах. Результат всегда приходится на первое число нужного месяца.
    index = day.year * 12 + day.month - 1 + offset
    return date(index // 12, index % 12 + 1, 1)


def dates(start, end):
    # start входит в список дат. end — граница, с которой начинается следующий период.
    return [start + timedelta(days=offset) for offset in range((end - start).days)]


def synthetic_history(days):
    # days — даты за нужный период. Для каждой даты возвращаем строку с итогом покупок.
    history = purchase_history()
    rows = []
    for day in days:
        purchases = history.for_day(day)
        rows.append(DailySales(
            day,
            sum(purchase.quantity for purchase in purchases),
            sum(purchase.revenue_kopecks for purchase in purchases),
            len(purchases),
        ))
    return rows


# 2. Входы нейросети. Для каждого дня считаем тренд и календарные циклы.
def calendar_features(days):
    rows = []
    for day in days:
        days_in_year = 366 if calendar.isleap(day.year) else 365
        annual = math.tau * (day.timetuple().tm_yday - 1) / days_in_year
        weekly = math.tau * day.weekday() / 7
        rows.append([
            (day - date(2020, 1, 1)).days / 365.25,                  # Линейный тренд.
            math.sin(annual), math.cos(annual),                      # Годовой цикл.
            math.sin(2 * annual), math.cos(2 * annual),              # Дополнительная сезонность внутри года.
            math.sin(weekly), math.cos(weekly), float(day.day >= 25),
        ])
    return np.asarray(rows, dtype=float)


# 3. ELM. Скрытый слой фиксирован, подбираем веса только для двух выходов.
CALENDAR_FEATURE_COUNT = 8
HIDDEN_NEURONS = 24
RIDGE_PENALTY = 0.2  # Штраф за слишком большие веса при обучении выходов.
OUTPUT_FEATURE_COUNT = 1 + CALENDAR_FEATURE_COUNT + HIDDEN_NEURONS
WEIGHT_SHAPES = {
    "hidden_weights": (CALENDAR_FEATURE_COUNT - 1, HIDDEN_NEURONS),
    "hidden_bias": (HIDDEN_NEURONS,),
    "quantity_weights": (OUTPUT_FEATURE_COUNT,),
    "price_weights": (OUTPUT_FEATURE_COUNT,),
}


class SalesNetwork:
    def _network_inputs(self, calendar_inputs):
        # Нейроны комбинируют циклы. Время сразу подаём на выход, чтобы продолжить тренд.
        # [:, 1:] берёт все строки и пропускает первый столбец с линейным трендом.
        seasonal_inputs = calendar_inputs[:, 1:]
        hidden = np.tanh(seasonal_inputs @ self.hidden_weights + self.hidden_bias)
        return np.column_stack([np.ones(len(calendar_inputs)), calendar_inputs, hidden])

    def _fit_output(self, inputs, targets):
        # targets — известные ответы за обучающие дни, например количество проданных пластинок.
        # Логарифм сжимает большие значения. Веса находим решением линейной системы.
        penalty = np.eye(inputs.shape[1]) * RIDGE_PENALTY
        penalty[0, 0] = 0  # Свободный коэффициент не штрафуем.
        left = inputs.T @ inputs + penalty
        right = inputs.T @ np.log1p(targets)
        return np.linalg.solve(left, right)

    def fit(self, history):
        # history — список итогов по дням. Из него сеть учит отдельно количество и среднюю цену.
        calendar_inputs = calendar_features([row.day for row in history])
        seasonal_feature_count = calendar_inputs.shape[1] - 1
        rng = np.random.default_rng(SEED)
        self.hidden_weights = rng.normal(0, 0.4, (seasonal_feature_count, HIDDEN_NEURONS))
        self.hidden_bias = rng.normal(0, 0.2, HIDDEN_NEURONS)
        inputs = self._network_inputs(calendar_inputs)
        quantities = np.asarray([row.units for row in history])
        self.quantity_weights = self._fit_output(inputs, quantities)

        # Дни без продаж учитываются в количестве. Средней цены для них нет.
        sold = quantities > 0
        prices = np.asarray([row.revenue_kopecks / (100 * row.units) for row in history if row.units > 0])
        self.price_weights = self._fit_output(inputs[sold], prices) if sold.any() else np.zeros(inputs.shape[1])
        return self

    def predict(self, days):
        # days — даты для расчёта. На каждую дату возвращаем прогноз количества и выручки.
        days = tuple(days)
        if not days:
            return []
        inputs = self._network_inputs(calendar_features(days))
        # Обратное преобразование: из логарифмов получаем экземпляры и рубли.
        units = np.expm1(np.clip(inputs @ self.quantity_weights, 0, 20))
        prices = np.expm1(np.clip(inputs @ self.price_weights, 0, 20))
        rows = []
        for day, quantity, price in zip(days, units, prices):
            count = round(float(quantity))
            price_kopecks = round(float(price) * 100)
            rows.append(DailySales(day, count, count * price_kopecks))
        return rows


# 4. Таблицы админ-панели. Складываем выручку в целых копейках.
def aggregate(rows, period_format):
    # rows — дневные итоги. Формат "%Y-%m" группирует их по месяцам, "%Y" — по годам.
    grouped = defaultdict(list)
    for row in rows:
        grouped[row.day.strftime(period_format)].append(row)
    return [
        {"period": period, "units": sum(row.units for row in group),
         "revenue": sum(row.revenue_kopecks for row in group) / 100, "days": len(group)}
        for period, group in sorted(grouped.items())
    ]


def period_tables(rows):
    return {
        "days": [row.as_response() for row in rows],
        "months": aggregate(rows, "%Y-%m"),
        "years": aggregate(rows, "%Y"),
    }


# 5. Обучаем модель или восстанавливаем веса и историю для нужного месяца.
@dataclass(frozen=True)
class FittedForecast:
    network: SalesNetwork
    history: list[DailySales]
    seed_purchases: int
    units_mae: float
    revenue_mae: float

    def serialize(self):
        return {
            "weights": serialize_weights(self.network, WEIGHT_SHAPES),
            "history": [[row.units, row.revenue_kopecks, row.orders] for row in self.history],
            "seed_purchases": self.seed_purchases,
            "units_mae": self.units_mae,
            "revenue_mae": self.revenue_mae,
        }

    @classmethod
    def restore(cls, data, history_days):
        totals = data["history"]
        if len(totals) != len(history_days) or any(
            not isinstance(row, list) or len(row) != 3 or any(type(value) is not int or value < 0 for value in row)
            for row in totals
        ):
            raise ValueError("Invalid forecast history")
        seed_purchases = data["seed_purchases"]
        units_mae, revenue_mae = data["units_mae"], data["revenue_mae"]
        if type(seed_purchases) is not int or seed_purchases < 0 or not all(
            math.isfinite(value) and value >= 0 for value in (units_mae, revenue_mae)
        ):
            raise ValueError("Invalid forecast statistics")
        history = [DailySales(day, *row) for day, row in zip(history_days, totals)]
        network = restore_weights(SalesNetwork(), data["weights"], WEIGHT_SHAPES)
        return cls(network, history, seed_purchases, units_mae, revenue_mae)


def train_forecast(history_days):
    history = synthetic_history(history_days)
    train, validation = history[:-VALIDATION_DAYS], history[-VALIDATION_DAYS:]

    # Учим проверочную модель на ранних днях. MAE — средняя абсолютная ошибка за день.
    predicted_validation = SalesNetwork().fit(train).predict([row.day for row in validation])
    pairs = list(zip(validation, predicted_validation))
    units_mae = np.mean([abs(actual.units - predicted.units) for actual, predicted in pairs])
    revenue_mae = np.mean([abs(actual.revenue_kopecks - predicted.revenue_kopecks) for actual, predicted in pairs]) / 100

    return FittedForecast(
        SalesNetwork().fit(history), history, len(purchase_history().orders),
        round(float(units_mae), 2), round(float(revenue_mae), 2),
    )


_forecast_lock = Lock()


def build_forecast(month):
    # month — дата строкой, например "2026-11-01". Прогноз начинается с первого числа этого месяца.
    start = date.fromisoformat(month).replace(day=1)
    with _forecast_lock:
        result = _build_forecast(start, model_directory())
    if trace_enabled():
        forecast_trace(result)
    return result


@lru_cache(maxsize=2)
def _build_forecast(start, directory):
    history_days = dates(month_shift(start, -HISTORY_MONTHS), start)
    path = directory / f"forecast-{start:%Y-%m}.json"
    signature = f"{model_signature(__file__)}:{start.isoformat()}"
    fitted = load_model(path, signature, lambda data: FittedForecast.restore(data, history_days))
    if fitted is None:
        fitted = train_forecast(history_days)
        save_model(path, signature, fitted.serialize())

    history = fitted.history
    future_days = dates(start, month_shift(start, FORECAST_MONTHS))
    future = fitted.network.predict(future_days)
    history_tables, forecast_tables = period_tables(history), period_tables(future)
    return {
        "dataSource": "SYNTHETIC",
        "dataset": DATASET,
        "seedPurchases": fitted.seed_purchases,
        "historyPurchases": sum(row.orders for row in history),
        "asOfMonth": start.isoformat(),
        "timeZone": MOSCOW.tzname(None),
        "currency": "RUB",
        "historyStart": history[0].day.isoformat(),
        "historyEnd": history[-1].day.isoformat(),
        "forecastStart": future[0].day.isoformat(),
        "forecastEnd": future[-1].day.isoformat(),
        "nextMonth": forecast_tables["months"][1],
        "history": history_tables,
        "forecast": forecast_tables,
        "model": {
            "name": f"ELM: {HIDDEN_NEURONS} tanh-нейрона + линейный тренд",
            "trainingDays": len(history) - VALIDATION_DAYS,
            "validationDays": VALIDATION_DAYS,
            "finalTrainingDays": len(history),
            "unitsMae": fitted.units_mae,
            "revenueMae": fitted.revenue_mae,
        },
    }


def forecast_now():
    return build_forecast(datetime.now(MOSCOW).date().replace(day=1).isoformat())
