"""回测下跌趋势中负 MACD 柱回升且放量后的次日开盘买入。"""
import argparse
from decimal import Decimal
from pathlib import Path

from backtest_pullback import OUTPUT, load_pool, report
from evaluate_fourfold import historical_windows


def histogram(bars):
    if not bars:
        return []
    # 与前端图表相同，EMA 以首根收盘价初始化，柱值为两倍 DIF 与 DEA 的差。
    fast = slow = bars[0].close
    dea = 0
    values = []
    for bar in bars:
        fast += (bar.close - fast) * 2 / 13
        slow += (bar.close - slow) * 2 / 27
        dif = fast - slow
        dea += (dif - dea) * 2 / 10
        values.append(2 * (dif - dea))
    return values


def buy_dates(pool):
    sessions = sorted({b.day for bars in pool.values() for b in bars})
    following = dict(zip(sessions, sessions[1:]))
    signals = {}
    for code, bars in pool.items():
        values = histogram(bars)
        dates = set()
        for i in range(34, len(bars)):
            bar = bars[i]
            if not values[i-1] < values[i] < 0 or bar.day not in following:
                continue
            previous_volumes = [b.volume for b in bars[i-5:i]]
            if min(previous_volumes) <= 0 or bar.volume * 10 < 3 * sum(previous_volumes):
                continue
            # 相邻两日 MA20 共享 19 根，今日收盘低于移出的收盘即代表均线下行。
            if bar.close < bars[i-20].close and bar.close * 20 < sum(b.close for b in bars[i-19:i+1]):
                dates.add(following[bar.day])
        signals[code] = dates
    return signals


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for year in (2008, 2012, 2017):
        parser.add_argument(f"--cache-{year}", type=Path)
    args = parser.parse_args()
    pool = load_pool()
    windows = historical_windows(pool, args.cache_2017, args.cache_2012, args.cache_2008)
    if args.cache_2008:
        windows.append((load_pool(args.cache_2008, allow_empty=True), "2007-05-01", "2007-12-31", "2007年5–12月"))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for bars, start, end, period in windows:
        report(bars, start, end, f"负柱回升放量·{period}", take_profit=Decimal(".05"),
               stop_loss=Decimal(".02"), max_hold=None, position_fraction=.75, buy_dates=buy_dates(bars),
               include_payoff=True, curve=True, strategy_name="MACD 放量买入")


if __name__ == "__main__":
    main()
