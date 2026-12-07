"""按用户圈选形态回测：缩量守底买入，放量反弹后开盘卖出。"""
import argparse
from decimal import Decimal
from pathlib import Path
from statistics import mean

from backtest_pullback import OUTPUT, load_pool, report
from evaluate_fourfold import historical_windows
from evaluate_macd_volume import histogram


def pattern_signals(pool):
    sessions = sorted({b.day for bars in pool.values() for b in bars})
    following = dict(zip(sessions, sessions[1:]))
    entries, exits = {}, {}
    for code, bars in pool.items():
        buys, sells = set(), {}
        hist = histogram(bars)
        for i in range(34, len(bars)):
            b = bars[i]
            previous = bars[i-5:i]
            avg_volume = mean(x.volume for x in previous)
            if min(x.volume for x in previous) <= 0 or not b.volume:
                continue
            # 次日开盘前已知：连续两根负柱收窄，价格仍在下行 MA20 下方，缩量且守住前低。
            if (hist[i-2] < hist[i-1] < hist[i] < 0
                    and b.close < mean(x.close for x in bars[i-19:i+1]) and b.close < bars[i-20].close
                    and b.volume < avg_volume and b.low > min(x.low for x in previous)
                    and b.day in following):
                buys.add(following[b.day])
            # 收盘时确认放量阳线从下方收复 MA5，下一可卖开盘才能执行。
            if (b.close > b.opening and b.volume >= 1.5 * avg_volume
                    and bars[i-1].close <= mean(x.close for x in previous)
                    and b.close > mean(x.close for x in bars[i-4:i+1])):
                sells[b.day] = "放量阳线收复MA5后开盘卖出"
        entries[code], exits[code] = buys, sells
    return entries, exits


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for year in (2008, 2012, 2017):
        parser.add_argument(f"--cache-{year}", type=Path)
    args = parser.parse_args()
    windows = historical_windows(load_pool(), args.cache_2017, args.cache_2012, args.cache_2008)
    if args.cache_2008:
        windows.append((load_pool(args.cache_2008, allow_empty=True), "2007-05-01", "2007-12-31", "2007年5–12月"))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for pool, start, end, label in windows:
        entries, exits = pattern_signals(pool)
        report(pool, start, end, f"缩量守底·{label}", take_profit=None, stop_loss=Decimal(".02"),
               max_hold=None, position_fraction=.75, buy_dates=entries, close_exits=exits,
               include_payoff=True, curve=True, strategy_name="缩量守底与放量反弹")


if __name__ == "__main__":
    main()
