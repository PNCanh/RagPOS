-- Baseline PostgreSQL 16, Word sections 5.2.2.1-5.2.2.11.
-- UUID values may be supplied by the owning service; defaults support local development.
CREATE TABLE tenants (
    tenant_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    business_name VARCHAR(200) NOT NULL CHECK (btrim(business_name) <> ''),
    tax_code VARCHAR(30) NOT NULL UNIQUE CHECK (btrim(tax_code) <> ''),
    phone VARCHAR(25) NOT NULL CHECK (btrim(phone) <> ''),
    address TEXT NOT NULL CHECK (btrim(address) <> ''),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','ACTIVE','LOCKED','EXPIRED')),
    time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Ho_Chi_Minh',
    currency CHAR(3) NOT NULL DEFAULT 'VND',
    service_expires_at TIMESTAMPTZ,
    auth_version BIGINT NOT NULL DEFAULT 0 CHECK (auth_version >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE roles (
    role_code VARCHAR(30) PRIMARY KEY
        CHECK (role_code IN ('SYSTEM_ADMIN','OWNER','MANAGER','SALES_STAFF','WAREHOUSE_STAFF')),
    role_name VARCHAR(100) NOT NULL,
    scope VARCHAR(10) NOT NULL CHECK (scope IN ('SYSTEM','TENANT')),
    description TEXT,
    CHECK ((role_code = 'SYSTEM_ADMIN' AND scope = 'SYSTEM') OR
           (role_code <> 'SYSTEM_ADMIN' AND scope = 'TENANT'))
);
INSERT INTO roles (role_code,role_name,scope) VALUES
    ('SYSTEM_ADMIN','Quản trị hệ thống','SYSTEM'),
    ('OWNER','Chủ hộ kinh doanh','TENANT'),
    ('MANAGER','Quản lý','TENANT'),
    ('SALES_STAFF','Nhân viên bán hàng','TENANT'),
    ('WAREHOUSE_STAFF','Nhân viên kho','TENANT');

CREATE TABLE users (
    user_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID REFERENCES tenants(tenant_id) ON DELETE RESTRICT,
    role_code VARCHAR(30) NOT NULL REFERENCES roles(role_code) ON DELETE RESTRICT,
    full_name VARCHAR(150) NOT NULL CHECK (btrim(full_name) <> ''),
    email_normalized VARCHAR(254) UNIQUE,
    phone_normalized VARCHAR(25) UNIQUE,
    password_hash TEXT NOT NULL,
    pin_hash TEXT,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','LOCKED','DISABLED')),
    password_fail_count INTEGER NOT NULL DEFAULT 0 CHECK (password_fail_count >= 0),
    pin_fail_count INTEGER NOT NULL DEFAULT 0 CHECK (pin_fail_count >= 0),
    locked_until TIMESTAMPTZ,
    must_change_password BOOLEAN NOT NULL DEFAULT false,
    must_setup_pin BOOLEAN NOT NULL DEFAULT false,
    auth_version BIGINT NOT NULL DEFAULT 0 CHECK (auth_version >= 0),
    last_login_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,user_id),
    CHECK (email_normalized IS NOT NULL OR phone_normalized IS NOT NULL),
    CHECK (email_normalized IS NULL OR btrim(email_normalized) <> ''),
    CHECK (phone_normalized IS NULL OR btrim(phone_normalized) <> ''),
    CHECK ((role_code = 'SYSTEM_ADMIN' AND tenant_id IS NULL) OR
           (role_code <> 'SYSTEM_ADMIN' AND tenant_id IS NOT NULL))
);
CREATE INDEX users_tenant_role_idx ON users (tenant_id,role_code,status);
-- Word section 5.2.12 leaves the number of owners open. No single-owner index is imposed.

CREATE TABLE permissions (
    permission_code VARCHAR(80) PRIMARY KEY,
    service_name VARCHAR(50) NOT NULL,
    description TEXT NOT NULL
);
CREATE TABLE role_permissions (
    role_code VARCHAR(30) NOT NULL REFERENCES roles(role_code) ON DELETE RESTRICT,
    permission_code VARCHAR(80) NOT NULL REFERENCES permissions(permission_code) ON DELETE RESTRICT,
    PRIMARY KEY (role_code,permission_code)
);
CREATE TABLE user_permissions (
    tenant_id UUID NOT NULL,
    user_id UUID NOT NULL,
    permission_code VARCHAR(80) NOT NULL REFERENCES permissions(permission_code) ON DELETE RESTRICT,
    effect VARCHAR(10) NOT NULL CHECK (effect IN ('ALLOW','DENY')),
    granted_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,user_id,permission_code),
    FOREIGN KEY (tenant_id,user_id) REFERENCES users(tenant_id,user_id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id,granted_by) REFERENCES users(tenant_id,user_id) ON DELETE RESTRICT
);

CREATE TABLE auth_sessions (
    session_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    refresh_token_hash TEXT NOT NULL UNIQUE,
    user_auth_version BIGINT NOT NULL CHECK (user_auth_version >= 0),
    tenant_auth_version BIGINT CHECK (tenant_auth_version >= 0),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    revoke_reason TEXT,
    last_used_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,session_id),
    CHECK (expires_at > created_at),
    CHECK ((tenant_id IS NULL AND tenant_auth_version IS NULL) OR
           (tenant_id IS NOT NULL AND tenant_auth_version IS NOT NULL))
);
CREATE INDEX auth_sessions_user_idx ON auth_sessions (user_id,expires_at);

