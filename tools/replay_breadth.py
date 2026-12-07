"""复现两组已固定参数的限价策略，沿用原回测的交易成本、T+1 和退出规则。"""
import argparse
from collections import defaultdict
from decimal import Decimal
from pathlib import Path
from statistics import mean

from backtest_pullback import CACHE, END, OUTPUT, SPLIT, load_pool, report


def buy_dates(pool, volatile):
    declines = defaultdict(list)
    for bars in pool.values():
        for previous, bar in zip(bars, bars[1:]):
            if previous.volume > 0 and bar.volume > 0:
                declines[bar.day].append(bar.close < previous.close)
    sessions = sorted(declines)
    prior = dict(zip(sessions[1:], sessions))
    cutoff = 0.70 if volatile else 0.80
    weak_days = {day for day, observations in declines.items()
                 if len(observations) >= 25 and mean(observations) >= cutoff}

    signals = {}
    for code, bars in pool.items():
        days = set()
        for i in range(21 if volatile else 6, len(bars)):
            # 下单日只用已经结束的日线；个股前收须来自股票池的上个交易日。
            previous = bars[i - 1]
            if previous.day != prior.get(bars[i].day) or previous.day not in weak_days:
                continue
            if previous.close >= bars[i - 2].close or previous.close > bars[i - 6].close:
                continue
            if volatile:
                amplitude = mean((bars[j].high - bars[j].low) / bars[j - 1].close for j in range(i - 20, i))
                if amplitude < 0.035:
                    continue
            days.add(bars[i].day)
        signals[code] = days
    return signals


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("period", choices=("develop", "recent", "2017-19", "2012-15"))
    parser.add_argument("--cache", type=Path, help="已保存的逐股原始日 K JSON 目录，区间前须留预热日线")
    args = parser.parse_args()
    older = args.period in ("2017-19", "2012-15")
    if older and args.cache is None:
        parser.error("较早区间需要用 --cache 指定对应行情目录")
    pool = load_pool(args.cache or CACHE, allow_empty=older)
    windows = {"develop": ("2020-01-01", "2024-12-31"), "recent": (SPLIT, END),
               "2017-19": ("2017-01-01", "2019-12-31"), "2012-15": ("2012-01-01", "2015-12-31")}
    start, end = windows[args.period]
    if not any(start <= bar.day <= end for bars in pool.values() for bar in bars):
        parser.error("行情没有覆盖所选区间")
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for volatile in (False, True):
        if args.period == "2012-15" and not volatile:
            continue  # 这个区间只用于第二轮锁定参数之后的独立检验。
        strategy = "波动筛选" if volatile else "普跌反弹"
        label = {"develop": "开发期", "recent": "近期历史复核", "2012-15": "独立早期检验",
                 "2017-19": "较早历史复核" if volatile else "独立早期检验"}[args.period]
        report(pool, start, end, strategy + "·" + label, Decimal("0.03"), Decimal("0.003"),
               buy_dates=buy_dates(pool, volatile))


if __name__ == "__main__":
    main()
