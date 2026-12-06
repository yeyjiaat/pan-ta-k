# 个人买点与尾盘扫描实施计划

按模块实施并交叉审查（Superpowers subagent-driven-development）。

目标是保存每次训练，并在交易日最后十分钟匹配本人的历史盈利买点。沿用 Java 17、Spring Boot 3、H2/MySQL 和 Vue 3。[已确认的设计](../specs/2026-12-05-personal-buy-points-design.md)

## 共同约束与审查重点

使用固定 50 股白名单。保护盲盘和个人数据。胜率必须严格超过 80%，每组至少 10 个去重的真实平仓样本。重点检查升级归属、重复交易、历史样本时间穿越、陈旧报价，以及漏扫或部分覆盖。

## 实施顺序与接口

- [x] 训练存档。修改 TrainingApi、schema.sql 和现有 API 测试，添加 TrainingJournal。每次开局持久化独立 ID，每次操作原子保存；按浏览器 X-Training-Profile 随机 UUID 限制访问。GET /api/history 返回列表，字段 id、shown、total、done、symbol、returnPct、trades（笔数）。每个有效盲盘买点记录形态，实际卖出后写入盈亏和服务端平仓时刻。回归测试覆盖重练、隐私、旧局迁移、暂停和重复成交。
- [x] 指标与统计。在 BuyPatterns.java 封装 static String shape(List<BigDecimal> closes)，六种形态按 ABOVE/BELOW 加 UP/DOWN/FLAT 编码，例如 ABOVE_UP。按数据库平仓时刻查询某人当时可见的统计。用相同价格序列与前端 MACD 对齐，验证持平、样本不足与 8/10、9/10。
- [x] 盘中行情。在 TailMarket.java 封装 scan(LocalDateTime minute)，返回 Batch(boolean tradingDay, String status, List<Quote> quotes, Map<String,String> skipped, LocalDateTime observedAt)，Quote(String code,String name, BigDecimal price,LocalDateTime time,String shape,String kind)。验证交易日、时间戳、历史日线连续性、停牌、集合竞价和部分数据故障，实际连通检查与离线测试分开记录。
- [x] 后端调度与展示。TailScanner 每个交易窗口分钟最多写入一份可审计快照。GET /api/signals 按本人当时已平仓的样本匹配。Vue 页面展示扫描时间、覆盖率、样本量、胜率、平均收益和不足原因，可打开历史局继续训练。验收离线快照、边界时刻、缺口、接口和页面。
- [x] 运行 Maven 和前端测试、构建及本机启动验证，检查差异、说明启动条件，只同步项目文件到原 GitHub 仓库。
