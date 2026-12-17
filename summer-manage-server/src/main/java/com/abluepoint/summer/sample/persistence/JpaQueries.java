package com.abluepoint.summer.sample.persistence;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.Tuple;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.data.jpa.repository.query.EscapeCharacter;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedCaseInsensitiveMap;

/** Native queries for the management schema. Keep database column labels for existing read models. */
@Repository
public class JpaQueries {
    private static final EscapeCharacter LIKE = EscapeCharacter.of('!');

    /** For bound LIKE parameters with ESCAPE '!'. */
    public static String contains(String literal) {
        return "%" + prefix(literal);
    }

    public static String prefix(String literal) {
        return LIKE.escape(literal) + "%";
    }

    private final EntityManager entities;

    public JpaQueries(EntityManager entities) {
        this.entities = entities;
    }

    private static Query bind(Query query, Object[] args) {
        if (args.length == 1 && args[0] instanceof Map<?, ?> bindings) {
            // A data scope can supply more bindings than the selected predicate uses.
            for (var parameter : query.getParameters()) {
                String name = parameter.getName();
                if (!bindings.containsKey(name)) throw new IllegalArgumentException("Missing parameter " + name);
                query.setParameter(name, bindings.get(name));
            }
        } else {
            for (int i = 0; i < args.length; i++) query.setParameter(i + 1, args[i]);
        }
        return query;
    }

    @Transactional
    public int update(String sql, Object... args) {
        try {
            return bind(entities.createNativeQuery(sql), args).executeUpdate();
        } catch (ConstraintViolationException failure) {
            if (failure.getKind() == ConstraintViolationException.ConstraintKind.UNIQUE)
                throw new DuplicateKeyException("Duplicate key", failure);
            throw failure;
        }
    }

    @Transactional
    public void insertAssociations(String insert, Collection<?> targets, String... owners) {
        String row = "(" + "?,".repeat(owners.length) + "?)";
        var iterator = targets.iterator();
        while (iterator.hasNext()) {
            var args = new ArrayList<>();
            int count = 0;
            while (iterator.hasNext() && count < 200) {
                Collections.addAll(args, owners);
                args.add(iterator.next());
                count++;
            }
            update(insert + String.join(",", Collections.nCopies(count, row)), args.toArray());
        }
    }

    @SuppressWarnings("unchecked")
    private List<Tuple> rows(String sql, Object[] args) {
        return bind(entities.createNativeQuery(sql, Tuple.class), args).getResultList();
    }

    public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
        var tuples = rows(sql, args);
        var result = new java.util.ArrayList<T>(tuples.size());
        for (var tuple : tuples) result.add(mapper.map(new Row(tuple), result.size()));
        return result;
    }

    public void query(String sql, Consumer<Row> consumer, Object... args) {
        for (var tuple : rows(sql, args)) consumer.accept(new Row(tuple));
    }

    public <T> List<T> query(String sql, Map<String, ?> args, RowMapper<T> mapper) {
        return query(sql, mapper, args);
    }

    public <T> T queryForObject(String sql, RowMapper<T> mapper, Object... args) {
        return DataAccessUtils.nullableSingleResult(query(sql, mapper, args));
    }

    public <T> T queryForObject(String sql, Class<T> type, Object... args) {
        return DataAccessUtils.nullableSingleResult(queryForList(sql, type, args));
    }

    public <T> T queryForObject(String sql, Map<String, ?> args, Class<T> type) {
        return queryForObject(sql, type, args);
    }

    public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
        return query(sql, (row, i) -> row.getObject(1, type), args);
    }

    public <T> List<T> queryForList(String sql, Map<String, ?> args, Class<T> type) {
        return queryForList(sql, type, args);
    }

    public List<Map<String, Object>> queryForList(String sql, Object... args) {
        return query(sql, (row, i) -> {
            Map<String, Object> values = new LinkedCaseInsensitiveMap<>();
            for (var element : row.tuple().getElements()) {
                String name = element.getAlias();
                values.put(name, row.getObject(name, Object.class));
            }
            return values;
        }, args);
    }

    public Map<String, Object> queryForMap(String sql, Object... args) {
        return DataAccessUtils.requiredSingleResult(queryForList(sql, args));
    }

    @FunctionalInterface
    public interface RowMapper<T> {
        T map(Row row, int index);
    }

    /** Native result types vary by dialect. Numeric column references start at one. */
    public record Row(Tuple tuple) {
        public <T> T getObject(Object column, Class<T> type) {
            Object value = column instanceof Integer index ? tuple.get(index - 1) : tuple.get((String) column);
            try {
                if (value instanceof Clob text) value = text.getSubString(1, Math.toIntExact(text.length()));
                if (value instanceof Blob bytes) value = bytes.getBytes(1, Math.toIntExact(bytes.length()));
            } catch (SQLException failure) {
                throw new DataRetrievalFailureException("Cannot read column " + column, failure);
            }
            if (type == Boolean.class && value instanceof Number n) value = n.intValue() != 0;
            if (type == Timestamp.class && value instanceof java.time.OffsetDateTime date) value = Timestamp.from(date.toInstant());
            if (type == Timestamp.class && value instanceof Instant instant) value = Timestamp.from(instant);
            if (type == Timestamp.class && value instanceof LocalDateTime date) value = Timestamp.valueOf(date);
            if (type == LocalDate.class && value instanceof java.sql.Date date) value = date.toLocalDate();
            if (value == null || type.isInstance(value)) return type.cast(value);
            return DefaultConversionService.getSharedInstance().convert(value, type);
        }

        public String getString(Object column) { return getObject(column, String.class); }
        public long getLong(Object column) { return getObject(column, Long.class); }
        public int getInt(Object column) { return getObject(column, Integer.class); }
        public boolean getBoolean(Object column) { return Boolean.TRUE.equals(getObject(column, Boolean.class)); }
        public Instant getInstant(Object column) {
            Timestamp value = getObject(column, Timestamp.class);
            return value == null ? null : value.toInstant();
        }
        public byte[] getBytes(String column) { return getObject(column, byte[].class); }
    }
}
