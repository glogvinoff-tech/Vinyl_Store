import copy
import json
import os
import sys
import threading
import unittest
from datetime import datetime, timezone
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import UUID

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from recommendations import Recommender, promotion_title, recommendation_examples
from server import RecommendationServer, validate_request
from synthetic_data import MOSCOW, seed_orders


def setUpModule():
    directory = unittest.enterModuleContext(TemporaryDirectory())
    unittest.enterModuleContext(patch.dict(os.environ, {"RECOMMENDER_MODEL_DIR": directory}))


def catalog():
    return [
        {"id": str(UUID(int=1000 + index)), "genre": ["Rock", "Jazz", "Pop", "Electronic"][index % 4],
         "price": 2000 + index * 200, "stock": 10, "discountPercent": 20 if index % 3 == 0 else 0}
        for index in range(24)
    ]


class RecommendationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.recommender = Recommender()

    def test_learns_on_profiles_held_out_of_training(self):
        train, validation = recommendation_examples()
        train_profiles = {row.profile_id for row in train}
        validation_profiles = {row.profile_id for row in validation}
        self.assertTrue(train_profiles.isdisjoint(validation_profiles))
        self.assertEqual(train_profiles | validation_profiles, {row.profile_id for row in seed_orders()})
        self.assertEqual((len(train), len(validation)), (12315, 3525))
        self.assertEqual(sum(row.quantity > 0 for row in train + validation), 5280)
        self.assertTrue(any(row.quantity == 0 for row in train))
        self.assertTrue(any(row.quantity > 1 for row in train))
        self.assertTrue(any(len(row.tastes) > 1 for row in train))

        training_quantities = np.array([row.quantity for row in train])
        validation_quantities = np.array([row.quantity for row in validation])
        baseline_probability = np.average(training_quantities > 0, weights=np.maximum(1, training_quantities))
        baseline_losses = np.where(validation_quantities > 0,
                                   -np.log(baseline_probability), -np.log1p(-baseline_probability))
        baseline_loss = np.average(baseline_losses, weights=np.maximum(1, validation_quantities))
        stats = self.recommender.recommend(catalog())["training"]
        self.assertEqual(stats["trainingExamples"], len(train))
        self.assertEqual(stats["validationExamples"], len(validation))
        self.assertEqual(stats["seedPurchases"], len(seed_orders()))
        self.assertLess(stats["validationLoss"], baseline_loss - 0.08)

    def test_new_records_tastes_stock_and_cache(self):
        records = catalog()
        original = copy.deepcopy(records)
        now = datetime(2026, 11, 23, 19, tzinfo=MOSCOW)
        rock = self.recommender.recommend(records, ["Rock"], now=now)
        jazz = self.recommender.recommend(records, ["Jazz"], now=now)
        by_id = {record["id"]: record for record in records}
        self.assertEqual(by_id[rock["items"][0]["recordId"]]["genre"], "Rock")
        self.assertEqual(by_id[jazz["items"][0]["recordId"]]["genre"], "Jazz")
        self.assertEqual(records, original)
        self.assertEqual(len(self.recommender.recommend(records, now=now)["items"]), 3)
        self.assertTrue(all(by_id[p["recordId"]]["discountPercent"] > 0 for p in rock["promotion"]["items"]))

        cached = self.recommender._trained
        records[0]["stock"] = 0
        records[1]["discountPercent"] = 10
        records[1]["price"] = 6500
        updated = self.recommender.recommend(records, ["Rock"], limit=12, now=now)
        self.assertIs(self.recommender._trained, cached)
        self.assertNotIn(records[0]["id"], [pick["recordId"] for pick in updated["items"]])
        self.assertEqual(self.recommender.recommend([])["items"], [])
        for record in records:
            record["stock"] = 0
        self.assertEqual(self.recommender.recommend(records)["items"], [])

    def test_moscow_time_changes_scores(self):
        day = datetime(2028, 2, 29, 1, tzinfo=MOSCOW)
        first = self.recommender.recommend(catalog(), now=day)
        second = self.recommender.recommend(catalog(), now=day.replace(hour=19))
        following_month = self.recommender.recommend(catalog(), now=day.replace(month=3, day=1))
        self.assertNotEqual(first["items"], second["items"])
        self.assertNotEqual(first["items"], following_month["items"])
        result = self.recommender.recommend(catalog(), now=datetime(2026, 11, 25, 21, 30, tzinfo=timezone.utc))
        self.assertTrue(result["generatedAt"].startswith("2026-11-26T00:30"))
        self.assertEqual(result["promotion"]["title"], "Находки конца месяца")
        self.assertEqual(promotion_title(datetime(2026, 12, 25)), "Пластинки к Новому году")

    def test_saved_weights_are_used_by_a_new_recommender(self):
        now = datetime(2026, 11, 23, 19, tzinfo=MOSCOW)
        with TemporaryDirectory() as directory, patch.dict(os.environ, {"RECOMMENDER_MODEL_DIR": directory}):
            path = Path(directory) / "recommendations.json"
            first = Recommender().recommend(catalog(), ["Rock"], now=now)
            original = path.read_bytes()
            with patch("recommendations.train_recommendations", side_effect=AssertionError("Unexpected training")):
                self.assertEqual(Recommender().recommend(catalog(), ["Rock"], now=now), first)
                self.assertEqual(path.read_bytes(), original)

            damaged = json.loads(original)
            damaged["model"]["weights"]["input_weights"] = [[0]]
            path.write_text(json.dumps(damaged), encoding="utf-8")
            self.assertEqual(Recommender().recommend(catalog(), ["Rock"], now=now), first)
            self.assertEqual(path.read_bytes(), original)

    def test_trace_lists_only_returned_albums_once_with_their_scores_and_reasons(self):
        rock, jazz, pop, electronic = catalog()[:4]
        rock.update(name="Rock album", artist="Rock artist")
        jazz.update(name="Sold out", stock=0)
        pop.update(name="Unselected")
        electronic.update(name="Discounted album")
        now = datetime(2026, 11, 23, 19, tzinfo=MOSCOW)
        with patch.dict(os.environ, {"RECOMMENDER_TRACE": "1"}), self.assertLogs("spin.models", "INFO") as logs:
            result = self.recommender.recommend([rock, jazz, pop, electronic], ["Rock"], limit=1, now=now)
        self.assertEqual(result["items"][0]["recordId"], rock["id"])
        rock_score = result["items"][0]["score"]
        deal_scores = {pick["recordId"]: pick["score"] for pick in result["promotion"]["items"]}
        self.assertEqual(logs.output[0].splitlines(), [
            "INFO:spin.models:[ИИ: рекомендации]",
            f"Rock artist — Rock album | score={rock_score:.6f} | Совпадает с выбранным жанром. Действующая скидка.",
            f"Discounted album | score={deal_scores[electronic['id']]:.6f} | Попробуйте новое звучание. Действующая скидка.",
        ])


class HttpTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = RecommendationServer(("127.0.0.1", 0))
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def test_both_http_models_use_the_same_v12_source(self):
        with urlopen(self.url + "/health") as response:
            self.assertEqual(json.load(response)["status"], "ok")
        request = Request(self.url + "/recommend", json.dumps({
            "records": catalog(), "genres": ["Rock"], "limit": 2,
            "history": [{"recordId": catalog()[0]["id"], "quantity": 10000}],
        }).encode(), {"Content-Type": "application/json"})
        with urlopen(request) as response:
            recommendations = json.load(response)
        with urlopen(self.url + "/forecast") as response:
            forecast = json.load(response)
        self.assertEqual(len(recommendations["items"]), 2)
        self.assertEqual(recommendations["dataSource"], "SYNTHETIC")
        self.assertEqual(recommendations["training"]["realEvents"], 0)
        self.assertEqual(recommendations["training"]["dataset"], forecast["dataset"])
        self.assertEqual(recommendations["training"]["seedPurchases"], forecast["seedPurchases"])

    def test_bad_payload_is_rejected(self):
        for payload in [{}, {"records": [], "limit": 13}, {"records": catalog(), "genres": ["x"] * 9}]:
            with self.subTest(payload=payload), self.assertRaises(HTTPError) as error:
                urlopen(Request(self.url + "/recommend", json.dumps(payload).encode()))
            self.assertEqual(error.exception.code, 400)
            error.exception.close()
        for field, value in [("price", float("nan")), ("stock", -1), ("discountPercent", 100), ("id", "bad-id")]:
            records = catalog()
            records[0][field] = value
            with self.assertRaises(ValueError):
                validate_request({"records": records})


if __name__ == "__main__":
    unittest.main()
