ALTER TABLE website_lotteries
    ADD playtime_days INT NOT NULL DEFAULT 0,
    ADD playtime_ms BIGINT NOT NULL DEFAULT 0,
    ADD playtime_server VARCHAR(64) NOT NULL DEFAULT '';
ALTER TABLE website_lottery_entries ADD player_uuid CHAR(32) NULL;
ALTER TABLE website_lottery_winners
    ADD delivery_status VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    ADD delivery_claim CHAR(36) NULL,
    ADD delivery_updated BIGINT NOT NULL DEFAULT 0,
    ADD INDEX lottery_delivery (delivery_status, delivery_updated);
