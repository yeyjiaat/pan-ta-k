# 盘它K implementation plan

**Goal** 手动完成一局盲盘训练并复盘。
**Architecture** Spring Boot JDBC 事务管理行情切片、成交和状态，Vue 使用同源 API 渲染图表与操作界面。
**Tech stack** Java 17、Spring Boot 3、MySQL、Vue 3。
**Spec** ../specs/2026-11-30-blind-replay-design.md

- 先写 API 测试，验证 POST /api/sessions、POST /api/sessions/{id}/{action} 的行情裁切、非法成交、结算和重练。
- 实现 CSV 校验和演示行情，使用数据库保存行情和训练局，通过版本号应对重复操作。
- 实现 Vue 图表、手动推进、模拟交易和成交复盘，构建前端并验证真实交互。
- 运行测试与构建，记录 MySQL 和本地预览启动方法。
