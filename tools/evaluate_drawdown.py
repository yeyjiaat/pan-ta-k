"""开发期筛选仓位、市况限制，逐区间核验扣费净收益和日收盘最大回撤。"""
import argparse
import csv
from collections import defaultdict
from decimal import Decimal
from itertools import product
from pathlib import Path
from statistics import mean

from backtest_pullback import OUTPUT, START_CASH, load_pool, payoff_ratio, report, simulate
from evaluate_fourfold import historical_windows
from evaluate_leaders import dip_signals
from evaluate_exit_levels import DEVELOP

TARGET, STOP, DISCOUNT = map(Decimal, (".30", ".02", ".03"))


def eligible_dates(pool, lookback, mode):
    original = dip_signals(pool, .04)
    if mode == "全部":
        return original
    breadth = defaultdict(list)
    sessions = sorted({b.day for bars in pool.values() for b in bars})
    for bars in pool.values():
        for i in range(lookback - 1, len(bars)):
            if bars[i].volume > 0:
                breadth[bars[i].day].append(bars[i].close >= mean(b.close for b in bars[i+1-lookback:i+1]))
    allowed = set()
    for previous, day in zip(sessions, sessions[1:]):
        readings = breadth[previous]
        if len(readings) < 15:
            continue
        fraction = mean(readings)
        if (mode == "偏强" and fraction >= .5) or (mode == "超跌" and fraction <= .25):
            allowed.add(day)
    return {code: dates & allowed for code, dates in original.items()}


def measure(pool, signals, fraction, start, end, *, target=TARGET, stop=STOP, hold=40,
            discount=DISCOUNT, with_win_rate=False):
    changes = defaultdict(float)
    outcomes = []
    for code, bars in pool.items():
        trades, marks, _ = simulate(code, bars, start, end, discount, target, stop_loss=stop, volume_exit=True,
                                    max_hold=hold, buy_days=signals[code], position_fraction=fraction)
        outcomes.extend(t[-1] for t in trades)
        last = START_CASH
        for day, marked in marks.items():
            changes[day] += marked - last
            last = marked
    capital = START_CASH * len(pool)
    peak = equity = capital
    worst = 0
    for day in sorted(changes):
        equity += changes[day]
        peak = max(peak, equity)
        worst = max(worst, 100 * (1 - equity / peak))
    result = (100 * (equity / capital - 1), worst, payoff_ratio(outcomes), len(outcomes))
    if with_win_rate:
        return (*result, mean(r > 0 for r in outcomes) if outcomes else 0)
    return result


def quieter_dips(pool, ceiling):
    signals = dip_signals(pool, .04)
    for code, bars in pool.items():
        # 最近 20 根已完成日线的平均振幅，以各自前收为分母。
        signals[code] = {bars[i].day for i in range(21, len(bars)) if bars[i].day in signals[code]
                         and mean((bars[j].high - bars[j].low) / bars[j-1].close
                                  for j in range(i-20, i)) <= ceiling}
    return signals


def screen_history(windows):
    history = [w for w in windows if w[3] not in ("近期", "2007年5–12月")]
    if len(history) < 2:
        return
    candidates = []
    for ceiling in (.025, .035, .045, .06):
        samples = [(bars, quieter_dips(bars, ceiling), start, end) for bars,start,end,_ in history]
        for fraction, (target,stop,hold) in product((.25,.5,.75),
                [(TARGET,STOP,40),(Decimal(".12"),Decimal(".03"),20)]):
            results = [measure(bars, dates, fraction, a, b, target=target,stop=stop,hold=hold)
                       for bars,dates,a,b in samples]
            if min(r[3] for r in results) < 10 or sum(r[3] for r in results) < 100:
                continue
            floor = min(r[0] for r in results)
            worst = max(r[1] for r in results)
            if floor > 0 and worst <= 3:
                candidates.append((ceiling, fraction, target, stop, hold, floor,
                                   min(r[2] or 0 for r in results), worst))
    if not candidates:
        print("逐段筛查没有候选满足正收益和回撤上限")
        return
    chosen = max(candidates, key=lambda r: (r[6] > 4, r[5], r[6]))
    print("逐段筛查入围", len(candidates), "锁定", chosen)
    ceiling,fraction,target,stop,hold = chosen[:5]
    for bars,start,end,label in windows:
        name = f"低振幅回调·{label}·振幅≤{ceiling:.1%}·单股资金{fraction:.0%}"
        report(bars,start,end,name,DISCOUNT,target,stop_loss=stop,volume_exit=True,max_hold=hold,
               buy_dates=quieter_dips(bars,ceiling),include_payoff=True,curve=True,position_fraction=fraction)


