"""普跌反弹买点，按组合收益与逐笔盈亏比评估 3% 止损和放量退出。"""
import argparse
import csv
from decimal import Decimal
from itertools import product
from pathlib import Path

from backtest_pullback import END, OUTPUT, SPLIT, START_CASH, load_pool, payoff_ratio, report, simulate
from evaluate_exit_levels import DEVELOP, DISCOUNT
from replay_breadth import buy_dates


def measure(pool, dates, target, stop, volume):
    equity = 0
    returns = []
    for code, bars in pool.items():
        deals, marks, _ = simulate(code, bars, *DEVELOP, DISCOUNT, target, stop_loss=stop,
                                   volume_exit=volume, buy_days=dates[code])
        returns.extend(t[-1] for t in deals)
        equity += next(reversed(marks.values())) if marks else START_CASH
    return equity / (len(pool) * START_CASH) - 1, payoff_ratio(returns), len(returns)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-2017", type=Path)
    parser.add_argument("--cache-2012", type=Path)
    args = parser.parse_args()
    pool = load_pool()
    dates = buy_dates(pool, False)
    # 仅在开发期选止盈点。对选定止盈固定对照 5% / 3% 与放量开关。
    stops = [Decimal(".03"), Decimal(".05")]
    targets = [Decimal(t) for t in (".02", ".05", ".08", ".12")]
    table = []
    for target, stop, volume in product(targets, stops, (False, True)):
        net, ratio, count = measure(pool, dates, target, stop, volume)
        table.append((target, stop, volume, net, ratio, count))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with (OUTPUT / "量价止损开发期.csv").open("w", encoding="utf-8-sig", newline="") as file:
        writer = csv.writer(file)
        writer.writerow(["止盈", "止损", "放量卖出", "组合净收益率", "逐笔盈亏比", "平仓数"])
        writer.writerows(table)
    candidates = [r for r in table if r[1] == stops[0] and r[2] and r[4] is not None and r[5] >= 100]
    if not candidates:
        print("3% 加放量组没有足够样本")
        return
    qualified = [r for r in candidates if r[3] > .05 and r[4] >= 2]
    chosen = max(qualified or candidates, key=lambda r: (r[3], r[4]))
    target = chosen[0]
    print("锁定止盈", target, "开发期同时达标", bool(qualified))
    windows = [(pool, dates, *DEVELOP, "开发期"), (pool, dates, SPLIT, END, "近期")]
    for path, start, end, label in [(args.cache_2017, "2017-01-01", "2019-12-31", "2017–19"),
                                    (args.cache_2012, "2012-01-01", "2015-12-31", "2012–15")]:
        if path:
            older = load_pool(path, allow_empty=True)
            if not any(start <= b.day <= end for bars in older.values() for b in bars):
                parser.error(f"{path} 没有覆盖 {label}")
            windows.append((older, buy_dates(older, False), start, end, label))
    for bars, signals, start, end, period in windows:
        for stop, volume in product(stops, (False, True)):
            rule = "含放量退出" if volume else "固定止损"
            name = f"量价止损·{period}·盈{target:.0%}损{stop:.0%}·{rule}"
            report(bars, start, end, name, DISCOUNT, target, stop_loss=stop,
                   volume_exit=volume, buy_dates=signals, include_payoff=True)


if __name__ == "__main__":
    main()
