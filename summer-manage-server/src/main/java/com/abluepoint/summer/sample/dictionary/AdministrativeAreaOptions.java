package com.abluepoint.summer.sample.dictionary;

import java.util.List;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Component;

@Component
public class AdministrativeAreaOptions {
    public record Area(String id, String name, String parentId, int level) {}

    private final JpaQueries db;

    AdministrativeAreaOptions(JpaQueries db) { this.db = db; }

    public List<Area> list(String parent, String level) {
        if (parent == null && (level == null || level.equals("1")))
            return areaRows("select id,name,parent_id,area_level from summer_administrative_division where area_level=1 order by code,id");
        if (parent != null && "2".equals(level)) {
            // Direct-administered counties share a city column and load only when it is expanded.
            return areaRows("""
                    select id,name,parent_id,area_level from summer_administrative_division where parent_id=? and area_level=2
                    union all select p.id,case when p.name like '%市' then p.name else '省直辖县级行政区划' end,p.id,2
                    from summer_administrative_division p where p.id=? and p.area_level=1
                    and exists(select 1 from summer_administrative_division d where d.parent_id=p.id and d.area_level=3)
                    order by id
                    """, parent, parent);
        }
        if (parent != null && "3".equals(level))
            return areaRows("""
                    select id,name,parent_id,area_level from summer_administrative_division where parent_id=?
                    and area_level in (3,4) order by code,id
                    """, parent);
        throw com.abluepoint.summer.common.error.SummerException.withMessage(
                com.abluepoint.summer.common.error.CommonReturnCode.INVALID_ARGUMENT, "请选择对应的上级区划");
    }

    private List<Area> areaRows(String sql, Object... args) {
        return db.query(sql, (rs, i) -> new Area(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4)), args);
    }

}
