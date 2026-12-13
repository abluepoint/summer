package com.abluepoint.summer.sample.persistence;

import static org.assertj.core.api.Assertions.*;

import com.abluepoint.summer.sample.testsupport.JpaFixture;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class JpaQueriesTest {
    @Test void bindsScopedValuesAndRollsBackAllBatchesOnALateConflict() {
        var source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        try (var fixture = new JpaFixture()) {
            var db = fixture.open(source);
            db.update("create table grants_test (owner_id varchar(40), target integer primary key)");
            String insert = "insert into grants_test (owner_id,target) values ";
            var targets = IntStream.range(0, 201).boxed().toList();
            db.insertAssociations(insert, List.of(200), "other");
            assertThatThrownBy(() -> db.insertAssociations(insert, targets, "owner"))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThat(db.queryForObject("select count(*) from grants_test", Integer.class)).isOne();
            db.update("delete from grants_test");
            db.insertAssociations(insert, targets, "!_%");
            db.update("update grants_test set owner_id=? where target=?", null, 1);
            assertThat(db.queryForList("select target from grants_test where target in (:ids) and owner_id like :term escape '!'",
                    Map.of("ids", List.of(0, 1, 2), "term", JpaQueries.contains("!_%"), "unused", 5), Integer.class))
                    .containsExactlyInAnyOrder(0, 2);
            assertThat(db.queryForMap("select owner_id from grants_test where target=?", 1)).containsEntry("owner_id", null);
        } finally {
            source.shutdown();
        }
    }
}
