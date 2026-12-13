package com.abluepoint.summer.sample.systemsettings;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.ApplicationIcon;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.SystemLogoLocation;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
class SystemSettings {
    static final String PUBLIC_PATH = "/public/system-settings";

    record Branding(String name, String filingInformation, String logoUrl) {}
    record Settings(Branding branding, long revision, boolean logoStorageConfigured) {}
    private record Stored(String name, String filingInformation, SystemLogoLocation logo, long revision) {
        Branding branding() {
            String logoUrl = logo == null ? null : PUBLIC_PATH + "/logo?revision=" + revision;
            return new Branding(name, filingInformation, logoUrl);
        }
    }

    private final JpaQueries db;
    private final FileStoragePolicies policies;

    SystemSettings(JpaQueries db, FileStoragePolicies policies) {
        this.db = db;
        this.policies = policies;
    }

    Settings settings() {
        return settings(current());
    }

    @com.abluepoint.summer.cache.SummerCacheable(name = "public-branding", key = "current")
    public Branding branding() {
        return current().branding();
    }

    private Settings settings(Stored value) {
        return new Settings(value.branding(), value.revision(), policies.systemLogo().repositoryId() != null);
    }

    byte[] logo() {
        var logo = current().logo();
        return logo == null ? null : policies.readSystemLogo(logo);
    }

    @Transactional
    @com.abluepoint.summer.cache.SummerCacheEvict(name = "public-branding", key = "current")
    public Settings save(String name, String filingInformation, long revision, MultipartFile file, boolean removeLogo) {
        if (file != null && removeLogo)
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择上传或移除系统 Logo");
        var current = current();
        if (current.revision() != revision) throw conflict();

        var logo = removeLogo ? null : current.logo();
        if (file != null) {
            byte[] thumbnail;
            try {
                thumbnail = ApplicationIcon.thumbnail(file);
            } catch (IllegalArgumentException invalidImage) {
                throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT,
                        "系统 Logo 须为不超过 2 MB 的正方形 JPG 或 PNG，边长须为 240–4096 像素");
            }
            logo = policies.storeSystemLogo(thumbnail);
        }
        var saved = new Stored(name.strip(), filingInformation.strip(), logo, revision + 1);
        int updated = db.update("""
                update summer_system_settings set name=?, filing_information=?, logo_repository_id=?, logo_key=?, revision=?
                where id=1 and revision=?
                """, saved.name(), saved.filingInformation(), logo == null ? null : logo.repositoryId(),
                logo == null ? null : logo.key(), saved.revision(), revision);
        if (updated == 0) throw conflict();
        if (current.logo() != null && (removeLogo || file != null))
            policies.removeSystemLogoAfterCommit(current.logo());
        return settings(saved);
    }

    private Stored current() {
        return db.queryForObject("""
                select name, filing_information, logo_repository_id, logo_key, revision from summer_system_settings where id=1
                """, (row, index) -> new Stored(row.getString(1), row.getString(2),
                row.getString(3) == null ? null : new SystemLogoLocation(row.getString(3), row.getString(4)), row.getLong(5)));
    }

    private static SummerException conflict() {
        return SummerException.withMessage(CommonReturnCode.CONFLICT, "系统设置已更新，请重新加载后再保存");
    }
}
