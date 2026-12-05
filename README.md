# 盘它K

在浏览器中逐根揭示日 K 线，用虚拟资金模拟买卖。图表包含成交量、MA5/10/20/30 和 MACD。完成一局后可查看成交明细与权益曲线。

## 本机启动

需要 Java 17 或更高版本、Maven 3.6.3 或更高版本、Node.js 22.12 或更新的兼容版本，以及 npm。默认使用本地 H2 文件保存进度，首次启动会下载依赖。

macOS 用户安装上述工具后，在 Finder 中双击 `启动盘它K.command`。脚本会启动前后端并打开默认浏览器。保留启动窗口，关闭窗口或按 Ctrl+C 可停止由它启动的服务。

也可以在本项目目录打开两个终端手动启动。

```sh
cd backend
mvn spring-boot:run
```

```sh
cd frontend
npm ci
npm run dev
```

打开 [盘它K 本地训练](http://localhost:5173)。开发前端通过 Vite 代理访问后端的 8080 端口。

## 使用 MySQL

使用已有 MySQL 8 实例，或在项目根目录运行下面的命令启动本地 MySQL。请将示例密码替换为自选值。

```sh
export PAN_TA_K_DB_PASSWORD='replace-with-app-password'
export PAN_TA_K_MYSQL_ROOT_PASSWORD='replace-with-different-root-password'
docker compose up -d --wait
export PAN_TA_K_DB_URL='jdbc:mysql://127.0.0.1:3307/pantak'
export PAN_TA_K_DB_USER='pantak'
cd backend
mvn spring-boot:run
```

数据库首次启动时会自动建表。若使用已有实例，先创建 `pantak` 数据库，授予应用账号建表和读写权限，再按实际参数设置 `PAN_TA_K_DB_URL`、`PAN_TA_K_DB_USER` 和 `PAN_TA_K_DB_PASSWORD`。

## 训练规则

- 新局和换局从指定的 50 只沪深 A 股中随机选股，包括豪威集团（原韦尔股份，603501）和三花智控（002050）。首次抽到某股时从新浪财经读取最多 1500 根原始日 K，缓存在后端工作目录的 `data/market/`。从已结束的交易日随机连续截取 599 根，开局显示 300 根，后续逐根揭示 299 根。可用 N 推进，B 买入，S 卖出。
- 每局有 100,000 元虚拟资金。以当前收盘价全仓买入整数股或全部卖出，手续费为零。
- 揭示最后一根后结束训练，开放标的名称和最终权益。未平仓的股份按末根收盘价估值，成交明细只列实际模拟操作。
- 本局状态保存到数据库。同一浏览器刷新后继续训练。重练本局清空成交并恢复初始状态，换一局重新抽取历史行情。结算弹窗公布股票名称、代码、区间首末日期及成绩。
- 导入行情需要 UTF-8 CSV，日期格式为 YYYY-MM-DD，按日期严格升序，至少 301 行且最多 500 行数据。前 300 行作为已知历史。价格支持最多四位小数，成交量为非负整数。表头如下。

```csv
date,open,high,low,close,volume
2025-01-02,10.01,10.42,9.90,10.25,125000
```

## 验证

```sh
cd backend
mvn test
```

```sh
cd frontend
npm ci
npm run build
```

前端构建结果位于 `frontend/dist`。本机预览也可在后端运行时执行 `npm run preview`。应用默认监听本机地址，训练通过浏览器保存的本局编号恢复。
