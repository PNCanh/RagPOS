-- Word §5.2.10: local copy; identifiers from other services are logical references.
CREATE TABLE inbox_events (
  event_row_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  source_service VARCHAR(50) NOT NULL,
  event_id UUID NOT NULL,
  event_type VARCHAR(80) NOT NULL,
  schema_version INTEGER NOT NULL CHECK (schema_version > 0),
  source_channel VARCHAR(20) NOT NULL CHECK (source_channel IN ('EVENT','RECONCILIATION')),
  business_reference VARCHAR(150) NOT NULL,
  payload JSONB NOT NULL,
  payload_hash VARCHAR(64) NOT NULL,
  status VARCHAR(25) NOT NULL CHECK (status IN ('RECEIVED','WAITING_REFERENCE','APPLIED','CONFLICT','FAILED')),
  attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
  last_error TEXT,
  conflict_data JSONB,
  received_at TIMESTAMPTZ NOT NULL,
  applied_at TIMESTAMPTZ,
  UNIQUE (tenant_id, source_service, event_id),
  UNIQUE (tenant_id, event_row_id)
);
CREATE INDEX inbox_retry_idx ON inbox_events (tenant_id, status, received_at) WHERE status IN ('RECEIVED','WAITING_REFERENCE','FAILED');
