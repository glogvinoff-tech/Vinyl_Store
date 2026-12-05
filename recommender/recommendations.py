"""Музыкальный помощник SPIN. Учебные показы → признаки → обучение → подборка."""
import math
from collections import Counter
from dataclasses import dataclass
from datetime import datetime
from functools import lru_cache
from threading import Lock

import numpy as np

from model_storage import load_model, model_directory, model_signature, restore_weights, save_model, serialize_weights
from model_trace import recommendation_trace, trace_enabled
from synthetic_data import DATASET, MOSCOW, SEED, moscow_timestamp, seed_orders
from v12_data import read_rows


# 1. Учебные показы, сохранённые в V12.1
@dataclass(frozen=True)
class CatalogItem:
    record_id: str
    genre: str
    price: float  # Цена одной пластинки в рублях.
    discount_percent: int = 0


@dataclass(frozen=True)
class TrainingExample:
    profile_id: int
    record: CatalogItem
    tastes: frozenset[str]
    occurred_at: datetime
    quantity: int  # Ноль означает, что пластинку показали, но её не купили.


@lru_cache(maxsize=1)
def recommendation_examples():
    rows = read_rows("""
        SELECT profile_id, record_id, genre, price_kopecks, discount_percent, occurred_at, tastes, quantity, is_validation
        FROM ml_v12_recommendation_example
        ORDER BY example_id
    """)
    training, validation = [], []
    for profile, record_id, genre, price, discount, moment, selected_genres, quantity, is_validation in rows:
        # Признак is_validation заранее разделяет учебные профили между обучением и проверкой.
        examples = validation if is_validation else training
        record = CatalogItem(record_id, genre, price / 100, discount)
        tastes = frozenset(selected_genres.split("|")) if selected_genres else frozenset()
        examples.append(TrainingExample(profile, record, tastes, moscow_timestamp(moment), quantity))
    return tuple(training), tuple(validation)


# 2. Входы нейросети. Одна функция для учебных примеров и карточек с сайта.
def record_features(record, tastes, moment, genre_popularity):
    # record — карточка, tastes — выбранные жанры, moment — дата и время показа.
    # genre_popularity — словарь с оценкой популярности каждого жанра по учебным покупкам.
    # Синус и косинус учитывают, что декабрь соседствует с январём, а 23:00 с полуночью.
    month = math.tau * (moment.month - 1 + (moment.day - 1) / 31) / 12
    weekday = math.tau * moment.weekday() / 7
    hour = math.tau * moment.hour / 24
    return [
        float(record.genre in tastes),                       # Пластинка выбранного жанра.
        float(bool(tastes)),                                 # Посетитель выбрал хотя бы один жанр.
        genre_popularity.get(record.genre, 0.0),             # Частота покупок этого жанра.
        math.log1p(record.price) / math.log1p(100_000),       # Цена в сжатом диапазоне.
        record.discount_percent / 90,
        math.sin(month), math.cos(month),
        math.sin(weekday), math.cos(weekday),
        math.sin(hour), math.cos(hour),
        float(moment.day >= 25),
    ]


def feature_matrix(examples, genre_popularity):
    # Одна строка массива соответствует одному показу, один столбец — одному признаку.
    return np.asarray([
        record_features(row.record, row.tastes, row.occurred_at, genre_popularity)
        for row in examples
    ])


# 3. Нейросеть. Один скрытый слой и одна оценка интереса от 0 до 1.
FEATURE_COUNT = 12
HIDDEN_NEURONS = 24        # Сколько нейронов обрабатывают признаки перед итоговой оценкой.
TRAINING_EPOCHS = 16       # Сколько раз сеть проходит по всей обучающей выборке.
BATCH_SIZE = 128           # Сколько показов сеть берёт за одно обновление весов.
LEARNING_RATE = 0.10       # Насколько сильно меняем веса за одно обновление в начале обучения.
LEARNING_RATE_DECAY = 0.015  # Чем больше число, тем быстрее уменьшается шаг обучения.
WEIGHT_SHAPES = {
    "input_weights": (FEATURE_COUNT, HIDDEN_NEURONS),
    "hidden_bias": (HIDDEN_NEURONS,),
    "output_weights": (HIDDEN_NEURONS,),
    "output_bias": (),
}


