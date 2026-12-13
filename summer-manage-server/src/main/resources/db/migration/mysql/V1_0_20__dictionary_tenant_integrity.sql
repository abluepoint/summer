-- V189 made dictionary codes globally unique and moved existing rows to the platform.
-- Keep that identity while checking the owner on every child reference.
ALTER TABLE summer_dictionary_item
    DROP FOREIGN KEY fk_dictionary_global_item_type,
    ADD CONSTRAINT fk_dictionary_item_owner FOREIGN KEY (tenant_id,dictionary_code)
        REFERENCES summer_dictionary_type(tenant_id,code);

ALTER TABLE summer_dictionary_group
    DROP FOREIGN KEY fk_dictionary_global_group_type,
    ADD CONSTRAINT fk_dictionary_group_owner FOREIGN KEY (tenant_id,dictionary_code)
        REFERENCES summer_dictionary_type(tenant_id,code);

ALTER TABLE summer_dictionary_group_member
    DROP FOREIGN KEY fk_dictionary_global_member_group,
    DROP FOREIGN KEY fk_dictionary_global_member_item,
    ADD CONSTRAINT fk_dictionary_group_member_owner FOREIGN KEY (tenant_id,dictionary_code,group_id)
        REFERENCES summer_dictionary_group(tenant_id,dictionary_code,id) ON DELETE CASCADE,
    ADD CONSTRAINT fk_dictionary_item_member_owner FOREIGN KEY (tenant_id,dictionary_code,item_id)
        REFERENCES summer_dictionary_item(tenant_id,dictionary_code,id) ON DELETE CASCADE;
