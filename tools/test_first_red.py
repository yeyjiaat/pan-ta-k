import unittest
from backtest_pullback import Bar, simulate
from evaluate_first_red import stock_signals


class FirstRedTest(unittest.TestCase):
    def test_only_first_red_after_cross_and_before_next_positive(self):
        hist = [1] * 35 + [-1, -2, -1, 0, -1, 1, 0, -1, -1, 1]
        bars = [Bar(str(i), 10, 11, 9, 10, {35: 200, 36: 201, 37: 201, 39: 101, 42: 200, 43: 201}.get(i, 100)) for i in range(len(hist))]
        next_day = {b.day: c.day for b,c in zip(bars, bars[1:])}
        self.assertEqual(stock_signals(bars, hist, next_day)[0], {"37", "44"})
        self.assertEqual(stock_signals(bars, hist, next_day, first_only=False)[0], {"36", "37", "40", "43", "44"})

    def test_wait_after_purchase_then_sell_on_next_open(self):
        bars = [Bar(str(i), c, c+1, c-1, c, 100) for i,c in enumerate([10,10,9.7,9.5,9.4])]
        for age, day in [(0, "2"), (1, "4")]:
            deals, _, _ = simulate("stock", bars, "1", "4", take_profit=None, stop_loss=None,
                                   max_hold=None, buy_days={"1"}, close_exits={"1":"缩量","3":"缩量"},
                                   close_exit_min_age=age)
            self.assertEqual(deals[0][2], day)
