import unittest
from datetime import date, timedelta
from decimal import Decimal
from backtest_pullback import Bar, COST, buy_order, entry_signal, exit_order, reaches_target, simulate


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

    def test_simulation_uses_configured_exit_levels_and_gap_price(self):
        bars = [Bar(str(i), 100, 100, 100, 100, 100) for i in range(2)]
        for high, low, opening, expected in [(105, 99, 100, (104, "止盈")),
                                             (105, 96, 100, (97.5, "止损")),
                                             (97, 94, 95, (95, "开盘止损"))]:
            last = Bar("2", opening, high, low, opening, 100)
            trades, _, _ = simulate("000001", bars + [last], "1", "2", take_profit=Decimal(".04"),
                                    stop_loss=Decimal(".025"), buy_days={"1"})
            self.assertEqual(trades[0][4:6], expected)

    def test_volume_exit_waits_for_next_tradable_open(self):
        bars = [Bar(str(i).zfill(2), 100, 101, 99, 100, 100) for i in range(5)]
        bars += [Bar("05", 100, 101, 96, 97, 150),
                 Bar("06", 86, 88, 85, 87, 100), Bar("07", 88, 90, 85, 89, 100)]
        def run(series):
            return simulate("000001", series, "05", "07", buy_days={"05"}, volume_exit=True)[0]
        self.assertEqual(run(bars[:6]), [])
        self.assertEqual(run(bars)[0][2:6], ("07", 100, 88, "放量下跌后开盘卖出"))
        bars[5] = Bar("05", 100, 101, 96, 97, 149)
        self.assertEqual(run(bars)[0][5], "开盘止损")

    def test_end_of_window_does_not_invent_a_sale(self):
        bars = [Bar(str(i).zfill(4), c, c, c, c, 100)
                for i, c in enumerate([90] * 57 + [105, 103, 100, 100])]
        trades, _, pending = simulate("000001", bars, "0060", "0060")
        self.assertEqual((trades, pending), ([], 1))

    def test_inclusive_win_rate_uses_completed_trades(self):
        self.assertTrue(reaches_target(8, 10))
        self.assertFalse(reaches_target(79999, 100000))
        self.assertFalse(reaches_target(0, 0))

    def test_limit_order_requires_fill_and_uses_actual_entry_price(self):
        discount = Decimal("0.02")
        self.assertIsNone(buy_order(Bar("0060", 100, 101, 98, 99, 100), 100, discount))
        self.assertEqual(buy_order(Bar("0060", 97, 101, 96, 99, 100), 100, discount), 97)
        bars = [Bar(str(i).zfill(4), c, c, c, c, 100)
                for i, c in enumerate([90] * 57 + [105, 103, 100])]
        bars.extend([Bar("0060", 100, 101, 97, 99, 100), Bar("0061", 98, 99, 97, 99, 100)])
        trades, _, pending = simulate("000001", bars, "0060", "0061", discount, Decimal("0.01"))
        self.assertEqual(pending, 0)
        self.assertEqual(trades[0][1:6], ("0060", "0061", 98, 98.98, "止盈"))
        self.assertAlmostEqual(trades[0][-1], 98.98*(1-COST)/(98*(1+COST))-1)

class PositionSizingTest(unittest.TestCase):
    def test_cash_reserve_and_net_equity_include_open_lot(self):
        bars = [Bar(str(i), c, c, c, c, 100) for i, c in enumerate([100, 100, 99])]
        fills = []
        trades, marks, pending = simulate("000001", bars, "1", "2", buy_days={"1"},
                                         position_fraction=.25, fills=fills)
        self.assertEqual((trades, pending, fills[0]["shares"]), ([], 1, 2400))
        self.assertAlmostEqual(marks["2"], 1_000_000 - 2400 * 100 * (1 + COST) + 2400 * 99)
