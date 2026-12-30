-- A missing value keeps the built-in placement for menus published by older clients.
ALTER TABLE summer_menu_manifest_item
    ADD COLUMN navigation_area VARCHAR(12) NULL,
    ADD CONSTRAINT ck_summer_menu_navigation_area
        CHECK (navigation_area IN ('INHERIT', 'BUSINESS', 'SETTINGS'));
