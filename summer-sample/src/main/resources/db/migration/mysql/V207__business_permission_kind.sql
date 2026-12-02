-- Preserve all existing identities, grants and resource bindings.
ALTER TABLE summer_permission ADD CONSTRAINT ck_business_permission_type
    CHECK (type IN ('BUSINESS', 'INTERFACE', 'MENU', 'DATA'));
ALTER TABLE summer_permission DROP CONSTRAINT ck_permission_type;
