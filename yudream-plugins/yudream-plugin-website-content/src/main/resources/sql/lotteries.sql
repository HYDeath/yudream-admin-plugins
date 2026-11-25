CREATE TABLE IF NOT EXISTS website_lotteries (
    id CHAR(36) NOT NULL PRIMARY KEY,
    title VARCHAR(120) NOT NULL,
    description VARCHAR(2000) NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    min_server_days INT NOT NULL,
    max_inactive_days INT NOT NULL,
    playtime_days INT NOT NULL DEFAULT 0,
    playtime_ms BIGINT NOT NULL DEFAULT 0,
    playtime_server VARCHAR(64) NOT NULL DEFAULT '',
    drawn BOOLEAN NOT NULL DEFAULT FALSE,
    prizes JSON NOT NULL,
    INDEX lottery_due (drawn, end_ms)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS website_lottery_entries (
    lottery_id CHAR(36) NOT NULL,
    owner_id VARCHAR(20) NOT NULL,
    player_name VARCHAR(16) NOT NULL,
    player_uuid CHAR(32) NULL,
    network_hash CHAR(64) NOT NULL,
    PRIMARY KEY (lottery_id, owner_id),
    UNIQUE KEY lottery_network (lottery_id, network_hash),
    FOREIGN KEY (lottery_id) REFERENCES website_lotteries(id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS website_lottery_winners (
    lottery_id CHAR(36) NOT NULL,
    owner_id VARCHAR(20) NOT NULL,
    prize_index INT NOT NULL,
    delivery_status VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    delivery_claim CHAR(36) NULL,
    delivery_updated BIGINT NOT NULL DEFAULT 0,
    INDEX lottery_delivery (delivery_status, delivery_updated),
    PRIMARY KEY (lottery_id, owner_id),
    FOREIGN KEY (lottery_id, owner_id) REFERENCES website_lottery_entries(lottery_id, owner_id) ON DELETE CASCADE
) ENGINE=InnoDB;
