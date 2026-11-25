CREATE TABLE IF NOT EXISTS website_alt_profiles (
    owner_id VARCHAR(20) NOT NULL,
    profile_uuid CHAR(32) CHARACTER SET ascii NOT NULL PRIMARY KEY,
    player_name VARCHAR(16) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL UNIQUE,
    INDEX (owner_id)
) ENGINE=InnoDB;
