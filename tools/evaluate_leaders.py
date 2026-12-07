"""按逐笔盈亏比和组合回撤筛选强势股回调规则，按日期锁定开发期。"""
import argparse
import csv
from collections import defaultdict
from decimal import Decimal
from itertools import product
from pathlib import Path
from statistics import mean

from backtest_pullback import END, OUTPUT, SPLIT, START_CASH, curve_stats, load_pool, payoff_ratio, report, simulate
from evaluate_exit_levels import DEVELOP
from replay_breadth import buy_dates


def leader_signals(pool, size):
    rankings = defaultdict(list)
    sessions = sorted({bar.day for bars in pool.values() for bar in bars})
    following = dict(zip(sessions, sessions[1:]))
    signals = {code: set() for code in pool}
    for code, bars in pool.items():
        for i in range(63, len(bars)):
            b = bars[i]
            if not b.volume:
                continue
            momentum = b.close / bars[i-63].close - 1
            pullback = b.close < bars[i-1].close and b.close > mean(x.close for x in bars[i-59:i+1])
            rankings[b.day].append((momentum, code, pullback))
    for day, stocks in rankings.items():
        # 排名仅使用信号日已收盘的股票。信号只在股票池的下一交易日有效。
        if day in following and len(stocks) >= 25:
            for gain, code, pullback in sorted(stocks, reverse=True)[:size]:
                if gain > 0 and pullback:
                    signals[code].add(following[day])
    return signals


def dip_signals(pool, decline):
    # 个股近五根已经下跌，前一日也收低，再按昨收折价挂买单。
    return {code: {bars[i].day for i in range(6, len(bars))
                   if bars[i-1].close < bars[i-2].close
                   and bars[i-1].close <= bars[i-6].close * (1 - decline)}
            for code, bars in pool.items()}


def score(pool, signals, discount, target, hold, *, stop_loss=Decimal(".03"), stress_test=False):
    changes = defaultdict(float)
    returns = []
    for code, bars in pool.items():
        deals, marks, _ = simulate(code, bars, *DEVELOP, discount, target, stop_loss=stop_loss,
                                   volume_exit=True, max_hold=hold, buy_days=signals[code])
        returns.extend(t[-1] for t in deals)
        last = START_CASH
        for day, amount in marks.items():
            changes[day] += amount - last
            last = amount
    stats = curve_stats(changes, START_CASH * len(pool))
    result = (stats["equityCurve"][-1][1], payoff_ratio(returns), stats["ulcerPct"], stats["underwaterDays"], len(returns))
    if stress_test:
        gains = sorted((r for r in returns if r > 0), reverse=True)
        losses = [r for r in returns if r < 0]
        return (*result, payoff_ratio(gains[5:] + losses))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-2017", type=Path)
    parser.add_argument("--cache-2012", type=Path)
    args = parser.parse_args()
    pool = load_pool()
    rows = []
    for size in (10, 20):
        signals = leader_signals(pool, size)
        for discount, target, hold in product(map(Decimal, ("0", ".01")), map(Decimal, (".12", ".20")), (20, 40)):
            rows.append((size, discount, target, hold, *score(pool, signals, discount, target, hold)))
    dip_rows = []
    for decline in (0, .04):
        signals = dip_signals(pool, decline)
        for disc, tp in product(map(Decimal, (".03", ".05", ".07")), map(Decimal, (".12", ".20"))):
            dip_rows.append((decline, disc, tp, 20, *score(pool, signals, disc, tp, 20)))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with (OUTPUT / "强势回调开发期.csv").open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["排名上限","折让","止盈","持仓上限","组合净收益%","盈亏比","回撤均方根%","最长回撤交易日","平仓"])
        writer.writerows(rows)
    with (OUTPUT / "深回调开发期.csv").open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["五日跌幅下限","折让","止盈","持仓上限","组合净收益%","盈亏比","回撤均方根%","最长回撤交易日","平仓"])
        writer.writerows(dip_rows)
    dip = select(dip_rows)
    print("深回调候选", dip)
    chosen = select(rows)
    print("强势回调候选", chosen)
    size, discount, target, hold = chosen[:4]
    windows = research_windows(pool, args.cache_2017, args.cache_2012)
    for bars,start,end,label in windows:
        report(bars,start,end,f"强势回调·{label}·前{size}·最长{hold}根",discount,target,
               stop_loss=Decimal(".03"),volume_exit=True,max_hold=hold,buy_dates=leader_signals(bars,size),
               include_payoff=True,curve=True)
        decline, disc, tp, duration = dip[:4]
        report(bars,start,end,f"深回调·{label}·五日跌幅≥{decline:.0%}·最长{duration}根",disc,tp,
               stop_loss=Decimal(".03"),volume_exit=True,max_hold=duration,buy_dates=dip_signals(bars, decline),
               include_payoff=True,curve=True)
        report(bars,start,end,f"普跌回调曲线对照·{label}",Decimal(".03"),Decimal(".12"),
               stop_loss=Decimal(".03"),volume_exit=True,buy_dates=buy_dates(bars,False),include_payoff=True,curve=True)


def research_windows(pool, cache_2017, cache_2012):
    windows = [(pool, *DEVELOP, "开发期"), (pool, SPLIT, END, "近期")]
    for path, start, end, label in [(cache_2017,"2017-01-01","2019-12-31","2017–19"),
                                    (cache_2012,"2012-01-01","2015-12-31","2012–15")]:
        if path:
            older = load_pool(path, allow_empty=True)
            if not any(start <= b.day <= end for bars in older.values() for b in bars):
                parser.error(f"行情没有覆盖 {label}")
            windows.append((older,start,end,label))
    if cache_2017 and cache_2012:
        # 2016 年此前只作预热，本轮锁定规则后单独回放，拼接 2015 年用于指标预热。
        recent_older = windows[-2][0]
        early_older = windows[-1][0]
        check = {code: [b for b in early_older[code] if b.day < "2016"]
                       + [b for b in recent_older[code] if "2016" <= b.day < "2017"] for code in pool}
        if any(b.day.startswith("2016") for bars in check.values() for b in bars):
            windows.append((check, "2016-01-01", "2016-12-31", "2016单年检验"))
    return windows


def select(rows):
    supported = [r for r in rows if r[8] >= 100 and r[5] is not None]
    if not supported:
        raise ValueError("没有足够的开发期平仓样本")
    passed = [r for r in supported if r[4] > 5 and r[5] >= 2]
    # 达标后按每日回撤均方根、连续低于前高的天数排序。胜率不参与筛选。
    chosen = min(passed, key=lambda r: (r[6], r[7], -r[5])) if passed else max(supported, key=lambda r: (r[5]>=2, r[4]))
    return chosen


if __name__ == "__main__":
    main()
