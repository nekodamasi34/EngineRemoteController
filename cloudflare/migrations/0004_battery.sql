CREATE TABLE IF NOT EXISTS battery_latest (
  device_id TEXT PRIMARY KEY,
  received_at INTEGER NOT NULL,
  payload TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS battery_minutes (
  device_id TEXT NOT NULL,
  minute INTEGER NOT NULL,
  low REAL NOT NULL,
  high REAL NOT NULL,
  mean REAL NOT NULL,
  last REAL NOT NULL,
  samples INTEGER NOT NULL,
  PRIMARY KEY(device_id, minute)
);
CREATE INDEX IF NOT EXISTS battery_expiry ON battery_minutes(minute);
