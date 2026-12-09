"""MACD 由正翻负后，比较首根与全部量超昨日的红柱。"""
import argparse
from pathlib import Path

from backtest_pullback import OUTPUT, load_pool, report
from evaluate_fourfold import historical_windows
from evaluate_macd_volume import histogram


def stock_signals(bars, values, following, *, first_only=True):
    buys = set()
    sells = {}
    was_positive = waiting = False
    for i, (bar, hist) in enumerate(zip(bars, values)):
        if i and 0 < bar.volume < bars[i-1].volume and bar.close > bars[i-1].close:
            sells[bar.day] = "缩量上涨确认后开盘卖出"
        if first_only:
            if hist > 0:
                was_positive, waiting = True, False
            elif hist < 0 and was_positive:
                # 翻负当根只开启观察，从下一根起找本轮首个合格红柱。
                was_positive, waiting = False, True
                continue
            if not waiting:
                continue
        if i and hist < 0 and bar.close >= bar.opening and bar.volume > bars[i-1].volume:
            waiting = False
            if i >= 34 and bar.day in following:
                buys.add(following[bar.day])
    return buys, sells


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for year in (2008, 2012, 2017):
        parser.add_argument(f"--cache-{year}", type=Path)
    args = parser.parse_args()
    windows = historical_windows(load_pool(), args.cache_2017, args.cache_2012, args.cache_2008)
    if args.cache_2008:
        windows.append((load_pool(args.cache_2008, allow_empty=True), "2007-05-01", "2007-12-31", "2007年5–12月"))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for pool, start, end, period in windows:
        sessions = sorted({b.day for bars in pool.values() for b in bars})
        following = dict(zip(sessions, sessions[1:]))
        for first_only, rule in [(True, "翻负首红"), (False, "负值任一红柱")]:
            entries, exits = {}, {}
            for code, bars in pool.items():
                entries[code], exits[code] = stock_signals(bars, histogram(bars), following, first_only=first_only)
            for age, label in [(1, "买入次日起观察"), (0, "买入当日起观察")]:
                report(pool, start, end, f"{rule}量超昨·{period}·{label}", take_profit=None, stop_loss=None,
                       max_hold=None, position_fraction=.75, buy_dates=entries, close_exits=exits,
                       close_exit_min_age=age, exit_label="缩量上涨后开盘卖出", include_payoff=True, curve=True,
                       strategy_name=f"MACD {rule}量超昨")


if __name__ == "__main__":
    main()
