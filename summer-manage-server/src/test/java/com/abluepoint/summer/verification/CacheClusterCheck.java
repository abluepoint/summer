package com.abluepoint.summer.verification;

import com.abluepoint.summer.cache.*;
import com.abluepoint.summer.sample.SummerSampleApplication;
import com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.testsupport.NativeDatabaseEvidence;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Run :summer-manage-server:cacheClusterCheck with CACHE_TEST_MYSQL and CACHE_TEST_REDIS. */
public final class CacheClusterCheck {
    private static final String MYSQL = "jdbc:mysql://127.0.0.1:3306/";
    private static final String USER = "cache-observer";
    private static final String PATH = "/api/v1/platform/system-parameters";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROTOCOL = "CACHE_CHECK ";
    private static String env(String name) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) throw new IllegalStateException("Missing " + name);
        return v;
    }

    private static void check(boolean ok, String context) {
        if (!ok) throw new AssertionError(context);
        System.out.println(PROTOCOL + context);
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            String schema = env("CACHE_CHECK_SCHEMA");
            if (!schema.matches("summer_cache_[0-9a-f]{32}")) throw new IllegalArgumentException();
            try (var app = start(schema,"A",env("CACHE_CHECK_LOGIN"))) { writer(app); }
            return;
        }
        env("CACHE_TEST_REDIS");
        String schema = NativeDatabaseEvidence.claim(CacheClusterCheck.class,
                "summer_cache_" + UUID.randomUUID().toString().replace("-",""));
        try (var c = DriverManager.getConnection(MYSQL,"root",env("CACHE_TEST_MYSQL"));
             var statement = c.createStatement()) {
            statement.execute("create database " + schema + " character set utf8mb4");
            NativeDatabaseEvidence.created(CacheClusterCheck.class,schema);
            try {
                String login = "SomE!2" + UUID.randomUUID();
                try (var app = start(schema,"B",login)) {
                    try { verify(app,schema,login); }
                    finally {
                        app.getBean("summerCacheWorker",org.springframework.context.SmartLifecycle.class).stop();
                        clear(app,schema);
                    }
                }
            } finally {
                statement.execute("drop database " + schema);
                try (var rs = statement.executeQuery("select count(*) from information_schema.schemata where schema_name='" + schema + "'")) {
                    check(rs.next() && rs.getInt(1)==0,"MySQL fixture removed");
                }
                NativeDatabaseEvidence.removed(schema);
            }
        }
    }

    private static ConfigurableApplicationContext start(String schema,String node,String password) {
        var app = new SpringApplication(SummerSampleApplication.class);
        app.addInitializers(ctx -> ctx.getBeanFactory().registerSingleton("fixtureFilter",new TypeExcludeFilter() {
            @Override public boolean match(org.springframework.core.type.classreading.MetadataReader reader,
                    org.springframework.core.type.classreading.MetadataReaderFactory factory) throws IOException {
                return reader.getResource().getURL().toString().contains("/classes/java/test/");
            }
        }));
        System.setProperty("spring.datasource.password",env("CACHE_TEST_MYSQL"));
        System.setProperty("spring.data.redis.password",env("CACHE_TEST_REDIS"));
        System.setProperty("summer.security.authorization-server.user.password",password);
        return app.run("--server.address=127.0.0.1","--server.port=0","--spring.main.banner-mode=off",
                "--logging.level.root=ERROR","--spring.sql.init.mode=never",
                "--spring.datasource.url="+MYSQL+schema+"?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
                "--spring.datasource.username=root","--spring.flyway.enabled=true",
                "--spring.flyway.locations=classpath:db/migration/mysql",
                "--spring.jpa.hibernate.ddl-auto=none","--spring.jpa.open-in-view=false",
                "--spring.jpa.properties.hibernate.generate_statistics=true",
                "--spring.data.redis.host=127.0.0.1","--spring.data.redis.port=6379",
                "--spring.data.redis.username=default",
                "--summer.security.storage.keys=memory","--summer.security.storage.session=memory",
                "--summer.security.authorization-server.user.username="+USER,
                "--summer.sample.resilience.timeout=5s","--summer.sample.cache.node-id="+schema+node,
                "--summer.cache.namespace="+schema,"--summer.cache.mode=two-level","--summer.cache.worker=" + node.equals("B"),"--summer.cache.sync-interval=3m",
                "--summer.cache.regions.probe.scope=tenant","--summer.cache.regions.probe.max-staleness=5m");
    }

    private static void clear(ConfigurableApplicationContext app,String schema) {
        var redis = app.getBean(StringRedisTemplate.class);
        String prefix = "summer:cache:v2:{" + CacheScope.digest(schema) + "}:";
        List<String> keys = new ArrayList<>();
        try (var cursor = redis.scan(org.springframework.data.redis.core.ScanOptions.scanOptions().match(prefix+"*").build())) {
            cursor.forEachRemaining(k -> {if (k.startsWith(prefix)) keys.add(k);});
        }
        if (!keys.isEmpty()) redis.delete(keys);
        try (var cursor = redis.scan(org.springframework.data.redis.core.ScanOptions.scanOptions().match(prefix+"*").build())) {
            check(!cursor.hasNext(),"Redis fixture removed");
        }
    }

    private static void writer(ConfigurableApplicationContext app) throws Exception {
        var cache = app.getBean(SummerCacheManager.class);
        var jdbc = app.getBean(JdbcTemplate.class);
        var tx = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
        var input = new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        var alpha = CacheScope.tenant("alpha");
        check("v1".equals(cache.get(alpha,"probe","same",String.class,()->"bad")),"L2 warm on A");
        var http = new Browser(app,env("CACHE_CHECK_LOGIN"));
        check(http.send("GET",PATH+"/cache.test",null,200).contains("first"),"HTTP warm on A");
        for (String cmd; (cmd=input.readLine()) != null;) {
            switch (cmd) {
                case "update" -> {
                    http.send("PATCH",PATH+"/cache.test","{\"version\":0,\"value\":\"second\"}",200);
                    tx.executeWithoutResult(s -> {
                        jdbc.update("update cache_probe set body='v2' where tenant='alpha'");
                        cache.evict(alpha,"probe","same");
                    });
                    cache.dispatch();
                    check(true,"committed");
                }
                case "revoke" -> {
                    tx.executeWithoutResult(s -> {
                        int removed=jdbc.update("delete from summer_permission_user_role where domain_key='PLATFORM:platform' and username=?",USER);
                        if (removed<1 || jdbc.update("update summer_authorization_domain set revision=revision+1 where domain_key='PLATFORM:platform'")!=1)
                            throw new IllegalStateException("no current assignment");
                    });
                    check(true,"revoked");
                }
                case "stop" -> { return; }
                default -> throw new IllegalArgumentException();
            }
        }
    }

    private static void verify(ConfigurableApplicationContext app,String schema,String login) throws Exception {
        var db = app.getBean(JdbcTemplate.class);
        var tx = app.getBean(PlatformTransactionManager.class);
        var grants = new BusinessManagedAuthorizationTestFixture(db,tx,app.getBean(ManagedInterfaceResources.class));
        grants.configuration("alpha","system-parameters",false,USER);
        db.execute("create table cache_probe(tenant varchar(32) primary key, body varchar(32))");
        db.update("insert into cache_probe values('alpha','v1'),('beta','other')");
        var reader = new Browser(app,login);
        reader.send("POST",PATH,"{\"key\":\"cache.test\",\"type\":\"STRING\",\"value\":\"first\"}",201);
        check(reader.send("GET",PATH+"/cache.test",null,200).contains("first"),"HTTP warm on B");
        String bearer = signedToken(app);
        reader.bearer(bearer,200);
        var managed = app.getBean(SummerCacheManager.class);
        var workers = app.getBean("summerCacheWorker",org.springframework.context.SmartLifecycle.class);
        check(workers.isRunning(),"background synchronization active");
        reader.send("GET","/public/system-settings",null,200);
        long warm = managed.statistics().localHits();
        var sql = app.getBean(jakarta.persistence.EntityManagerFactory.class)
                .unwrap(org.hibernate.SessionFactory.class).getStatistics();
        long beforeBranding = sql.getPrepareStatementCount();
        reader.send("GET","/public/system-settings",null,200);
        long brandingStatements = sql.getPrepareStatementCount() - beforeBranding;
        check(managed.statistics().localHits() > warm,"public branding annotation hit, HTTP Hibernate statements="+brandingStatements);
        long beforeAnonymous = sql.getPrepareStatementCount();
        var anonymous = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create(reader.base+"/public/system-settings")).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.discarding());
        check(anonymous.statusCode()==200,"anonymous public HTTP Hibernate statements="
                + (sql.getPrepareStatementCount()-beforeAnonymous));
        long beforeProtected = sql.getPrepareStatementCount();
        var previous = managed.statistics();
        reader.send("GET",PATH+"/cache.test",null,200);
        var after = managed.statistics();
        check(after.localHits()>previous.localHits() && after.loads()==previous.loads(),
                "protected HTTP Hibernate statements="+(sql.getPrepareStatementCount()-beforeProtected)
                +" L1="+(after.localHits()-previous.localHits())+" loader calls=0");
        var counts = new Counters(app,schema);
        var cache = counts.manager;
        var alpha = CacheScope.tenant("alpha");
        var beta = CacheScope.tenant("beta");
        check("v1".equals(counts.read("alpha")) && "other".equals(counts.read("beta")),"two tenants one key");
        check(counts.redis.get()>0 && counts.sql.get()>0,"cold path counters active");
        counts.redis.set(0); counts.sql.set(0);
        long start = System.nanoTime();
        for (int i=0;i<100000;i++) {
            if (!"v1".equals(counts.read("alpha"))) throw new AssertionError("stale L1");
        }
        check(counts.redis.get()==0 && counts.sql.get()==0 && cache.statistics().localHits()==100000,
                "L1 hits=100000 Redis="+counts.redis+" JDBC="+counts.sql+" elapsedMs="+(System.nanoTime()-start)/1000000);
        check("v1".equals(managed.get(alpha,"probe","same",String.class,()->"miss")),"server L2 from probe");
        check("other".equals(managed.get(beta,"probe","same",String.class,()->"miss")),"second tenant L2");
        var shortPolicy = new CachePolicy(CachePolicy.Scope.TENANT, CachePolicy.Consistency.BOUNDED,
                Duration.ofMillis(120),Duration.ofMillis(250),Duration.ofSeconds(30),10,1000,
                true,false,Duration.ofMillis(30),false,0);
        var expiring = new SummerCacheManager(schema, Map.of("expiry", shortPolicy), n -> alpha, JSON,
                new RedisCacheStore(app.getBean(StringRedisTemplate.class),schema,"expiry"),
                new JdbcCacheVersions(app.getBean(DataSource.class),schema));
        expiring.get("expiry","key",String.class,()->"short");
        Thread.sleep(350);
        check("fresh".equals(expiring.get("expiry","key",String.class,()->"fresh"))
                && expiring.statistics().loads()==2,"both tiers expire");
        var builder = new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-Xmx768m","-cp",
                System.getProperty("java.class.path"),CacheClusterCheck.class.getName(),"writer");
        builder.environment().put("CACHE_CHECK_SCHEMA",schema);
        builder.environment().put("CACHE_CHECK_LOGIN",login);
        builder.redirectErrorStream(true);
        var child = builder.start();
        try (var output = child.inputReader(); var input = child.outputWriter()) {
            await(output,"HTTP warm on A");
            check(child.pid()!=ProcessHandle.current().pid(),"two distinct JVMs");
            input.write("update\n");input.flush(); await(output,"committed");
            long until = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            String delivered;
            do {
                Thread.sleep(25);
                delivered = managed.get(alpha,"probe","same",String.class,
                        () -> db.queryForObject("select body from cache_probe where tenant='alpha'",String.class));
            } while ("v1".equals(delivered) && System.nanoTime()<until);
            check("v2".equals(delivered),"automatic stream invalidation before scheduled reconciliation");
            workers.stop();
            check(!workers.isRunning(),"B worker paused");
            cache.consume();
            check("v2".equals(counts.read("alpha")),"Stream A to B with new data");
            long before = cache.statistics().localHits();
            check("other".equals(cache.get(beta,"probe","same",String.class,()->"bad"))
                    && cache.statistics().localHits()==before+1,"unaffected tenant remains hot");
            // Simulate lost cache keys and group history, never flush a shared Redis.
            clear(app,schema);
            var recovered = new Counters(app,schema);
            check("v2".equals(recovered.read("alpha")) && recovered.sql.get()>0,"cold restart from durable baseline");
            new TransactionTemplate(tx).executeWithoutResult(status -> {
                db.update("update cache_probe set body='v3' where tenant='alpha'");
                managed.evict(alpha,"probe","same");
            });
            cache.reconcile();
            check("v3".equals(counts.read("alpha")),"missed stream repaired by MySQL reconciliation");
            recovered.manager.consume();
            check("v3".equals(recovered.read("alpha")),"replay after Redis key loss");
            reader.bearer(bearer,200);
            check(reader.send("GET",PATH+"/cache.test",null,200).contains("second"),"HTTP B fresh with workers paused");
            input.write("revoke\n");input.flush();await(output,"revoked");
            reader.send("GET",PATH+"/cache.test",null,403);
            reader.bearer(bearer,403);
            check(true,"first GET after remote commit denied with original login and old bearer with workers paused");
            input.write("stop\n");input.flush();
            check(child.waitFor(30,TimeUnit.SECONDS) && child.exitValue()==0,"writer stopped");
        } finally {
            if (child.isAlive()) {
                child.destroy();
                if (!child.waitFor(15,TimeUnit.SECONDS)) child.destroyForcibly().waitFor();
            }
        }
    }

    private static void await(BufferedReader output,String expected) throws IOException {
        String line;
        while ((line=output.readLine())!=null) {
            if (line.startsWith(PROTOCOL)) System.out.println(line);
            if (line.equals(PROTOCOL+expected)) return;
            if (line.contains("Exception") || line.contains("AssertionError")) System.err.println(line);
        }
        throw new AssertionError("writer exited before "+expected);
    }

    /** Every connection opened by either cache or loader is counted, including failed attempts. */
    private static final class Counters {
        final AtomicLong sql = new AtomicLong(), redis = new AtomicLong();
        final SummerCacheManager manager;
        final JdbcTemplate db;

        Counters(ConfigurableApplicationContext app,String schema) {
            var source = new DelegatingDataSource(app.getBean(DataSource.class)) {
                @Override public Connection getConnection() throws SQLException {
                    sql.incrementAndGet(); return super.getConnection();
                }
            };
            var factory = app.getBean(RedisConnectionFactory.class);
            var measured = (RedisConnectionFactory)java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{RedisConnectionFactory.class}, (proxy,method,args)->{
                        if (method.getName().endsWith("Connection")) redis.incrementAndGet();
                        return method.invoke(factory,args);
                    });
            db = new JdbcTemplate(source);
            var ttl = Duration.ofMinutes(5);
            var policy = new CachePolicy(CachePolicy.Scope.TENANT, CachePolicy.Consistency.BOUNDED,ttl,ttl,ttl,
                    1000,100000,true,false,ttl,false,0);
            manager = new SummerCacheManager(schema,Map.of("probe",policy),n->CacheScope.tenant("alpha"),
                    JSON,new RedisCacheStore(new StringRedisTemplate(measured),schema,"B"),new JdbcCacheVersions(source,schema));
        }

        String read(String tenant) {
            return manager.get(CacheScope.tenant(tenant),"probe","same",String.class,
                    ()->db.queryForObject("select body from cache_probe where tenant=?",String.class,tenant));
        }
    }

    @SuppressWarnings("unchecked")
    private static String signedToken(ConfigurableApplicationContext app) {
        JWKSource<SecurityContext> keys = app.getBean(JWKSource.class);
        var now = java.time.Instant.now();
        var claims=JwtClaimsSet.builder().issuer("http://127.0.0.1:8080").subject(USER)
                .issuedAt(now.minusSeconds(2)).expiresAt(now.plusSeconds(300))
                .claim("scope","system.parameter.read").build();
        return new NimbusJwtEncoder(keys).encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).build(),claims)).getTokenValue();
    }

    private static final class Browser {
        final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        final String base;
        Browser(ConfigurableApplicationContext app,String password) throws Exception {
            base = "http://127.0.0.1:"+app.getEnvironment().getProperty("local.server.port");
            var csrf = JSON.readTree(send("GET","/csrf",null,200));
            String form = "username="+USER+"&password="+URLEncoder.encode(password, StandardCharsets.UTF_8)
                    +"&"+csrf.get("parameterName").asString()+"="+URLEncoder.encode(csrf.get("token").asString(), StandardCharsets.UTF_8);
            send("POST","/login",form,302);
        }
        void bearer(String token,int expected) throws Exception {
            var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(base+PATH+"/cache.test"))
                    .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+token).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            check(response.statusCode()==expected,"bearer HTTP "+response.statusCode()+" expected "+expected);
        }
        String send(String method,String path,String body,int expected) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(30)).header("Accept","application/json");
            if (body!=null) {
                if (path.equals("/login")) request.header("Content-Type","application/x-www-form-urlencoded");
                else {
                    var csrf=JSON.readTree(send("GET","/csrf",null,200));
                    request.header("Content-Type","application/json").header(csrf.get("headerName").asString(),csrf.get("token").asString());
                }
            }
            var response = http.send(request.method(method,body==null ? HttpRequest.BodyPublishers.noBody() :
                    HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()!=expected) throw new AssertionError(method+" "+path+" expected "+expected+" got "+response.statusCode());
            return response.body();
        }
    }
}
