"""历史沪深京股票尾盘半量隔夜策略。先运行 prepare_half_volume.py，数据只保存在本机。"""
import argparse
import csv
from collections import Counter, defaultdict
from datetime import date
from itertools import groupby
import json
from pathlib import Path
from statistics import mean
from tempfile import TemporaryDirectory

import duckdb
from backtest_pullback import COST, ROOT, START_CASH, curve_stats, payoff_ratio
from strategy_archive import write_archive

START = date(2021, 12, 9)
END = date(2026, 12, 8)


def build_panel(db, root):
    minute = str(root / "compact/*.parquet")
    db.execute("create temp table m as select * from read_parquet(?)", [minute])
    # 两个增量源的量都已转为股。重叠日优先采用时间网格完整的报价。
    for directory, priority in [("tail", 0), ("tdx-tail", 3), ("repair", 0)]:
        paths = sorted(str(p) for p in (root / directory).glob("*.csv") if p.stat().st_size > 120)
        if paths:
            db.execute("""insert into m select code, day, null,null,null,close,volume,v50,
                entry,entry_low,entry_volume, n50=46 and v50>0, bars=48, ?
                from read_csv(?, types={'code':'VARCHAR','day':'DATE'},union_by_name=true)""", [priority, paths])

    db.execute("""create temp table obs as select * from m qualify row_number() over
        (partition by code,day order by coalesce(ready,false) desc, priority, coalesce(entry_vol,0) desc)=1""")
    # 昨日成交量和持仓估值来自完整日线，包含当天缺少分钟线的证券。
    db.execute("""create temp table daily as
        with sources as (
            select *,0 as source from official
            union all select stock_code,date::date,open,high,low,close,volume,1 from read_parquet(?)
                where date between '2021-12-08' and '2026-12-08' and volume>0
            union all select code,day,op,hi,lo,cl,vol,2 from m where complete and op>0 and vol>0
        )
        select * exclude(source) from sources where regexp_full_match(code,'(6[08]|00|30)[0-9]{4}|920[0-9]{3}')
        qualify row_number() over(partition by code,day order by source)=1""", [str(root / "daily.parquet")])
    db.execute("""create temp table calendar as select day, row_number() over(order by day) as seq
        from (select distinct day from official)""")
    db.execute("""create temp table panel as select d.*, cd.seq,
           o.v50,o.entry,o.entry_vol, coalesce(o.ready,false) ready
           from daily d join calendar cd using(day) left join obs o using(code,day) order by code,day""")


def locked(price, reference, code, day, sign):
    if reference <= 0:
        return False
    rate = .30 if code.startswith("92") else .20 if code.startswith(("30", "68")) else .10
    rates = [rate]
    # 行情库没有逐日 ST 标记，老规则时段把恰好触到 5% 档的主板报价也保守视作封板。
    if rate == .10 and day < date(2026, 7, 6):
        rates.append(.05)
    return any(abs(price - int(reference*(1+sign*r)*100 + .5000001)/100) < .0001 for r in rates)


def summary_stats(returns):
    gains = [r for r in returns if r > 0]
    losses = [r for r in returns if r < 0]
    return dict(closed=len(returns), wins=len(gains), losses=len(losses),
                meanPct=100*mean(returns) if returns else None,
                avgWinPct=100*mean(gains) if gains else None,
                avgLossPct=100*mean(losses) if losses else None,
                payoffRatio=payoff_ratio(returns))


class StockFiles(dict):
    def __getitem__(self, code):
        return json.loads(super().__getitem__(code).read_text())