class RecommendationNetwork:
    def __init__(self, feature_count):
        rng = np.random.default_rng(SEED)
        self.input_weights = rng.normal(0, 1 / np.sqrt(feature_count), (feature_count, HIDDEN_NEURONS))
        self.hidden_bias = np.zeros(HIDDEN_NEURONS)
        self.output_weights = rng.normal(0, 1 / np.sqrt(HIDDEN_NEURONS), HIDDEN_NEURONS)
        self.output_bias = 0.0

    def _forward(self, features):
        # @ умножает матрицу признаков на матрицу весов. bias — добавка к сумме для каждого нейрона.
        hidden = np.tanh(features @ self.input_weights + self.hidden_bias)
        logits = np.clip(hidden @ self.output_weights + self.output_bias, -30, 30)
        return hidden, 1 / (1 + np.exp(-logits))  # Сигмоида переводит выход в диапазон от 0 до 1.

    def predict(self, features):
        _, scores = self._forward(features)
        return scores

    def fit(self, features, quantities):
        # features — числовые признаки показов.
        # quantities — количество купленных пластинок для каждого показа.
        rng = np.random.default_rng(SEED)
        targets = quantities > 0
        weights = np.maximum(1, quantities)  # Больше экземпляров означает больший вес примера.
        for epoch in range(TRAINING_EPOCHS):
            order = rng.permutation(len(features))
            rate = LEARNING_RATE / (1 + epoch * LEARNING_RATE_DECAY)
            for start in range(0, len(order), BATCH_SIZE):
                indices = order[start:start + BATCH_SIZE]
                batch = features[indices]
                hidden, scores = self._forward(batch)
                batch_weights = weights[indices]

                # Сравниваем оценки с покупками. Передаём ошибку на скрытый слой
                # через текущие веса и затем обновляем оба слоя.
                output_error = (scores - targets[indices]) * batch_weights / batch_weights.sum()
                hidden_error = output_error[:, None] * self.output_weights * (1 - hidden ** 2)
                self.output_weights -= rate * (hidden.T @ output_error)
                self.output_bias -= rate * np.sum(output_error)
                self.input_weights -= rate * (batch.T @ hidden_error)
                self.hidden_bias -= rate * hidden_error.sum(axis=0)

    def validation_loss(self, features, quantities):
        # Логарифмическая потеря сильнее штрафует уверенную ошибку.
        scores = np.clip(self.predict(features), 1e-12, 1 - 1e-12)
        losses = -np.where(quantities > 0, np.log(scores), np.log1p(-scores))
        return float(np.average(losses, weights=np.maximum(1, quantities)))


# 4. Обучаем сеть и проверяем на отложенных профилях.
def train_recommendations():
    training, validation = recommendation_examples()
    genre_counts = Counter(row.record.genre for row in training if row.quantity > 0)
    max_log_count = math.log1p(max(genre_counts.values(), default=0))
    genre_popularity = {genre: math.log1p(count) / max_log_count for genre, count in genre_counts.items()}
    train_inputs = feature_matrix(training, genre_popularity)
    train_quantities = np.asarray([row.quantity for row in training])
    validation_inputs = feature_matrix(validation, genre_popularity)
    validation_quantities = np.asarray([row.quantity for row in validation])

    feature_count = train_inputs.shape[1]
    network = RecommendationNetwork(feature_count)
    network.fit(train_inputs, train_quantities)
    return network, genre_popularity, {
        "architecture": f"{feature_count} → {HIDDEN_NEURONS} (tanh) → 1 (sigmoid)",
        "dataSource": "SYNTHETIC",
        "dataset": DATASET,
        "seedPurchases": len(seed_orders()),
        "realEvents": 0,
        "trainingExamples": len(training),
        "validationExamples": len(validation),
        "fictionalPurchases": int(np.count_nonzero(train_quantities) + np.count_nonzero(validation_quantities)),
        "fictionalUnits": int(train_quantities.sum() + validation_quantities.sum()),
        "validationLoss": network.validation_loss(validation_inputs, validation_quantities),
    }


