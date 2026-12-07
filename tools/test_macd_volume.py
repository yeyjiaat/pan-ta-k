import unittest
from backtest_pullback import Bar, exit_order
from evaluate_macd_volume import buy_dates, histogram
from decimal import Decimal


class MacdVolumeTest(unittest.TestCase):
    def test_chart_histogram_and_next_day_order(self):
        prices = [100] * 40 + [99, 97, 94, 91, 88, 87, 87, 87, 87]
        bars = [Bar(str(i), c, c, c, c, 150 if i == 47 else 100) for i,c in enumerate(prices)]
        hist = histogram(bars)
        self.assertAlmostEqual(hist[46], -2.9484338913295973)
        self.assertAlmostEqual(hist[47], -2.8326472778414975)
        self.assertEqual(buy_dates({"stock": bars}), {"stock": {"48"}})
        bars[47] = Bar("47", 87, 87, 87, 87, 149)
        self.assertFalse(buy_dates({"stock": bars})["stock"])

    def test_no_timed_exit(self):
        self.assertIsNone(exit_order(Bar("day", 100, 101, 99, 100, 100), 100, 50,
                                     Decimal(".05"), Decimal(".02"), None))
