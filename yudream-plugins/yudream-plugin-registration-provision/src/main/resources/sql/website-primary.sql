CREATE TABLE IF NOT EXISTS website_primary_profiles (
    owner_id VARCHAR(20) NOT NULL PRIMARY KEY,
    profile_uuid CHAR(32) CHARACTER SET ascii NOT NULL UNIQUE,
    player_name VARCHAR(16) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL UNIQUE
) ENGINE=InnoDB;
