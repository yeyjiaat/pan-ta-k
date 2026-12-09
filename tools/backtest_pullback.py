"""运行方式：python3 tools/backtest_pullback.py。只读取盘它K的本地行情缓存。"""
import csv
import json
from collections import defaultdict
from dataclasses import dataclass
from decimal import Decimal, ROUND_CEILING, ROUND_FLOOR
from pathlib import Path
from statistics import mean
from strategy_archive import write_archive

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "backend/data/market"
OUTPUT = ROOT / ".local-run/pullback"
SPLIT = "2025-01-01"
END = "2026-12-04"
START_CASH = 1_000_000  # 每只股票独立一份资金，买卖整手、不融资。
COST = 0.001  # 单边综合成本假设，含手续费和滑点。


@dataclass(frozen=True)
class Bar:
    day: str
    opening: float
    high: float
    low: float
    close: float
    volume: int


def load(code, cache=CACHE, *, allow_empty=False):
    rows = json.loads((cache / (code + ".json")).read_text())
    bars = [Bar(row["day"], *(float(row[key]) for key in ("open", "high", "low", "close")),
                int(row["volume"])) for row in rows]
    if (not bars and not allow_empty) or any(a.day >= b.day for a, b in zip(bars, bars[1:])):
        raise ValueError(f"{code} 缺少按日期升序的行情")
    if any(not 0 < b.low <= min(b.opening, b.close) <= max(b.opening, b.close) <= b.high
           or b.volume < 0 for b in bars):
        raise ValueError(f"{code} 的日线无效")
    return bars


def entry_signal(bars, i):
    # 今天开盘前只能用昨天及以前的数据。
    return (i >= 60 and bars[i-3].close > bars[i-2].close > bars[i-1].close
            and bars[i-1].close > mean(b.close for b in bars[i-60:i]))


def exit_order(bar, entry, age, take_profit=Decimal("0.015"), stop_loss=Decimal("0.045"), max_hold=10):
    # age=0 是买入当天；从下一根起才允许卖出。日内先后未知时按止损先触发。
    if age == 0:
        return None
    tick = Decimal("0.01")
    cost = Decimal(str(entry))
    target = None if take_profit is None else float((cost * (1 + take_profit)).quantize(tick, rounding=ROUND_CEILING))
    stop = None if stop_loss is None else float((cost * (1 - stop_loss)).quantize(tick, rounding=ROUND_FLOOR))
    if stop is not None and bar.opening <= stop:
        return bar.opening, "开盘止损"
    if target is not None and bar.opening >= target:
        return bar.opening, "开盘止盈"
    if stop is not None and bar.low <= stop:
        return stop, "止损"
    if target is not None and bar.high > target:  # 仅触及限价不能保证排队成交。
        return target, "止盈"
    if max_hold is not None and age >= max_hold:
        return bar.close, "到期收盘"
    return None


def buy_order(bar, previous, discount):
    if bar.opening >= previous * 1.095:
        return None
    if discount == 0:
        return bar.opening
    # 买单开盘前按前收确定；开盘价更低按开盘价成交，盘中须跌穿限价。
    limit = float((Decimal(str(previous)) * (1 - discount)).quantize(Decimal("0.01"), rounding=ROUND_FLOOR))
    if bar.opening <= limit:
        return bar.opening
    return limit if bar.low < limit else None


def simulate(code, bars, start, end, discount=Decimal("0"), take_profit=Decimal("0.015"), *,
             stop_loss=Decimal("0.045"), volume_exit=False, max_hold=10, position_fraction=1.0, fills=None, buy_days=None, close_exits=None, close_exit_min_age=0):
    if not 0 < position_fraction <= 1:
        raise ValueError("单股资金使用比例须在 (0, 1] 内")
    cash, shares, entry_index = START_CASH, 0, 0
    entry_price = 0
    pending_exit = None
    trades, marks = [], {}
    for i, bar in enumerate(bars):
        if not start <= bar.day <= end:
            continue
        if bar.volume > 0 and i > 0:
            if shares:
                skip_sell = bar.opening <= bars[i-1].close * 0.905
                order = None
                if not skip_sell:
                    if pending_exit:
                        order = bar.opening, pending_exit
                    else:
                        order = exit_order(bar, entry_price, i - entry_index, take_profit, stop_loss, max_hold)
                if order:
                    price, reason = order
                    entry_bar = bars[entry_index]
                    net = price * (1 - COST) / (entry_price * (1 + COST)) - 1
                    trades.append((code, entry_bar.day, bar.day, entry_price, price, reason, net))
                    if fills is not None:
                        fills.append(dict(side="SELL", date=bar.day, price=price, shares=shares,
                                          reason=reason, returnPct=net * 100))
                    cash += shares * price * (1 - COST)
                    shares = 0
                    pending_exit = None
            elif (entry_signal(bars, i) if buy_days is None else bar.day in buy_days):
                fill = buy_order(bar, bars[i-1].close, discount)
                if fill is not None:
                    entry_price = fill
                    shares = int(cash * position_fraction / (entry_price * (1 + COST) * 100)) * 100
                    entry_index = i
                    cash -= shares * entry_price * (1 + COST)
                    if shares and fills is not None:
                        fills.append(dict(side="BUY", date=bar.day, price=entry_price, shares=shares))
        # 全日量价只在收盘可知；停牌或无法卖出时保留指令，直至可模拟成交。
        if volume_exit and shares and i >= 5 and bar.close < bars[i-1].close:
            prior_volumes = [b.volume for b in bars[i-5:i]]
            if min(prior_volumes) > 0 and bar.volume * 10 >= 3 * sum(prior_volumes):
                pending_exit = "放量下跌后开盘卖出"
        if shares and close_exits and i - entry_index >= close_exit_min_age and bar.day in close_exits:
            pending_exit = close_exits[bar.day]
        marks[bar.day] = cash + shares * bar.close
    return trades, marks, int(shares > 0)


