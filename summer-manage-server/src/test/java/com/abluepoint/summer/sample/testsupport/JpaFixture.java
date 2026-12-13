package com.abluepoint.summer.sample.testsupport;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/** Exercise the same JPA transaction boundary in standalone SMTP and network tests. */
public class JpaFixture implements AutoCloseable {
    private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

    @EnableTransactionManagement
    static class Transactions {}

    public JpaQueries open(DataSource source) {
        return open(source, context -> {});
    }

    public JpaQueries open(DataSource source, java.util.function.Consumer<AnnotationConfigApplicationContext> configure) {
        var context = new AnnotationConfigApplicationContext();
        contexts.add(context);
        context.register(Transactions.class);
        context.registerBean(EntityManagerFactory.class, () -> {
            var configuration = new org.hibernate.cfg.Configuration();
            configuration.getProperties().put("hibernate.connection.datasource", source);
            return configuration.buildSessionFactory();
        });
        context.registerBean(JpaTransactionManager.class, () ->
                new JpaTransactionManager(context.getBean(EntityManagerFactory.class)));
        context.registerBean(JpaQueries.class, () -> new JpaQueries(
                SharedEntityManagerCreator.createSharedEntityManager(context.getBean(EntityManagerFactory.class))));
        configure.accept(context);
        context.refresh();
        return context.getBean(JpaQueries.class);
    }

    @Override public void close() {
        contexts.forEach(AnnotationConfigApplicationContext::close);
    }
}
