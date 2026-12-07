import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from backtest_pullback import Bar, simulate
from strategy_archive import write_archive


class StrategyArchiveTest(unittest.TestCase):
    def test_journal_includes_the_final_open_buy_and_prices_of_real_fills(self):
        bars = [Bar(str(i).zfill(4), c, c, c, c, 100)
                for i, c in enumerate([90] * 57 + [105, 103, 100, 100])]
        fills = []
        deals, _, pending = simulate("000001", bars, "0060", "0060", fills=fills)
        self.assertEqual((len(deals), pending), (0, 1))
        self.assertEqual([t["side"] for t in fills], ["BUY"])
        self.assertGreater(fills[0]["shares"], 0)
        bars.append(Bar("0061", 100, 102, 99, 101, 100))
        fills = []
        deals, _, pending = simulate("000001", bars, "0060", "0061", fills=fills)
        self.assertEqual((len(deals), pending), (1, 0))
        self.assertEqual([t["side"] for t in fills], ["BUY", "SELL"])
        self.assertEqual(fills[1]["price"], deals[0][4])
        self.assertEqual(fills[1]["returnPct"], deals[0][-1] * 100)
        self.assertEqual(fills[0]["shares"], fills[1]["shares"])

    def test_identical_reruns_reuse_an_immutable_archive(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            stock = {"000001": {"trades": [], "candles": []}}
            first = write_archive(directory, {"closed": 0}, stock)
            self.assertEqual(first, write_archive(directory, {"closed": 0}, stock))
            self.assertEqual([first], list(directory.iterdir()))
            self.assertNotEqual(first, write_archive(directory, {"closed": 1}, stock))
            with zipfile.ZipFile(first) as archive:
                self.assertEqual(json.loads(archive.read("summary.json"))["closed"], 0)
                self.assertEqual(json.loads(archive.read("000001.json")), stock["000001"])
