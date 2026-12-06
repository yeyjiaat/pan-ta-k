package com.pantak;

import java.math.BigDecimal;
import java.util.List;

final class BuyPatterns {
    private BuyPatterns() {}

    static String shape(List<BigDecimal> closes) {
        if (closes.size() < 20) throw new IllegalArgumentException("买点匹配需要至少20根日K");
        int count = closes.size();
        BigDecimal last = closes.get(count - 1);
        BigDecimal sum = closes.subList(count - 20, count).stream()
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean above = last.multiply(BigDecimal.valueOf(20)).compareTo(sum) >= 0;

        // 和训练图一致，以首根收盘价初始化 EMA，用最后两根的柱值判断方向。
        double fast = closes.get(0).doubleValue();
        double slow = fast;
        double signal = 0, histogram = 0, previous = 0;
        for (BigDecimal price : closes) {
            double close = price.doubleValue();
            fast += (close - fast) * 2 / 13;
            slow += (close - slow) * 2 / 27;
            double dif = fast - slow;
            signal += (dif - signal) * 2 / 10;
            previous = histogram;
            histogram = 2 * (dif - signal);
        }
        String slope = histogram > previous ? "UP" : histogram < previous ? "DOWN" : "FLAT";
        return (above ? "ABOVE_" : "BELOW_") + slope;
    }

    static boolean qualifies(long wins, long count) {
        // 用整数交叉相乘比较，避免显示值四舍五入后把恰好 80% 当成达标。
        return count >= 10 && wins * 5 > count * 4;
    }
}
