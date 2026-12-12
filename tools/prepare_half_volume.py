"""把本地五分钟线、一分钟线和逐股增量转换为尾盘回测所需的逐日观测。"""
import argparse
import re
import struct
import zipfile
from pathlib import Path
import duckdb


def import_daily(root):
    """读取通达信日线的日期、分价与股数，沪深代码须连同交易所匹配。"""
    database = root / "daybook.db"
    if database.exists():
        return
    import pandas as pd
    temp = database.with_suffix(".building")
    db = duckdb.connect(str(temp))
    db.execute("create or replace table official(code varchar,day date,op double,hi double,lo double,cl double,vol bigint)")
    rows = []

    def flush():
        frame = pd.DataFrame(rows, columns=["code", "day", "op", "hi", "lo", "cl", "vol"])
        db.execute("insert into official select code,strptime(day::varchar,'%Y%m%d'),op/100.,hi/100.,lo/100.,cl/100.,vol from frame")
        rows.clear()

    try:
        with zipfile.ZipFile(root / "hsjday.zip") as archive:
            for member in archive.namelist():
                symbol = re.fullmatch(r"(sh6[08][0-9]{4}|sz(?:00|30)[0-9]{4}|bj920[0-9]{3})[.]day",
                                      member.replace(chr(92), "/").split("/")[-1])
                if not symbol:
                    continue
                for day, op, hi, lo, cl, _, vol, _ in struct.iter_unpack("<5If2I", archive.read(member)):
                    if 20211208 <= day <= 20261208 and vol > 0:
                        rows.append((symbol[1][2:], day, op, hi, lo, cl, vol))
                if len(rows) >= 100000:
                    flush()
            if rows:
                flush()
    finally:
        db.close()
    temp.replace(database)


def compact(db, path, minute):
    symbol, ts, amount = ("symbol", "timestamp", "turnover") if minute else ("stock_code", "datetime", "amount")
    # 时间为已结束的 K 线右端点；14:50 的最后一笔已知，下一根的开盘才可用于成交。
    entry_end = "14:51" if minute else "14:55"
    bars = 230 if minute else 46
    return db.sql(f"""
        with bars as (
            select {symbol} as code, {ts}::date as day, {ts}::time as t,
                   open, high, low, close, volume, {amount} as money
            from read_parquet(?) where {ts} >= '2021-12-08' and {ts} < '2026-12-09'
        ), agg as (
            select code, day, first(open order by t) as op, max(high) as hi, min(low) as lo,
                   arg_max(close,t) as cl, sum(volume) as vol,
                   sum(volume) filter(where t<='14:50') as v50,
                   sum(money) filter(where t<='14:50') as amount50,
                   max(close) filter(where t='14:50') as price50,
                   max(open) filter(where t='{entry_end}') as entry,
                   max(low) filter(where t='{entry_end}') as entry_low,
                   max(volume) filter(where t='{entry_end}') as entry_vol,
                   count(distinct t) filter(where t<='14:50') as n50,
                   max(t) as endtime
            from bars group by code,day
        ), units as (
            select *, amount50/nullif(v50*price50,0) as ratio from agg
        )
        select code,day,op,hi,lo,cl,vol*scale as vol,v50*scale as v50, entry,entry_low,entry_vol,
               (scale is not null and n50 between {bars} and {bars + int(minute)}
                and price50>0 and v50>0) as ready, endtime='15:00' as complete,
               {2 if minute else 1} as priority
        from (select *,case when ratio between 0.45 and 2.2 then 1
                            when ratio between 45 and 220 then 100 end as scale from units)
    """, params=[str(path)])


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("cache", type=Path)
    args = p.parse_args()
    root = args.cache.resolve()
    import_daily(root)
    dest = root / "compact"
    dest.mkdir(exist_ok=True)
    db = duckdb.connect(config={"threads": "3"})
    for path in sorted([*root.glob("5min_clean/year=*/*.parquet"), *root.glob("extra/*/*.parquet")]):
        name = "_".join(path.relative_to(root).parts).replace("=", "-")
        output = dest / name
        if output.exists():
            continue
        part = output.with_suffix(".partial")
        # 每个来源文件独立生成，断点续跑时只接纳已经写完的分片。
        result = compact(db, path, path.is_relative_to(root / "extra"))
        result.write_parquet(str(part))
        part.replace(output)


if __name__ == "__main__":
    main()