def simulate(db, root, output, archive, scratch):
    actions = defaultdict(list)
    with (root / "actions.csv").open() as f:
        for row in csv.DictReader(f):
            actions[row["code"]].append((date.fromisoformat(row["day"]),float(row["mul"]),float(row["cash"])))
    names = {}
    if (root / "names.csv").exists():
        with (root / "names.csv").open() as f:
            names.update(csv.reader(f))
    changes = defaultdict(float)
    counts = Counter()
    stocks, yearly, returns, gross_returns = [], defaultdict(list), [], []
    files = StockFiles()
    cursor = db.execute("select * from panel order by code,day")
    rows = (r for page in iter(lambda:cursor.fetchmany(25000),[]) for r in page)
    with (output / "trades.csv").open("w",encoding="utf-8-sig",newline="") as f:
        writer=csv.writer(f)
        writer.writerow(["证券代码","买入日","卖出日","买价","卖价","14:50成交量占昨比","持有交易日","净收益率%"])
        for code, bars in groupby(rows,key=lambda r:r[0]):
            cash = previous_value = START_CASH
            prev_vol = prev_close = prev_seq = shares = 0
            deals = []
            wins = 0
            position = None
            candles = []
            events = iter(sorted(actions[code]))
            event = next(events,None)
            for _,day,op,hi,lo,close,volume,seq,v50,entry,entry_vol,ready in bars:
                if not (op>0 and hi>=lo>0 and close>0 and volume>0):
                    continue
                reference=prev_close
                # 把隔夜除权折算成持股数量和现金，再检查今天的限价和卖出回报。
                while event and event[0]<=day:
                    _,mult,div=event
                    if reference: reference=(reference-div)/mult
                    if position:
                        cash+=shares*div
                        shares*=mult
                    event=next(events,None)
                if archive and day>=START:
                    candles.append(dict(date=str(day),open=op,high=hi,low=lo,close=close,volume=int(volume)))
                eligible = START<=day<END and prev_seq==seq-1 and prev_vol>0
                if eligible:
                    counts["eligible"]+=1
                    if ready:counts["covered"]+=1
                signal=eligible and ready and v50 is not None and 0 < v50*2 < prev_vol
                if signal:counts["signals"]+=1
                if position:
                    # 14:50 已持仓的股票当天不再买入；停牌跳过，跌停收盘的卖单顺延。
                    if not locked(close,reference,code,day,-1):
                        buy_day,buy_price,base,buy_seq,ratio=position
                        cash+=shares*close*(1-COST)
                        # base 为单股账户买入前现金；净收益率只用实际投入成本计算。
                        before,spent=base,position_cost
                        net=(cash-before)/spent
                        gross=(cash-before + spent*COST/(1+COST) + shares*close*COST)/(spent/(1+COST))
                        writer.writerow([code,buy_day,day,buy_price,close,round(ratio,7),seq-buy_seq,round(net*100,7)])
                        returns.append(net);gross_returns.append(gross);yearly[day.year].append(net)
                        wins+=int(net>0);counts["delayed"]+=int(seq-buy_seq>1)
                        deals.append(dict(side="SELL",date=str(day),price=close,shares=round(shares,4),
                                          reason="收盘卖出" if seq-buy_seq==1 else "顺延收盘卖出",returnPct=100*net))
                        position=None;shares=0
                    else:counts["blockedSellDays"]+=1
                elif signal:
                    if not entry or not entry_vol or entry_vol<=0 or entry<lo-.011 or entry>hi+.011:
                        counts["invalidFill"]+=1
                    elif locked(entry,reference,code,day,1):
                        counts["blockedBuy"]+=1
                    else:
                        shares=int(cash/(entry*(1+COST)*100))*100
                        if shares:
                            position=(day,entry,cash,seq,v50/prev_vol)
                            position_cost=shares*entry*(1+COST)
                            cash-=position_cost
                            deals.append(dict(side="BUY",date=str(day),price=entry,shares=shares))
                if day>=START:
                    value=cash+shares*close
                    changes[str(day)]+=value-previous_value
                    previous_value=value
                prev_vol,prev_close,prev_seq=volume,close,seq
            if not prev_seq:continue
            sells=sum(d["side"]=="SELL" for d in deals)
            counts["open"]+=int(position is not None)
            stocks.append(dict(code=code,name=names.get(code,code),buys=sells+int(position is not None),sells=sells,wins=wins))
            if archive:
                path=scratch/(code+".json")
                path.write_text(json.dumps(dict(candles=candles,trades=deals),separators=(",",":"),ensure_ascii=False))
                files[code]=path
    capital=START_CASH*len(stocks)
    curve=curve_stats(changes,capital)
    peak=100;maxdd=0
    for _,pct in curve["equityCurve"]:
        value=100+pct;peak=max(peak,value);maxdd=max(maxdd,(1-value/peak)*100)
    label="尾盘半量隔夜"
    result=dict(strategy=label,name="沪深京 · 五年历史回测",start=str(START),end=str(END),
                entryLabel="14:50 判定，随后一根开盘买入",exitLabel="次一交易日收盘卖出，封跌停或停牌顺延",
                targetPct=None,stopPct=None,costPct=COST*100,discountPct=0,
                returnPct=curve["equityCurve"][-1][1],drawdownPct=maxdd,openPositions=counts["open"],
                stocks=stocks,**summary_stats(returns),**curve)
    with (output/"equity.csv").open("w",encoding="utf-8-sig",newline="") as f:
        writer=csv.writer(f);writer.writerow(["交易日","组合累计净收益率%"]);writer.writerows(curve["equityCurve"])
    report={k:v for k,v in result.items() if k not in ("stocks","equityCurve")}
    report.update(stockCount=len(stocks),tradedStocks=sum(s["buys"]>0 for s in stocks),counts=dict(counts),
                  grossMeanPct=mean(gross_returns)*100 if gross_returns else None,
                  byYear={y:summary_stats(values) for y,values in sorted(yearly.items())})
    (output/"summary.json").write_text(json.dumps(report,ensure_ascii=False,indent=2))
    if archive:
        print(write_archive(ROOT/"backend/data/strategy-history",result,files))
    print(json.dumps(report,ensure_ascii=False))


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("cache",type=Path)
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--archive",action="store_true")
    args=p.parse_args()
    root=args.cache.resolve()
    args.output.mkdir(parents=True,exist_ok=True)
    db=duckdb.connect(str(root/"daybook.db"),read_only=True,config={"threads":"4"})
    build_panel(db,root)
    with TemporaryDirectory(dir=args.output) as scratch:
        simulate(db,root,args.output,args.archive,Path(scratch))


if __name__=="__main__":
    main()
