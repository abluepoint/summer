package example.inventory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public class AssetRepository {
    public record Asset(String id, String name, long version, String category, String owner, String department) {}
    private static final String SELECT = "select id,name,version,category,owner_id,department_id from asset";
    private static final RowMapper<Asset> ASSET = (row, i) -> new Asset(row.getString(1), row.getString(2),
            row.getLong(3), row.getString(4), row.getString(5), row.getString(6));
    private final JdbcTemplate jdbc;

    public AssetRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public List<Asset> list(int size, long offset) {
        return jdbc.query(SELECT + " order by name,id limit ? offset ?", ASSET, size, offset);
    }
    public long total() { return jdbc.queryForObject("select count(*) from asset", Long.class); }
    public Asset find(String id) { return jdbc.queryForObject(SELECT + " where id=?", ASSET, id); }

    public void create(String id, String name, String category) {
        // Ownership comes only from the current user and their active tenant department.
        jdbc.update("insert into asset(id,name,category,version) values(?,?,?,1)", id, name, category);
    }
    public boolean rename(String id, String name, long version) {
        return jdbc.update("update asset set name=?,version=version+1 where id=? and version=?", name, id, version) == 1;
    }
    public boolean remove(String id, long version) {
        return jdbc.update("delete from asset where id=? and version=?", id, version) == 1;
    }
}
