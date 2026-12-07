import unittest

from backtest_pullback import Bar
from replay_breadth import buy_dates


class BreadthTest(unittest.TestCase):
    def test_order_uses_only_prior_sessions_and_enough_stocks(self):
        def stock():
            return [Bar(str(i).zfill(4), c, c + 3, c - 3, c, 100)
                    for i, c in enumerate([100] * 20 + [99, 101])]
        pool = {str(i): stock() for i in range(25)}
        for volatile in (False, True):
            days = buy_dates(pool, volatile)
            self.assertIn("0021", days["1"])
            self.assertNotIn("0020", days["1"])
            pool["1"][-1] = Bar("0021", 91, 150, 80, 90, 1)
            self.assertEqual(days, buy_dates(pool, volatile))
        del pool["24"]
        self.assertFalse(buy_dates(pool, False)["1"])
