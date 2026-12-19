CREATE TABLE IF NOT EXISTS training_round (
    id VARCHAR(36) PRIMARY KEY,
    version BIGINT NOT NULL,
    state MEDIUMTEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS training_profile (
    id VARCHAR(36) PRIMARY KEY
);

-- 单独登记归属，旧版 training_round 可原样升级；无归属的旧局凭原私密 ID 认领。
CREATE TABLE IF NOT EXISTS training_archive (
    sequence_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    round_id VARCHAR(36) NOT NULL UNIQUE,
    profile_id VARCHAR(36) NOT NULL,
    shown INT NOT NULL,
    total INT NOT NULL,
    done BOOLEAN NOT NULL,
    symbol VARCHAR(128),
    return_pct DECIMAL(35,4) NOT NULL,
    trade_count INT NOT NULL,
    INDEX archive_by_profile (profile_id, sequence_id)
);

-- 仅标记期货局，历史列表可识别未揭晓的期货，同时兼容已有股票档案。
CREATE TABLE IF NOT EXISTS futures_round (
    round_id VARCHAR(36) PRIMARY KEY
);

CREATE TABLE IF NOT EXISTS training_seen (
    profile_id VARCHAR(36) NOT NULL,
    stock_code VARCHAR(6) NOT NULL,
    seen_through DATE NOT NULL,
    PRIMARY KEY (profile_id, stock_code)
);

-- 登记盲盘买点所属的首次有效训练局，旧版的收益字段供升级时还原成交。
CREATE TABLE IF NOT EXISTS buy_sample (
    profile_id VARCHAR(36) NOT NULL,
    stock_code VARCHAR(6) NOT NULL,
    buy_day DATE NOT NULL,
    round_id VARCHAR(36) NOT NULL,
    trade_index INT NOT NULL,
    shape VARCHAR(32) NOT NULL,
    return_pct DECIMAL(24,8),
    closed_at BIGINT,
    win INT,
    PRIMARY KEY (profile_id, stock_code, buy_day),
    UNIQUE (round_id, trade_index),
    INDEX sample_by_close (closed_at, profile_id, shape)
);

-- 每次买入后实际卖出对应一行。同局同日的独立买卖通过成交序号区分。
CREATE TABLE IF NOT EXISTS closed_trade (
    profile_id VARCHAR(36) NOT NULL,
    round_id VARCHAR(36) NOT NULL,
    trade_index INT NOT NULL,
    shape VARCHAR(32) NOT NULL,
    return_pct DECIMAL(24,8) NOT NULL,
    closed_at BIGINT NOT NULL,
    win INT NOT NULL,
    PRIMARY KEY (round_id, trade_index),
    INDEX closed_trade_by_time (closed_at, profile_id, shape)
);

CREATE TABLE IF NOT EXISTS tail_scan (
    scan_minute VARCHAR(16) PRIMARY KEY,
    snapshot MEDIUMTEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tail_stats (
    scan_minute VARCHAR(16) NOT NULL,
    profile_id VARCHAR(36) NOT NULL,
    shape VARCHAR(32) NOT NULL,
    wins BIGINT NOT NULL,
    sample_count BIGINT NOT NULL,
    mean_return DECIMAL(24,8) NOT NULL,
    PRIMARY KEY (scan_minute, profile_id, shape)
);

CREATE TABLE IF NOT EXISTS tail_coverage_cursor (
    worker_id INT PRIMARY KEY,
    next_minute VARCHAR(16) NOT NULL
);

CREATE TABLE IF NOT EXISTS tail_coverage_minute (
    scan_minute VARCHAR(16) PRIMARY KEY,
    confirmed BOOLEAN NOT NULL,
    INDEX coverage_by_status (confirmed, scan_minute)
);
