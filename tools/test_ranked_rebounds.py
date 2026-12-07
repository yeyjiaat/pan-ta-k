import unittest
from dataclasses import replace
from evaluate_ranked_rebounds import Trial, rank_trials, rebound_days
from backtest_pullback import Bar


class RankedReboundTest(unittest.TestCase):
    def test_ranking_uses_completed_day_and_applies_next_session(self):
        pool = {}
        for code in range(25):
            closes = [100] * 5 + [90 if code == 0 else 99, 120]
            pool[str(code)] = [Bar(str(i), c, c + 1, c - 4, c, 100) for i, c in enumerate(closes)]
        before = rebound_days(pool, 5, .75)
        self.assertEqual(before["0"], {"6"})
        pool["1"][-1] = Bar("6", 80, 80, 80, 80, 0)
        self.assertEqual(rebound_days(pool, 5, .75), before)
        self.assertEqual(rebound_days(pool, 5, .75, True)["0"], set())

    def test_qualifying_return_and_payoff_before_win_rate(self):
        good = Trial(5, .5, .03, .5, 6, 2, 5, 110, .2)
        lucky = replace(good, net=1, ratio=2, win_rate=.9)
        excluded = replace(good, drawdown=3.1)
        self.assertEqual([t for t,_ in rank_trials([lucky, excluded, good])], [good, lucky])
