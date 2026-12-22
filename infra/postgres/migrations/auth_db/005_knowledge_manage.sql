BEGIN;
SET LOCAL ROLE ragpos_auth_app;

-- Chủ hộ tải tài liệu cửa hàng lên cho trợ lý và hỏi đáp trên các tài liệu đó.
INSERT INTO permissions (permission_code, service_name, description) VALUES
    ('knowledge.manage', 'knowledge', 'Quản lý tài liệu cửa hàng cho trợ lý và hỏi đáp trên các tài liệu đó')
ON CONFLICT (permission_code) DO NOTHING;

INSERT INTO role_permissions (role_code, permission_code) VALUES ('OWNER', 'knowledge.manage')
ON CONFLICT (role_code, permission_code) DO NOTHING;

INSERT INTO ragpos_meta.schema_migrations (version) VALUES ('005_knowledge_manage')
ON CONFLICT (version) DO NOTHING;
COMMIT;
