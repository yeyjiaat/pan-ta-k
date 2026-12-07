"""保存只读策略复盘，供 Spring 后端按股票读取。"""
import hashlib
import json
import os
import tempfile
import zipfile


def write_archive(directory, summary, stocks):
    directory.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    with tempfile.NamedTemporaryFile(dir=directory, suffix=".tmp", delete=False) as temp:
        path = temp.name
    try:
        # 成交和当时的 K 线一起归档。同一结果重复运行使用相同编号。
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            def add(name, value):
                data = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode()
                digest.update(name.encode() + b"\0" + hashlib.sha256(data).digest())
                archive.writestr(name, data)
            add("summary.json", summary)
            for code in sorted(stocks):
                add(code + ".json", stocks[code])
        destination = directory / (digest.hexdigest() + ".zip")
        if not destination.exists():
            os.replace(path, destination)
        return destination
    finally:
        if os.path.exists(path):
            os.unlink(path)