def report(pool, start, end, name, discount=Decimal("0"), take_profit=Decimal("0.015"), *,
           stop_loss=Decimal("0.045"), volume_exit=False, buy_dates=None, include_payoff=False, max_hold=10, curve=False,
           position_fraction=1.0, strategy_name=None, close_exits=None, close_exit_min_age=0, exit_label=None):
    changes = defaultdict(float)
    trades = []
    open_positions = 0
    stock_records = {}
    stock_list = []
    names = dict(csv.reader((ROOT / "backend/src/main/resources/stocks.csv").read_text().splitlines()))
    for code, bars in pool.items():
        fills = []
        deals, marks, pending = simulate(code, bars, start, end, discount, take_profit, stop_loss=stop_loss, volume_exit=volume_exit, max_hold=max_hold, position_fraction=position_fraction, fills=fills,
                                         buy_days=None if buy_dates is None else buy_dates[code],
                                         close_exits=None if close_exits is None else close_exits[code], close_exit_min_age=close_exit_min_age)
        candles = [dict(date=b.day, open=b.opening, high=b.high, low=b.low, close=b.close, volume=b.volume)
                   for b in bars if start <= b.day <= end]
        stock_records[code] = dict(candles=candles, trades=fills)
        stock_list.append(dict(code=code, name=names[code], buys=len(deals) + pending,
                               sells=len(deals), wins=sum(t[-1] > 0 for t in deals)))
        trades.extend(deals)
        open_positions += pending
        last = START_CASH
        for date, value in marks.items():
            changes[date] += value - last
            last = value
    capital = START_CASH * len(pool)
    equity = peak = capital
    drawdown = 0
    for date in sorted(changes):
        equity += changes[date]
        peak = max(peak, equity)
        drawdown = max(drawdown, 1 - equity / peak)
    trades.sort(key=lambda t: (t[2], t[0]))
    with (OUTPUT / (name + ".csv")).open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["代码", "买入日", "卖出日", "买价", "卖价", "卖出原因", "扣费收益率(%)"])
        for *fields, net in trades:
            writer.writerow([*fields, round(net * 100, 6)])
    returns = [t[-1] for t in trades]
    wins = sum(r > 0 for r in returns)
    summary = dict(name=name, strategy=strategy_name or ("限价回调" if discount else "趋势回调"), start=min(changes), end=max(changes),
                   discountPct=float(discount * 100), targetPct=None if take_profit is None else float(take_profit * 100), stopPct=None if stop_loss is None else float(stop_loss * 100),
                   costPct=COST * 100, wins=wins, closed=len(trades), openPositions=open_positions,
                   meanPct=mean(returns) * 100 if returns else None, returnPct=(equity / capital - 1) * 100,
                   drawdownPct=drawdown * 100, stocks=stock_list)
    if exit_label:
        summary["exitLabel"] = exit_label
    if include_payoff:
        summary["payoffRatio"] = payoff_ratio(returns)
    if curve:
        summary.update(curve_stats(changes, capital))
    write_archive(ROOT / "backend/data/strategy-history", summary, stock_records)
    print(name, "行情区间", min(changes), max(changes),
          "盈利/平仓", f"{wins}/{len(trades)}", "胜率", f"{wins / len(trades):.2%}" if trades else "—",
          "交易均值", f"{mean(returns):.3%}" if trades else "—",
          "期末持仓", open_positions, "组合收益", f"{equity/capital-1:.2%}", "日收盘最大回撤", f"{drawdown:.2%}")
    print("胜率 ≥80%：", "达到" if reaches_target(wins, len(trades)) else "未达到")
    for year in sorted({t[2][:4] for t in trades}):
        annual = [t[-1] for t in trades if t[2][:4] == year]
        print(year, sum(r > 0 for r in annual), "/", len(annual))


def curve_stats(changes, capital):
    equity = peak = capital
    duration = longest = 0
    squares = 0.0
    points = []
    for day, change in sorted(changes.items()):
        equity += change
        peak = max(peak, equity)
        drawdown = 100 * (1 - equity / peak)
        duration = duration + 1 if drawdown > 1e-9 else 0
        longest = max(longest, duration)
        squares += drawdown ** 2
        points.append([day, round(100 * (equity / capital - 1), 6)])
    return dict(equityCurve=points, underwaterDays=longest,
                ulcerPct=(squares / len(points)) ** .5 if points else 0)


def payoff_ratio(returns):
    gains = [r for r in returns if r > 0]
    losses = [-r for r in returns if r < 0]
    return mean(gains) / mean(losses) if gains and losses else None


def reaches_target(wins, count):
    return count > 0 and wins * 5 >= count * 4


def load_pool(cache=CACHE, *, allow_empty=False):
    codes = [line.split(",")[0] for line in (ROOT / "backend/src/main/resources/stocks.csv").read_text().splitlines()]
    if len(codes) != 50 or len(set(codes)) != 50:
        raise ValueError("预期固定 50 只股票")
    return {code: load(code, cache, allow_empty=allow_empty) for code in codes}


def main():
    pool = load_pool()
    OUTPUT.mkdir(parents=True, exist_ok=True)
    report(pool, "2020-01-01", "2024-12-31", "开发期")
    report(pool, SPLIT, END, "留出期")


if __name__ == "__main__":
    main()