CREATE TABLE recovery_challenges (
    challenge_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    user_id UUID NOT NULL,
    channel VARCHAR(10) NOT NULL CHECK (channel IN ('EMAIL','SMS')),
    destination VARCHAR(254) NOT NULL,
    code_hash TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,challenge_id),
    FOREIGN KEY (tenant_id,user_id) REFERENCES users(tenant_id,user_id) ON DELETE RESTRICT,
    CHECK (expires_at > created_at)
);
CREATE INDEX recovery_challenges_user_idx ON recovery_challenges (tenant_id,user_id,expires_at);

CREATE TABLE password_history (
    history_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID,
    user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    password_hash TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,history_id)
);
CREATE INDEX password_history_user_idx ON password_history (user_id,created_at DESC);

CREATE TABLE auth_audit_logs (
    audit_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID,
    actor_user_id UUID REFERENCES users(user_id) ON DELETE RESTRICT,
    target_user_id UUID REFERENCES users(user_id) ON DELETE RESTRICT,
    action VARCHAR(60) NOT NULL,
    source_service VARCHAR(50),
    result VARCHAR(15) NOT NULL CHECK (result IN ('SUCCEEDED','FAILED')),
    details JSONB,
    occurred_at TIMESTAMPTZ NOT NULL,
    UNIQUE (tenant_id,audit_id)
);
CREATE INDEX auth_audit_logs_tenant_idx ON auth_audit_logs (tenant_id,occurred_at DESC);

CREATE TABLE security_policies (
    policy_key VARCHAR(80) PRIMARY KEY,
    policy_value JSONB NOT NULL,
    modified_by UUID NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A single-column FK cannot compare nullable tenant IDs. IS DISTINCT FROM handles SYSTEM scope.
CREATE FUNCTION check_auth_user_tenant() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE expected_tenant UUID;
BEGIN
    SELECT tenant_id INTO expected_tenant FROM users WHERE user_id = NEW.user_id FOR KEY SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Unknown user_id' USING ERRCODE = '23503';
    END IF;
    IF NEW.tenant_id IS DISTINCT FROM expected_tenant THEN
        RAISE EXCEPTION 'tenant_id must match the user tenant (including NULL)' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER auth_sessions_tenant_guard BEFORE INSERT OR UPDATE ON auth_sessions
    FOR EACH ROW EXECUTE FUNCTION check_auth_user_tenant();
CREATE TRIGGER password_history_tenant_guard BEFORE INSERT OR UPDATE ON password_history
    FOR EACH ROW EXECUTE FUNCTION check_auth_user_tenant();

-- Ownership identifiers remain stable so existing sessions and audit references cannot drift.
CREATE FUNCTION prevent_user_tenant_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.tenant_id IS DISTINCT FROM OLD.tenant_id THEN
        RAISE EXCEPTION 'A user cannot be moved to another tenant; create a new user instead' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER users_tenant_immutable BEFORE UPDATE OF tenant_id ON users
    FOR EACH ROW EXECUTE FUNCTION prevent_user_tenant_change();

CREATE FUNCTION check_recovery_owner() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM users WHERE user_id = NEW.user_id AND tenant_id = NEW.tenant_id AND role_code = 'OWNER') THEN
        RAISE EXCEPTION 'Password recovery requires an OWNER in the same tenant' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER recovery_owner_guard BEFORE INSERT OR UPDATE OF user_id,tenant_id ON recovery_challenges
    FOR EACH ROW EXECUTE FUNCTION check_recovery_owner();

CREATE FUNCTION check_policy_admin() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM users WHERE user_id = NEW.modified_by AND role_code = 'SYSTEM_ADMIN') THEN
        RAISE EXCEPTION 'security_policies.modified_by must be SYSTEM_ADMIN' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER security_policy_admin_guard BEFORE INSERT OR UPDATE ON security_policies
    FOR EACH ROW EXECUTE FUNCTION check_policy_admin();

CREATE FUNCTION preserve_auth_audit() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Auth audit logs are immutable' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER auth_audit_immutable BEFORE UPDATE OR DELETE ON auth_audit_logs
    FOR EACH ROW EXECUTE FUNCTION preserve_auth_audit();

-- Defer activation validation until COMMIT, allowing tenant+owner registration in one transaction.
CREATE FUNCTION check_tenant_activation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM tenants WHERE tenant_id = NEW.tenant_id AND status = 'ACTIVE')
       AND NOT EXISTS (SELECT 1 FROM users WHERE tenant_id = NEW.tenant_id AND role_code = 'OWNER' AND status = 'ACTIVE') THEN
        RAISE EXCEPTION 'An ACTIVE tenant requires an ACTIVE OWNER' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER tenant_activation_guard AFTER INSERT OR UPDATE OF status ON tenants
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_tenant_activation();
-- Authentication, ALLOW/DENY resolution, OTP one-time use, password hashing, policy values,
-- auth_version increments and immediate token revocation are responsibilities of the Auth service.
