"""在开发期筛选限价回调策略，再用固定的后段行情复核一个候选。"""
import csv
from decimal import Decimal
from statistics import mean
from backtest_pullback import END, OUTPUT, SPLIT, load_pool, reaches_target, report, simulate


def main():
    pool = load_pool()
    OUTPUT.mkdir(parents=True, exist_ok=True)
    rows = []
    for discount in map(Decimal, ["0.02", "0.03", "0.04"]):
        for target in map(Decimal, ["0.01", "0.015", "0.02"]):
            returns = []
            for code, bars in pool.items():
                trades, _, _ = simulate(code, bars, "2020-01-01", "2024-12-31", discount, target)
                returns.extend(t[-1] for t in trades)
            count = len(returns)
            wins = sum(r > 0 for r in returns)
            average = mean(returns) if count else 0
            rows.append((discount, target, wins, count, average))
    with (OUTPUT / "限价候选开发期.csv").open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.writer(f)
        writer.writerow(["限价折让", "止盈比例", "盈利笔数", "平仓笔数", "每笔平均净收益率"])
        writer.writerows(rows)
    # 至少100笔是本次研究的筛选设置。只按开发期排序，历史复核结果不参与挑选。
    supported = [r for r in rows if r[3] >= 100]
    if not supported:
        print("开发期各组交易不足 100 笔，不选候选。")
        return
    passed = [r for r in supported if reaches_target(r[2], r[3]) and r[4] > 0]
    if passed:
        chosen = max(passed, key=lambda r: r[4])
    else:
        print("开发期没有同时满足胜率和正收益的组合；仅复核胜率最高的一组。")
        chosen = max(supported, key=lambda r: (r[2] / r[3], r[4]))
    discount, target, wins, count, average = chosen
    print(f"开发期选定：折让 {discount:.1%}，止盈 {target:.1%}，盈利 {wins}/{count}，均值 {average:.3%}")
    report(pool, SPLIT, END, "限价策略历史复核", discount, target)


if __name__ == "__main__":
    main()
