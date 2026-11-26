-- Charger Telemetry Explorer: initial schema (ADR 0001, 0002, 0006, 0010).
--
-- Run by the MySQL image's docker-entrypoint-initdb.d on the first start of an empty data volume. The image
-- already selects the database (MYSQL_DATABASE), so no CREATE DATABASE / USE here.
-- Schema changes require recreating the volume until a migration tool is introduced (ADR 0010).
--
-- Conventions:
--   * every DATETIME holds UTC (ADR 0006); the JDBC session time zone never affects these columns
--   * charger ids are case-sensitive ASCII (ADR 0010): Charger-001 and charger-001 are different chargers

CREATE TABLE charger (
  id                     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  rated_power_w          INT          NULL,        -- last valid reported rating (ADR 0013)
  rated_power_changed_at DATETIME(6)  NULL,
  firmware_version       VARCHAR(64)  NULL,
  max_source_seq         BIGINT       NULL,        -- highest sequence seen (ADR 0002)
  max_seq_interval       DATETIME     NULL,        -- interval that sequence was emitted for
  created_at             DATETIME(6)  NOT NULL,
  last_push_at           DATETIME(6)  NULL,        -- recorded_at of the last committed batch (ADR 0006)
  PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE ingest_batch (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  charger_id      VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  received_at     DATETIME(6) NOT NULL,           -- equals recorded_at of its revisions (ADR 0002)
  sample_count    INT         NOT NULL,
  created_count   INT         NOT NULL,
  duplicate_count INT         NOT NULL,
  conflict_count  INT         NOT NULL,
  flagged_count   INT         NOT NULL,
  -- GET /chargers/{id}/ingest-batches, newest first
  KEY ix_batch_charger (charger_id, received_at, id),
  CONSTRAINT fk_batch_charger FOREIGN KEY (charger_id) REFERENCES charger (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sample_revision (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  charger_id     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  interval_start DATETIME     NOT NULL,          -- event time, UTC, aligned to 5 min (ADR 0006)
  source_seq     BIGINT       NOT NULL,          -- charger-assigned sequence (ADR 0002)
  energy_wh      BIGINT       NULL,              -- cumulative active-energy register
  temperature_c  DECIMAL(6,2) NULL,              -- whole Tier-1 range up to 1000 C (ADR 0005)
  rated_power_w  INT          NULL,              -- effective rating for this push (ADR 0013)
  reported_at    DATETIME(3)  NOT NULL,          -- raw charger timestamp, before snapping (ADR 0006)
  recorded_at    DATETIME(6)  NOT NULL,          -- transaction time, one value per batch (ADR 0006)
  batch_id       BIGINT       NOT NULL,
  quality_flags  SET('REGISTER_DECREASE', 'IMPLAUSIBLE_JUMP', 'RATED_POWER_INVALID', 'RATED_POWER_CHANGED',
                     'TEMPERATURE_OUT_OF_RANGE', 'CLOCK_DRIFT', 'OUT_OF_ORDER_SEQUENCE', 'SEQUENCE_RESET',
                     'MISSING_ENERGY', 'MISSING_TEMPERATURE') NOT NULL DEFAULT '',  -- ADR 0005
  -- identity key = idempotency (ADR 0002); also serves the per-interval history lookups
  UNIQUE KEY uq_sample_identity (charger_id, interval_start, source_seq),
  -- belief(charger, interval, asOf): max (recorded_at, source_seq) per interval (ADR 0001, 0003)
  KEY ix_belief (charger_id, interval_start, recorded_at, source_seq),
  -- latest reading and "most recently recorded" (ADR 0008)
  KEY ix_latest (charger_id, recorded_at, interval_start, source_seq),
  KEY ix_revision_batch (batch_id),
  CONSTRAINT fk_revision_charger FOREIGN KEY (charger_id) REFERENCES charger (id),
  CONSTRAINT fk_revision_batch   FOREIGN KEY (batch_id)   REFERENCES ingest_batch (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
