"""固定深回调买点，只在开发期选择四倍盈亏比卖点，再复核冻结的参数。"""
import argparse
import csv
from decimal import Decimal
from itertools import product
from pathlib import Path

from backtest_pullback import OUTPUT, load_pool, report
from evaluate_leaders import dip_signals, research_windows, score

DISCOUNT = Decimal(".03")


def historical_windows(pool, cache_2017, cache_2012, cache_2008):
    windows = research_windows(pool, cache_2017, cache_2012)
    if cache_2008:
        early = load_pool(cache_2008, allow_empty=True)
        if not any("2008" <= b.day < "2011" for bars in early.values() for b in bars):
            parser.error("缓存没有覆盖 2008–2010 年")
        windows.append((early, "2008-01-01", "2010-12-31", "2008–10额外检验"))
    if cache_2012:
        year = load_pool(cache_2012, allow_empty=True)
        if any(b.day.startswith("2011") for bars in year.values() for b in bars):
            if cache_2008:
                year = {code: [b for b in early[code] if b.day < "2011"] + [b for b in bars if b.day >= "2011"]
                        for code, bars in year.items()}
            windows.append((year, "2011-01-01", "2011-12-31", "2011单年检验"))
    return windows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-2017", type=Path)
    parser.add_argument("--cache-2012", type=Path)
    parser.add_argument("--cache-2008", type=Path, help="2008–2010 年行情及此前预热日线")
    args = parser.parse_args()
    pool = load_pool()
    dates = dip_signals(pool, .04)
    results = []
    for stop, target, hold in product(map(Decimal, (".02", ".025", ".03")),
                                      map(Decimal, (".20", ".30", ".40")), (40, 80)):
        net, ratio, ulcer, underwater, count = score(pool, dates, DISCOUNT, target, hold, stop_loss=stop)
        results.append((stop, target, hold, net, ratio, ulcer, underwater, count))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with (OUTPUT / "四倍目标开发期.csv").open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["止损","止盈","最长持仓","组合净收益%","盈亏比","日回撤均方根%","最长回撤交易日","平仓数"])
        writer.writerows(results)
    qualified = [r for r in results if r[4] is not None and r[4] > 4 and r[3] > 5 and r[7] >= 100]
    if not qualified:
        print("开发期没有同时达标的候选")
        return
    # 对达标者优先比较日回撤均方根，再比较回撤持续时间；不按胜率排名。
    stop, target, hold, *_ = min(qualified, key=lambda r: (r[5], r[6], -r[4]))
    print("开发期达标组数", len(qualified), "止损", stop, "止盈", target, "最长持仓", hold)
    # 第二轮固定退出规则，开发期删去五笔最大盈利后仍需满足盈亏比门槛。
    entries = []
    for decline in (.02, .04, .06, .08):
        signals = dip_signals(pool, decline)
        for discount in map(Decimal, (".02", ".03", ".04", ".05")):
            metrics = score(pool, signals, discount, target, hold, stop_loss=stop, stress_test=True)
            entries.append((decline, discount, *metrics))
    with (OUTPUT / "四倍目标买点开发期.csv").open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["五日跌幅","折让","组合净收益%","盈亏比","日回撤均方根%","最长回撤交易日","平仓","去前五盈利盈亏比"])
        writer.writerows(entries)
    robust = [r for r in entries if r[2] > 5 and r[7] is not None and r[7] > 4 and r[6] >= 100]
    rules = [("深回调", .04, DISCOUNT)]
    if robust:
        decline, discount, *_ = min(robust, key=lambda r: (r[4], r[5], -r[7]))
        if (decline, discount) != (.04, DISCOUNT):
            rules.append(("买点复核", decline, discount))
        fast = min(robust, key=lambda r: (r[5], r[4], -r[7]))
        if all((fast[0], fast[1]) != (d, price) for _, d, price in rules):
            rules.append(("回撤恢复优先", fast[0], fast[1]))
    windows = historical_windows(pool, args.cache_2017, args.cache_2012, args.cache_2008)
    for bars, start, end, label in windows:
        for variant, decline, discount in rules:
            name = f"四倍目标·{variant}·{label}·盈{target:.0%}损{stop:.1%}·最长{hold}根"
            report(bars, start, end, name, discount, target, stop_loss=stop, max_hold=hold,
                   volume_exit=True, buy_dates=dip_signals(bars, decline), include_payoff=True, curve=True)



if __name__ == "__main__":
    main()