def restore_recommendations(data):
    popularity = data["genre_popularity"]
    statistics = data["statistics"]
    if not isinstance(popularity, dict) or any(not 0 <= score <= 1 for score in popularity.values()):
        raise ValueError("Invalid genre popularity")
    if statistics["dataset"] != DATASET or not math.isfinite(statistics["validationLoss"]):
        raise ValueError("Invalid recommendation statistics")
    network = restore_weights(RecommendationNetwork(FEATURE_COUNT), data["weights"], WEIGHT_SHAPES)
    return network, popularity, statistics


# 5. Запрос сайта. Оцениваем доступные пластинки и выбираем лучшие.
class Recommender:
    def __init__(self):
        self._trained = None
        self._lock = Lock()

    def _get_model(self):
        # Первый запрос загружает веса с диска или обучает модель и сохраняет их.
        with self._lock:
            if self._trained is None:
                path = model_directory() / "recommendations.json"
                signature = model_signature(__file__)
                self._trained = load_model(path, signature, restore_recommendations)
                if self._trained is None:
                    self._trained = train_recommendations()
                    network, popularity, statistics = self._trained
                    save_model(path, signature, {
                        "weights": serialize_weights(network, WEIGHT_SHAPES),
                        "genre_popularity": popularity,
                        "statistics": statistics,
                    })
            return self._trained

    def recommend(self, records, tastes=(), limit=3, now=None):
        # records — список карточек из каталога с полями id, genre, price, discountPercent и stock.
        # tastes — выбранные жанры. Пустой список даёт ознакомительную подборку.
        # limit — сколько рекомендаций вернуть максимум.
        # now можно передать для проверки на фиксированной дате. По умолчанию берём текущее время в Москве.
        moment = (now or datetime.now(MOSCOW)).astimezone(MOSCOW)
        tastes = {genre.strip().lower() for genre in tastes if genre.strip()}
        result = {
            "items": [],
            "promotion": {"items": []},
            "generatedAt": moment.isoformat(),
            "dataSource": "SYNTHETIC",
            "training": None,
        }
        available = [
            CatalogItem(row["id"], row["genre"].strip().lower(), row["price"], row["discountPercent"])
            for row in records if row["stock"] > 0
        ]
        if not available:
            return result

        network, genre_popularity, statistics = self._get_model()
        inputs = np.asarray([record_features(record, tastes, moment, genre_popularity) for record in available])
        scores = network.predict(inputs)
        ranked = sorted(zip(available, scores), key=lambda item: (-item[1], item[0].record_id))
        discounted = [(record, score) for record, score in ranked if record.discount_percent > 0]
        result["items"] = [make_pick(record, score, tastes) for record, score in ranked[:limit]]
        result["promotion"] = {
            "title": promotion_title(moment),
            "items": [make_pick(record, score, tastes) for record, score in discounted[:3]],
        }
        result["training"] = statistics.copy()
        if trace_enabled():
            recommendation_trace(result, records)
        return result


def make_pick(record, score, tastes):
    if record.genre in tastes:
        reason = "Совпадает с выбранным жанром"
    elif tastes:
        reason = "Попробуйте новое звучание"
    else:
        reason = "Знакомство с коллекцией с учётом даты и времени"
    return {"recordId": record.record_id, "score": float(score), "reason": reason}


def promotion_title(moment):
    if moment.month == 12 and moment.day >= 20:
        return "Пластинки к Новому году"
    if moment.day >= 25:
        return "Находки конца месяца"
    if moment.weekday() >= 5:
        return "Виниловые выходные"
    if moment.hour >= 18 or moment.hour < 6:
        return "Пластинки для вечернего прослушивания"
    return "Выгодные находки дня"
