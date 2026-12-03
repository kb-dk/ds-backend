-- One row per successful snapshot. Nothing is known about availability between two snapshots.
CREATE TABLE availability_snapshot_run (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    captured_at   TIMESTAMPTZ NOT NULL UNIQUE, -- when the export was taken; the periods change at this moment
    job_id        UUID        NOT NULL, -- jobs.id in the ds-datahandler database, so no foreign key
    filter_query  TEXT        NOT NULL, -- the fq exactly as used: what "available" meant then
    record_count  BIGINT      NOT NULL,
    added_count   BIGINT      NOT NULL,
    removed_count BIGINT      NOT NULL
);

-- Half-open periods [observed_from, absent_from) in which a record was in the export. Both are snapshot times: the
-- real change happened somewhere between the previous snapshot and the stored one.
CREATE TABLE availability_period (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    record_id     VARCHAR     NOT NULL,
    observed_from TIMESTAMPTZ NOT NULL, -- captured_at of the first snapshot the id was in
    absent_from   TIMESTAMPTZ NULL,     -- captured_at of the first snapshot it was missing from; NULL = still present
    UNIQUE (record_id, observed_from)
);

CREATE UNIQUE INDEX availability_period_open ON availability_period (record_id) WHERE absent_from IS NULL;
