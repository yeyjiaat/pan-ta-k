package com.pantak;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

record TrainingRound(MarketData market, int shown, BigDecimal cash, long shares,
                     BigDecimal entryPrice, List<Trade> trades, List<EquityPoint> curve) {
    private static final BigDecimal INITIAL_CASH = new BigDecimal("100000");

    // 统一模拟一手，shares 在期货局用正负号区分多空，不扣除合约全额。
    private static final BigDecimal POINT_VALUE = BigDecimal.TEN;
    private static final BigDecimal MARGIN_RATE = new BigDecimal("0.10");
    private static final BigDecimal MAX_SHARES = new BigDecimal("9007199254740991");

    record Trade(String side, LocalDate date, BigDecimal price, long shares, BigDecimal amount) {}
    record EquityPoint(LocalDate date, BigDecimal equity) {}
    record Result(int score, BigDecimal profitLossRatio, BigDecimal winRatePct,
                  int buyCount, int sellCount) {}
    record View(String id, long version, int shown, int total, boolean done, boolean demo, boolean historical,
                String symbol, List<MarketData.Candle> candles, BigDecimal cash, long shares,
                BigDecimal entryPrice, BigDecimal equity, BigDecimal returnPct,
                List<Trade> trades, List<EquityPoint> curve, Result result, boolean futures, BigDecimal margin) {}

    static TrainingRound start(MarketData market) {
        return new TrainingRound(market, 0, INITIAL_CASH, 0, null, List.of(),
            List.of(new EquityPoint(market.candles().get(market.initialCount() - 1).date(), INITIAL_CASH)));
    }

    int total() {
        return market.candles().size() - market.initialCount();
    }

    TrainingRound extendLegacyDemo() {
        if (market.demoIndex() < 0 || shown == total() || total() >= MarketData.DEMO_REPLAY_BARS) {
            return this;
        }
        MarketData latest = MarketData.demo(market.demoIndex());
        if (shown == 0 && trades.isEmpty()) return start(latest);
        // 演示行情按固定种子生成。保留原来的回放起点和成交，只补齐后续行情。
        int initial = market.initialCount();
        var extended = new MarketData(latest.symbol(), latest.demoIndex(),
            latest.candles().subList(0, initial + MarketData.DEMO_REPLAY_BARS), initial);
        return new TrainingRound(extended, shown, cash, shares, entryPrice, trades, curve);
    }

    private MarketData.Candle current() {
        return market.candles().get(market.initialCount() + shown - 1);
    }

    TrainingRound advance() {
        requireOpen();
        var candle = market.candles().get(market.initialCount() + shown);
        var points = new ArrayList<>(curve);
        // 每揭示一根，用新收盘价给现有持仓估值。股票末根只结算权益。
        points.add(new EquityPoint(candle.date(), equityAt(candle.close())));
        var next = new TrainingRound(market, shown + 1, cash, shares, entryPrice, trades, points);
        // 期货在保证金不足或回放结束时按当根收盘价平仓，权益曲线不重复记点。
        if (market.futures() && shares != 0 && (next.shown == total()
                || next.equityAt(candle.close()).compareTo(next.margin()) < 0)) {
            return next.closePosition();
        }
        return next;
    }

    private BigDecimal margin() {
        return shares == 0 ? BigDecimal.ZERO : current().close().multiply(POINT_VALUE).multiply(MARGIN_RATE);
    }

    TrainingRound futuresTrade(String action) {
        requireOpen();
        if (!market.futures()) throw conflict("股票局不支持期货指令");
        if (action.equals("close")) return closePosition();
        if (shares != 0) throw conflict("已有持仓，请先平仓");
        long direction = switch (action) {
            case "long" -> 1;
            case "short" -> -1;
            default -> throw conflict("无效的期货指令");
        };
        var candle = current();
        var amount = candle.close().multiply(POINT_VALUE);
        if (cash.compareTo(amount.multiply(MARGIN_RATE)) < 0) throw conflict("可用资金不足以支付一手保证金");
        var executions = new ArrayList<>(trades);
        executions.add(new Trade(direction > 0 ? "LONG" : "SHORT", candle.date(), candle.close(), 1, amount));
        return new TrainingRound(market, shown, cash, direction, candle.close(), executions, curve);
    }

    private TrainingRound closePosition() {
        if (shares == 0) throw conflict("当前空仓，无法平仓");
        var candle = current();
        var executions = new ArrayList<>(trades);
        executions.add(new Trade(shares > 0 ? "CLOSE_LONG" : "CLOSE_SHORT", candle.date(),
            candle.close(), 1, candle.close().multiply(POINT_VALUE)));
        return new TrainingRound(market, shown, equityAt(candle.close()), 0, null, executions, curve);
    }

    TrainingRound trade(boolean buy) {
        if (market.futures()) throw conflict("请使用期货开平仓指令");
        requireOpen();
        var candle = current();
        BigDecimal price = candle.close();
        // 只使用已揭示的收盘价成交，使用十进制定点金额向下取整获得整数股。
        if (buy && shares > 0) throw conflict("当前已有持仓，请先卖出");
        BigDecimal orderShares = buy ? cash.divideToIntegralValue(price) : BigDecimal.valueOf(shares);
        // 超出浏览器可精确显示的整数时，拒绝成交并保留原状态。
        if (orderShares.compareTo(MAX_SHARES) > 0) throw conflict("股数超出模拟交易上限");
        long quantity = orderShares.longValueExact();
        if (quantity == 0) throw conflict(buy ? "资金不足以买入一股" : "当前空仓，无法卖出");
        BigDecimal amount = price.multiply(BigDecimal.valueOf(quantity));
        var executions = new ArrayList<>(trades);
        executions.add(new Trade(buy ? "BUY" : "SELL", candle.date(), price, quantity, amount));
        return new TrainingRound(market, shown, buy ? cash.subtract(amount) : cash.add(amount),
            buy ? quantity : 0, buy ? price : null, executions, curve);
    }

    View view(String id, long version) {
        boolean done = shown == total();
        BigDecimal equity = equityAt(current().close());
        BigDecimal returnPct = equity.subtract(INITIAL_CASH).movePointRight(2)
            .divide(INITIAL_CASH, 4, RoundingMode.HALF_UP);
        // 响应只序列化可见的行情切片，训练中也不返回标的名称。
        return new View(id, version, shown, total(), done, market.demoIndex() >= 0, market.demoIndex() == HistoricalMarket.SOURCE_ID || market.futures(),
            done ? market.symbol() : null, market.candles().subList(0, market.initialCount() + shown),
            cash, shares, entryPrice, equity, returnPct, trades, curve, done ? result(returnPct) : null,
            market.futures(), market.futures() ? margin() : null);
    }

    private Result result(BigDecimal returnPct) {
        int buys = 0;
        int sells = 0;
        int wins = 0;
        int losses = 0;
        BigDecimal cost = BigDecimal.ZERO;
        BigDecimal profit = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        // 全仓买卖一一配对。平盘纳入胜率分母，不计入平均盈利或平均亏损。
        for (Trade trade : trades) {
            if (trade.side().equals("BUY") || trade.side().equals("LONG") || trade.side().equals("SHORT")) {
                buys++;
                cost = trade.amount();
                continue;
            }
            sells++;
            BigDecimal pnl = trade.amount().subtract(cost);
            if (trade.side().equals("CLOSE_SHORT")) pnl = pnl.negate();
            if (pnl.signum() > 0) {
                wins++;
                profit = profit.add(pnl);
            } else if (pnl.signum() < 0) {
                losses++;
                loss = loss.subtract(pnl);
            }
        }
        BigDecimal winRate = sells == 0 ? null : BigDecimal.valueOf(wins).movePointRight(2)
            .divide(BigDecimal.valueOf(sells), 2, RoundingMode.HALF_UP);
        BigDecimal ratio = wins == 0 || losses == 0 ? null : profit.multiply(BigDecimal.valueOf(losses))
            .divide(loss.multiply(BigDecimal.valueOf(wins)), 2, RoundingMode.HALF_UP);
        // 以 60 分为基准，收益率每变动一个百分点，得分变动两分。
        int score = buys == 0 ? 0 : returnPct.multiply(BigDecimal.valueOf(2)).add(BigDecimal.valueOf(60))
            .max(BigDecimal.ZERO).min(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValueExact();
        return new Result(score, ratio, winRate, buys, sells);
    }

    private BigDecimal equityAt(BigDecimal price) {
        if (market.futures()) {
            if (shares == 0) return cash;
            return cash.add(price.subtract(entryPrice).multiply(POINT_VALUE).multiply(BigDecimal.valueOf(shares)));
        }
        return cash.add(price.multiply(BigDecimal.valueOf(shares)));
    }

    private void requireOpen() {
        if (shown == total()) throw conflict("本局已结束");
    }

    static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
