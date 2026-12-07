import unittest
from datetime import date, timedelta
from backtest_pullback import Bar, COST, entry_signal, exit_order, simulate


class ExecutionTest(unittest.TestCase):
    def test_no_exit_on_entry_day_and_stop_first_when_both_prices_trade(self):
        bar = Bar("2025-01-06", 100, 107, 90, 102, 100)
        self.assertIsNone(exit_order(bar, 100, 0))
        self.assertEqual(exit_order(bar, 100, 1), (95.5, "止损"))
        gap = Bar(bar.day, 93, 96, 92, 95, 100)
        self.assertEqual(exit_order(gap, 100, 1), (93, "开盘止损"))

    def test_uses_only_known_closes_and_charges_both_sides(self):
        closes = [90] * 57 + [105, 103, 100]
        start = date(2024, 10, 1)
        bars = [Bar((start + timedelta(days=i)).isoformat(), c, c, c, c, 100)
                for i, c in enumerate(closes)]
        self.assertTrue(entry_signal(bars, len(bars)))
        bars.extend([Bar("2025-01-02", 100, 120, 93, 98, 100),
                     Bar("2025-01-03", 100, 102, 99, 101, 100)])
        trades, _, pending = simulate("000001", bars, "2025-01-01", "2025-01-03")
        self.assertEqual((len(trades), pending), (1, 0))
        self.assertEqual(trades[0][1:6], ("2025-01-02", "2025-01-03", 100, 101.5, "止盈"))
        self.assertAlmostEqual(trades[0][-1], 101.5*(1-COST)/(100*(1+COST))-1)

    def test_end_of_window_does_not_invent_a_sale(self):
        bars = [Bar(str(i).zfill(4), c, c, c, c, 100)
                for i, c in enumerate([90] * 57 + [105, 103, 100, 100])]
        trades, _, pending = simulate("000001", bars, "0060", "0060")
        self.assertEqual((trades, pending), ([], 1))
