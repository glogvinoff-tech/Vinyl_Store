"""Общие учебные покупки для рекомендаций и прогноза продаж."""
import math
from collections import defaultdict
from dataclasses import dataclass, replace
from datetime import datetime, time, timedelta, timezone
from functools import lru_cache

import numpy as np

from v12_data import read_rows


MOSCOW = timezone(timedelta(hours=3), name="Europe/Moscow")
DATASET = "V12"
SEED = 23112026  # Стартовое число генератора. С ним получаем те же данные при повторном запуске.
# Генератор дополняет историю прогноза за пределами сохранённых дат V12.1.
VOLUME_MULTIPLIER = 24  # Во сколько раз увеличиваем среднее число заказов в день.
ANNUAL_DEMAND_GROWTH = 0.07  # Темп роста числа заказов за год.
ANNUAL_PRICE_GROWTH = 0.03   # Темп роста цен за год.
# Эти три числа задают прибавку к спросу зимой, в выходные и с 25-го числа.
WINTER_DEMAND_BOOST = 0.28
WEEKEND_DEMAND_BOOST = 0.18
MONTH_END_DEMAND_BOOST = 0.08
PRICE_VARIATION = (0.94, 1.06)  # Цена может случайно отклониться на 6% в обе стороны.
DEMO_DISCOUNT_SHARE = 0.4      # Примерно 40% сгенерированных покупок получают скидку.
DEMO_DISCOUNTS = (10, 15, 20, 25, 30)  # Возможные скидки в процентах.


@dataclass(frozen=True)
class Purchase:
    order_id: str  # Код исходного заказа V12, в том числе у покупок, созданных по его образцу.
    profile_id: int
    record_id: str
    genre: str
    catalog_price_kopecks: int  # Цена одной пластинки по учебному каталогу.
    occurred_at: datetime
    quantity: int
    revenue_kopecks: int  # Сумма всей покупки с учётом количества.
    discount_percent: int = 0
    generated: bool = False


def moscow_timestamp(value):
    # PostgreSQL возвращает datetime, SQLite при отдельном запуске возвращает строку.
    moment = datetime.fromisoformat(value) if isinstance(value, str) else value
    return moment.astimezone(MOSCOW)


@lru_cache(maxsize=1)
def seed_orders():
    rows = read_rows("""
        SELECT order_id, profile_id, record_id, genre, catalog_price_kopecks, occurred_at, quantity, revenue_kopecks
        FROM ml_v12_seed_order
        ORDER BY occurred_at, order_id
    """)
    return tuple(
        Purchase(order_id, profile, record, genre, price, moscow_timestamp(moment), quantity, revenue)
        for order_id, profile, record, genre, price, moment, quantity, revenue in rows
    )


class PurchaseHistory:
    """Расширяет V12 по дням, сохраняя связи профиля, пластинки, цены и количества."""

    def __init__(self, orders, saved_rows):
        # orders — исходные покупки V12 в порядке дат, от старых к новым.
        self.orders = tuple(orders)
        first = self.orders[0].occurred_at.date()
        last = self.orders[-1].occurred_at.date()
        span_days = (last - first).days + 1
        self.reference_day = first + timedelta(days=span_days // 2)
        self.mean_orders_per_day = len(self.orders) / span_days * VOLUME_MULTIPLIER
        self.originals_by_day = defaultdict(list)
        for order in self.orders:
            self.originals_by_day[order.occurred_at.date()].append(order)

        seeds = {order.order_id: order for order in self.orders}
        self.saved_by_day = defaultdict(list)
        for order_id, moment, revenue, discount, generated in saved_rows:
            occurred_at = moscow_timestamp(moment)
            self.saved_by_day[occurred_at.date()].append(replace(
                seeds[order_id], occurred_at=occurred_at, revenue_kopecks=revenue,
                discount_percent=discount, generated=bool(generated)
            ))
        self.saved_start = min(self.saved_by_day)
        self.saved_end = max(self.saved_by_day)

    def for_day(self, day):
        # day — дата без времени. Возвращаем список всех учебных покупок за этот день.
        if self.saved_start <= day <= self.saved_end:
            return list(self.saved_by_day.get(day, ()))
        return self._generate_day(day)

    def _generate_day(self, day):
        # Seed привязан к дате. Один и тот же день совпадает в любых окнах истории.
        rng = np.random.default_rng(SEED + day.toordinal())
        years = (day - self.reference_day).days / 365.25
        winter = math.cos(math.tau * (day.month - 1 + (day.day - 1) / 31) / 12)
        demand = ANNUAL_DEMAND_GROWTH * years + WINTER_DEMAND_BOOST * winter
        demand += WEEKEND_DEMAND_BOOST * (day.weekday() >= 5) + MONTH_END_DEMAND_BOOST * (day.day >= 25)
        # poisson(среднее) выбирает целое число заказов со случайным разбросом вокруг среднего.
        order_count = int(rng.poisson(self.mean_orders_per_day * math.exp(demand)))

        purchases = list(self.originals_by_day.get(day, ()))
        # Исходные оплаченные строки остаются на своих датах с исходной выручкой.
        # Остальные покупки моделируем по примерам V12, с небольшим разбросом цен.
        additional_orders = max(0, order_count - len(purchases))
        for _ in range(additional_orders):
            order = self.orders[int(rng.integers(len(self.orders)))]
            # integers(-2, 3) выбирает сдвиг от −2 до +2 часов.
            # Остаток от деления удерживает час в пределах суток, от 0 до 23.
            hour = (order.occurred_at.hour + int(rng.integers(-2, 3))) % 24
            occurred_at = datetime.combine(day, time(hour, int(rng.integers(60))), MOSCOW)
            discount = int(rng.choice(DEMO_DISCOUNTS)) if rng.random() < DEMO_DISCOUNT_SHARE else 0
            price_adjustment = math.exp(ANNUAL_PRICE_GROWTH * years) * rng.uniform(*PRICE_VARIATION)
            revenue = round(order.revenue_kopecks * price_adjustment * (1 - discount / 100))
            purchases.append(replace(
                order, occurred_at=occurred_at, revenue_kopecks=revenue, discount_percent=discount, generated=True
            ))
        return sorted(purchases, key=lambda purchase: purchase.occurred_at)


@lru_cache(maxsize=1)
def purchase_history():
    return PurchaseHistory(seed_orders(), read_rows("""
        SELECT order_id, occurred_at, revenue_kopecks, discount_percent, generated
        FROM ml_v12_purchase
        ORDER BY purchase_id
    """))
