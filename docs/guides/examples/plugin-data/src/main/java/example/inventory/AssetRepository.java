package example.inventory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.List;

@Repository
public class AssetRepository {
    public record Asset(String id, String name, long version) {}
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    public AssetRepository(DataSource dataSource, JdbcTemplate jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    public List<Asset> list() {
        return jdbc.query("select id, name, version from asset order by name, id",
                (rs, row) -> new Asset(rs.getString("id"), rs.getString("name"), rs.getLong("version")));
    }

    public Asset find(String id) {
        return jdbc.queryForObject("select id, name, version from asset where id=?",
                (rs, row) -> new Asset(rs.getString(1), rs.getString(2), rs.getLong(3)), id);
    }

    public void create(String id, String name) throws SQLException {
        try (var connection = dataSource.getConnection();
             var insert = connection.prepareStatement("insert into asset(id, name, version) values (?, ?, 1)")) {
            insert.setString(1, id);
            insert.setString(2, name);
            insert.executeUpdate();
        }
    }

    public boolean rename(String id, String name, long version) {
        return jdbc.update("update asset set name=?, version=version+1 where id=? and version=?",
                name, id, version) == 1;
    }

    public boolean remove(String id, long version) {
        return jdbc.update("delete from asset where id=? and version=?", id, version) == 1;
    }
}
