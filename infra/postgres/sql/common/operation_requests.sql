-- Word §5.2.10: local copy; identifiers from other services are logical references.
CREATE TABLE operation_requests (
  operation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL,
  operation_type VARCHAR(60) NOT NULL,
  request_key VARCHAR(128) NOT NULL,
  request_hash VARCHAR(64) NOT NULL,
  actor_user_id UUID,
  source_service VARCHAR(50),
  status VARCHAR(25) NOT NULL CHECK (status IN ('PROCESSING','SUCCEEDED','FAILED','NEEDS_RECONCILIATION')),
  result_data JSONB,
  error_message TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, operation_type, request_key),
  UNIQUE (tenant_id, operation_id)
);