def check_market_rules(windows, regimes):
    history = [w for w in windows if w[3] not in ("近期", "2007年5–12月")]
    if len(history) < 2:
        return
    passing = []
    for lookback, mode in regimes:
        tests = [(bars, eligible_dates(bars, lookback, mode), a, b) for bars,a,b,_ in history]
        for fraction in (.25, .5, .75, 1):
            results = [measure(bars, dates, fraction, a, b) for bars,dates,a,b in tests]
            if all(net > 0 and dd <= 3 and count >= 10 for net,dd,ratio,count in results):
                passing.append((min(r[0] for r in results),lookback,mode,fraction))
    if not passing:
        print("市况与仓位的逐段筛查没有合格组合")
        return
    _,lookback,mode,fraction = max(passing)
    for bars,a,b,label in windows:
        name = f"分段风控·{label}·{lookback or ''}{mode}·单股资金{fraction:.0%}"
        report(bars,a,b,name,DISCOUNT,TARGET,stop_loss=STOP,volume_exit=True,max_hold=40,
               buy_dates=eligible_dates(bars,lookback,mode),include_payoff=True,curve=True,position_fraction=fraction)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for year in (2008, 2012, 2017):
        parser.add_argument(f"--cache-{year}", type=Path)
    args = parser.parse_args()
    pool = load_pool()
    rows = []
    regimes = [(0, "全部"), *product((20, 60), ("偏强", "超跌"))]
    for lookback, mode in regimes:
        dates = eligible_dates(pool, lookback, mode)
        for fraction in (.25, .5, .75, 1):
            net, dd, ratio, count = measure(pool, dates, fraction, *DEVELOP)
            # 两个开发子段分别以相同本金重新开始，同时检查正收益。
            floor = min(measure(pool, dates, fraction, a, b)[0] for a,b in
                        [(DEVELOP[0],"2022-12-31"), ("2023-01-01",DEVELOP[1])])
            rows.append((lookback, mode, fraction, net, dd, ratio, count, floor))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with (OUTPUT / "回撤控制开发期.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["均线", "市场", "单股使用比例", "净收益%", "最大回撤%", "盈亏比", "平仓", "较弱子段净收益%"])
        writer.writerows(rows)
    passed = [r for r in rows if r[3] > 0 and r[4] <= 3 and r[5] is not None and r[6] >= 100 and r[7] > 0]
    if not passed:
        print("没有通过开发期硬条件的候选")
        return
    chosen = max(passed, key=lambda r: (r[3] > 5 and r[5] > 4, r[7], r[3]))
    lookback, mode, fraction = chosen[:3]
    print("通过开发硬条件", len(passed), "锁定", chosen)
    windows = historical_windows(pool, args.cache_2017, args.cache_2012, args.cache_2008)
    if args.cache_2008:
        early = load_pool(args.cache_2008, allow_empty=True)
        if any(b.day.startswith("2007") for bars in early.values() for b in bars):
            windows.append((early,"2007-05-01","2007-12-31","2007年5–12月"))
    for bars,start,end,label in windows:
        name = f"回撤控制·{label}·{lookback or ''}{mode}·单股资金{fraction:.0%}"
        report(bars,start,end,name,DISCOUNT,TARGET,stop_loss=STOP,volume_exit=True,max_hold=40,
               buy_dates=eligible_dates(bars,lookback,mode),include_payoff=True,curve=True,position_fraction=fraction)
    screen_history(windows)
    check_market_rules(windows, regimes)


if __name__ == "__main__":
    main()
