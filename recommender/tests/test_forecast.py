import os
import sys
import unittest
from datetime import date
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from forecast import SalesNetwork, _build_forecast, build_forecast, dates, month_shift, synthetic_history
from synthetic_data import purchase_history, seed_orders


def setUpModule():
    directory = unittest.enterModuleContext(TemporaryDirectory())
    unittest.enterModuleContext(patch.dict(os.environ, {"RECOMMENDER_MODEL_DIR": directory}))


class ForecastTests(unittest.TestCase):
    def test_sql_snapshot_preserves_original_paid_orders(self):
        self.assertEqual(len(seed_orders()), 197)
        history = purchase_history()
        self.assertEqual(sum(map(len, history.saved_by_day.values())), 14930)
        for day in history.originals_by_day:
            seeds = [row for row in seed_orders() if row.occurred_at.date() == day]
            original = [purchase for purchase in history.for_day(day) if not purchase.generated]
            self.assertEqual(original, seeds)

    def test_forecast_dates_and_totals_agree(self):
        result = build_forecast("2026-11-01")
        self.assertEqual(result["nextMonth"]["period"], "2026-12")
        self.assertEqual(result["historyEnd"], "2026-10-31")
        self.assertEqual(result["forecastEnd"], "2027-11-30")
        self.assertEqual(result["dataset"], "V12")
        self.assertEqual(result["historyPurchases"], 14405)
        for kind in ["history", "forecast"]:
            section = result[kind]
            units = sum(row["units"] for row in section["days"])
            cents = sum(round(row["revenue"] * 100) for row in section["days"])
            for period in ["months", "years"]:
                self.assertEqual(units, sum(row["units"] for row in section[period]))
                self.assertEqual(cents, sum(round(row["revenue"] * 100) for row in section[period]))
                self.assertEqual(len(section["days"]), sum(row["days"] for row in section[period]))
            self.assertTrue(all(row["units"] >= 0 and row["revenue"] >= 0 for row in section["days"]))
        self.assertEqual(result["nextMonth"]["days"], 31)

    def test_leap_year_and_december_rollover(self):
        self.assertEqual(month_shift(date(2026, 12, 1), 1), date(2027, 1, 1))
        february = build_forecast("2028-01-01")["nextMonth"]
        self.assertEqual(february["period"], "2028-02")
        self.assertEqual(february["days"], 29)

    def test_history_is_stable_and_model_beats_constant_holdout(self):
        days = dates(date(2023, 11, 1), date(2026, 11, 1))
        rows = synthetic_history(days)
        self.assertEqual(rows[-30:], synthetic_history(days[-30:]))
        predictions = SalesNetwork().fit(rows[:-90]).predict(days[-90:])
        mae = np.mean([abs(predicted.units - actual.units) for predicted, actual in zip(predictions, rows[-90:])])
        baseline = np.mean([row.units for row in rows[:-90]])
        baseline_mae = np.mean([abs(row.units - baseline) for row in rows[-90:]])
        self.assertLess(mae, baseline_mae)

    def test_forecast_uses_saved_weights_and_history_after_a_restart(self):
        self.addCleanup(_build_forecast.cache_clear)
        with TemporaryDirectory() as directory, patch.dict(os.environ, {"RECOMMENDER_MODEL_DIR": directory}):
            path = Path(directory) / "forecast-2026-11.json"
            first = build_forecast("2026-11-01")
            original = path.read_bytes()
            _build_forecast.cache_clear()
            with (
                patch.object(SalesNetwork, "fit", side_effect=AssertionError("Unexpected training")),
                patch("forecast.purchase_history", side_effect=AssertionError("Unexpected database read")),
            ):
                self.assertEqual(build_forecast("2026-11-25"), first)
                self.assertEqual(path.read_bytes(), original)

            december = build_forecast("2026-12-01")
            self.assertEqual(december["nextMonth"]["period"], "2027-01")
            self.assertTrue((Path(directory) / "forecast-2026-12.json").is_file())
            with patch.dict(os.environ, {"RECOMMENDER_TRACE": "1"}), self.assertLogs("spin.models", "INFO") as logs:
                self.assertEqual(build_forecast("2026-12-01"), december)
            month = december["nextMonth"]
            self.assertEqual(logs.output, [
                f"INFO:spin.models:[ИИ: прогноз продаж] 2027-01 — {month['units']} шт., {month['revenue']:.2f} ₽",
            ])


if __name__ == "__main__":
    unittest.main()
