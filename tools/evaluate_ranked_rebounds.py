"""固定 50 股内比较回调确认条件，按收益、盈亏比和胜率的百分位选参。"""
import argparse
import csv
from collections import defaultdict
from dataclasses import dataclass
from decimal import Decimal
from itertools import product
from pathlib import Path

from backtest_pullback import OUTPUT, load_pool, report
from evaluate_drawdown import measure, TARGET, STOP
from evaluate_exit_levels import DEVELOP
from evaluate_fourfold import historical_windows


def rebound_days(pool, bottom, recovery, weak=False):
    sessions = sorted({bar.day for bars in pool.values() for bar in bars})
    next_session = dict(zip(sessions, sessions[1:]))
    rankings = defaultdict(list)
    for code, bars in pool.items():
        for i in range(5, len(bars)):
            bar = bars[i]
            if bar.volume > 0:
                change = bar.close / bars[i-5].close - 1
                spread = bar.high - bar.low
                distance = bar.high - bar.close if weak else bar.close - bar.low
                confirmed = spread > 0 and distance >= recovery * spread
                rankings[bar.day].append((change, code, confirmed))
    signals = {code: set() for code in pool}
    for day, rows in rankings.items():
        if day not in next_session or len(rows) < 25:
            continue
        # 仅用前一日完整行情排名，次日挂单；无成交或收盘封板的平价日不触发。
        for change, code, confirmed in sorted(rows)[:bottom]:
            if change <= -.04 and confirmed:
                signals[code].add(next_session[day])
    return signals


@dataclass(frozen=True)
class Trial:
    bottom: int
    recovery: float
    discount: Decimal
    size: float
    net: float
    drawdown: float
    ratio: float
    count: int
    win_rate: float


def rank_trials(trials):
    eligible = [t for t in trials if t.count >= 100 and t.net > 0 and t.drawdown <= 3 and t.ratio is not None]
    def percentile(t, field):
        values = [getattr(other, field) for other in eligible]
        value = getattr(t, field)
        return (sum(x < value for x in values) + .5 * values.count(value)) / len(values)
    def score(t):
        return .45 * percentile(t, "net") + .45 * percentile(t, "ratio") + .10 * percentile(t, "win_rate")
    return sorted(((t, score(t)) for t in eligible),
                  key=lambda row: (row[0].net > 5 and row[0].ratio > 4, row[1], -row[0].drawdown), reverse=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for year in (2008, 2012, 2017):
        parser.add_argument(f"--cache-{year}", type=Path)
    args = parser.parse_args()
    pool = load_pool()
    windows = historical_windows(pool, args.cache_2017, args.cache_2012, args.cache_2008)
    if args.cache_2008:
        windows.append((load_pool(args.cache_2008, allow_empty=True), "2007-05-01", "2007-12-31", "2007年5–12月"))
    for weak in (False, True):
        train(pool, windows, weak)


def train(pool, windows, weak):
    strategy = "低位折价" if weak else "回调确认"
    trials = []
    for bottom, recovery in product((5, 10, 15), (.25, .50, .75)):
        dates = rebound_days(pool, bottom, recovery, weak)
        for disc, size in product(map(Decimal, (".02", ".03", ".04")), (.25, .50, .75)):
            metrics = measure(pool, dates, size, *DEVELOP, discount=disc, with_win_rate=True)
            trials.append(Trial(bottom, recovery, disc, size, *metrics))
    ranked = rank_trials(trials)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    scores = dict(ranked)
    with (OUTPUT / (strategy + "候选.csv")).open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["跌幅排名","收盘位置","挂单折让","单股资金比例","净收益%","最大回撤%","盈亏比","平仓","胜率","入围评分"])
        for t in trials:
            writer.writerow([*vars(t).values(), scores.get(t)])
    if not ranked:
        print("开发期没有满足正收益、回撤和样本要求的组合")
        return
    chosen, score = ranked[0]
    print("入围", len(ranked), "选定", chosen, "评分", score)
    for bars, start, end, label in windows:
        name = f"{strategy}·{label}·跌幅前{chosen.bottom}·单股资金{chosen.size:.0%}"
        report(bars, start, end, name, chosen.discount, TARGET, stop_loss=STOP, volume_exit=True, max_hold=40,
               buy_dates=rebound_days(bars, chosen.bottom, chosen.recovery, weak), include_payoff=True,
               curve=True, position_fraction=chosen.size)


if __name__ == "__main__":
    main()
