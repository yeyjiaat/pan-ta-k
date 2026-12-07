"""运行普跌反弹卖点对照实验，只用开发期挑选候选。"""
import argparse
import csv
from dataclasses import dataclass
from decimal import Decimal
from itertools import product
from pathlib import Path

from backtest_pullback import END, OUTPUT, SPLIT, START_CASH, load_pool, report, simulate
from replay_breadth import buy_dates

DEVELOP = ("2020-01-01", "2024-12-31")
DISCOUNT = Decimal("0.03")


@dataclass(frozen=True)
class Result:
    target: Decimal
    stop: Decimal
    wins: int
    closed: int
    portfolio_return: float

    @property
    def win_rate(self):
        return self.wins / self.closed if self.closed else 0


def evaluate(pool, signals, target, stop):
    wins = closed = 0
    equity = 0.0
    for code, bars in pool.items():
        trades, marks, _ = simulate(code, bars, *DEVELOP, DISCOUNT, target,
                                    stop_loss=stop, buy_days=signals[code])
        wins += sum(t[-1] > 0 for t in trades)
        closed += len(trades)
        # 每只股票独立一份资金，期末持仓按最后可用收盘价估值。
        equity += next(reversed(marks.values())) if marks else START_CASH
    return Result(target, stop, wins, closed, equity / (START_CASH * len(pool)) - 1)


def select(results):
    enough = [r for r in results if r.closed >= 100]
    if not enough:
        raise ValueError("开发期各组平仓均不足 100 笔，无法筛选")
    qualified = [r for r in enough if r.wins * 5 > r.closed * 4 and r.portfolio_return > 0]
    best_return = max(enough, key=lambda r: (r.portfolio_return, r.win_rate))
    if qualified:
        best_rate = max(qualified, key=lambda r: (r.portfolio_return, r.win_rate))
    else:
        best_rate = max(enough, key=lambda r: (r.win_rate, r.portfolio_return))
        print("开发期没有同时超过 80% 胜率且组合盈利的候选，胜率组仅供对照。")
    if best_return == best_rate:
        return [("胜率与收益优先", best_rate)]
    return [("胜率优先", best_rate), ("收益优先", best_return)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-2017", type=Path, help="含 2017–2019 年及预热日线的缓存")
    parser.add_argument("--cache-2012", type=Path, help="含 2012–2015 年及预热日线的缓存")
    args = parser.parse_args()
    pool = load_pool()
    signals = buy_dates(pool, False)
    targets = map(Decimal, (".005", ".01", ".02", ".04"))
    stops = map(Decimal, (".025", ".035", ".04", ".05"))
    results = [evaluate(pool, signals, target, stop) for target, stop in product(targets, stops)]
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with (OUTPUT / "卖点对照开发期.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["止盈比例", "止损比例", "盈利", "平仓", "胜率", "组合收益率"])
        for r in results:
            writer.writerow([r.target, r.stop, r.wins, r.closed, r.win_rate, r.portfolio_return])
    selected = select(results)
    windows = [(pool, signals, *DEVELOP, "开发期"), (pool, signals, SPLIT, END, "近期复核")]
    for path, start, end, label in [(args.cache_2017, "2017-01-01", "2019-12-31", "2017–19复核"),
                                    (args.cache_2012, "2012-01-01", "2015-12-31", "2012–15复核")]:
        if path:
            older = load_pool(path, allow_empty=True)
            if not any(start <= b.day <= end for bars in older.values() for b in bars):
                parser.error(f"{path} 没有覆盖 {label} 区间")
            windows.append((older, buy_dates(older, False), start, end, label))
    for label, r in selected:
        print(label, "止盈", f"{r.target:.1%}", "止损", f"{r.stop:.1%}")
        for bars, dates, start, end, period in windows:
            name = f"卖点对照·{label}·{period}（盈{r.target:.1%} 损{r.stop:.1%}）"
            report(bars, start, end, name, DISCOUNT, r.target, stop_loss=r.stop, buy_dates=dates)


if __name__ == "__main__":
    main()
