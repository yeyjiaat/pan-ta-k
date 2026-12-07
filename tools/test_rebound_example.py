import unittest
from decimal import Decimal
from backtest_pullback import Bar, simulate


class CloseExitTest(unittest.TestCase):
    def test_exit_confirmed_at_close_executes_at_next_open_even_after_a_suspension(self):
        bars = [Bar(str(i), c, c + 1, c - 1, c, v) for i, (c, v) in enumerate(
            [(100, 100), (100, 100), (108, 200), (108, 0), (106, 100)])]
        deals, _, _ = simulate("stock", bars, "1", "4", take_profit=None, max_hold=None,
                               stop_loss=Decimal(".02"), buy_days={"1"}, close_exits={"2": "反弹卖出"})
        self.assertEqual(deals[0][1:6], ("1", "4", 100, 106, "反弹卖出"))
