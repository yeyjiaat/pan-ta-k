import unittest

from backtest_pullback import curve_stats
from evaluate_leaders import select


class EquityCurveTest(unittest.TestCase):
    def test_unrecovered_drawdown_and_flat_peak_days(self):
        curve = curve_stats({"01": 0, "02": -10, "03": 10, "04": 0, "05": -5, "06": 0}, 100)
        self.assertEqual(curve["underwaterDays"], 2)
        self.assertAlmostEqual(curve["ulcerPct"], (150 / 6) ** .5)
        self.assertEqual(curve["equityCurve"][-1], ["06", -5.0])

    def test_smoother_qualified_curve_has_priority(self):
        smooth = (10, 0, .12, 20, 8, 2.2, 1, 20, 100)
        rough = (20, 0, .12, 20, 20, 3.2, 6, 10, 300)
        small = (10, 0, .12, 20, 2, 4.0, .5, 8, 100)
        self.assertEqual(select([rough, small, smooth]), smooth)
