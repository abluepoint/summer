package com.abluepoint.summer.sample.connection;

import static com.abluepoint.summer.sample.connection.ConnectionError.*;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class RatholeConnections {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    record Server(String id, String name, String listenAddress, String remoteUrl, boolean enabled,
                  long version, Instant lastPollAt, String managementUrl, String deliveryError) {}
    record Client(String id, String serverId, String name, String localAddress, String protocol,
                  String state, String forwardHost, Integer forwardPort, Instant expiresAt,
                  String reviewedBy, Instant reviewedAt, long version, Instant lastPollAt,
                  String managementUrl, String deliveryError) {}
    record Inventory(List<Server> servers, List<Client> clients) {}
    record ServerOption(String id, String name, String remoteUrl, boolean enabled) {}
    record ReviewRequest(String id, String serverId, String name, String localAddress, String protocol,
                         String state, String forwardHost, Integer forwardPort, Instant expiresAt, long version) {}
    record Deployment(String id, @JsonInclude(JsonInclude.Include.NON_NULL) String deploymentToken) {}
    record AgentConfig(String state, String mode, String toml, String pairingCode, Instant expiresAt) {}
    record Target(String id, boolean server, long version, String origin, String cipher) {
        String table() { return server ? "summer_rathole_server" : "summer_rathole_client"; }
    }
    record Delivery(Target target, long revision, AgentConfig config) {}
    private record ClientRow(Client view, String nonce) {}

    private static final RowMapper<Server> SERVER = (row, index) -> new Server(
            row.getString("id"), row.getString("name"), row.getString("listen_address"),
            row.getString("remote_url"), row.getBoolean("enabled"), row.getLong("version"),
            instant(row, "last_poll_at"), row.getString("management_url"), row.getString("delivery_error"));
    private static final RowMapper<ClientRow> CLIENT = (row, index) -> new ClientRow(new Client(
            row.getString("id"), row.getString("server_id"), row.getString("name"),
            row.getString("local_address"), row.getString("protocol"), row.getString("state"),
            row.getString("forward_host"), row.getObject("forward_port", Integer.class),
            instant(row, "expires_at"), row.getString("reviewed_by"), instant(row, "reviewed_at"),
            row.getLong("version"), instant(row, "last_poll_at"), row.getString("management_url"),
            row.getString("delivery_error")), row.getString("request_nonce"));

    private final JdbcTemplate db;
    private final byte[] masterKey;
    private final TextEncryptor encryption;
    private final RatholeManagementOrigins origins;

    RatholeConnections(JdbcTemplate db, RatholeManagementOrigins origins,
            @Value("${SUMMER_SECURITY_MASTER_KEY:${summer.sample.security.master-key:}}") String masterKey) {
        this.db = db;
        this.origins = origins;
        this.encryption = masterKey.isBlank() ? null : Encryptors.delux(masterKey, "726174686f6c652d6d676d742d7631");
        this.masterKey = masterKey.getBytes(StandardCharsets.UTF_8);
    }

    @Transactional(readOnly = true)
    public Inventory inventory() {
        return new Inventory(servers(), clients());
    }

    @Transactional(readOnly = true)
    public List<Server> servers() {
        return db.query("select * from summer_rathole_server order by name,id", SERVER);
    }

    @Transactional(readOnly = true)
    public List<Client> clients() {
        return db.query("select * from summer_rathole_client order by name,id", CLIENT)
                .stream().map(ClientRow::view).toList();
    }

    @Transactional(readOnly = true)
    public List<ServerOption> serverOptions() {
        return db.query("""
                select id,name,remote_url,enabled from summer_rathole_server
                where remote_url is not null order by name,id
                """, (row, index) -> new ServerOption(row.getString(1), row.getString(2), row.getString(3), row.getBoolean(4)));
    }

    @Transactional(readOnly = true)
    public List<ReviewRequest> reviewRequests() {
        return db.query("""
                select id,server_id,name,local_address,protocol,state,forward_host,forward_port,expires_at,version
                from summer_rathole_client where state<>'WAITING' order by name,id
                """, (row, index) -> new ReviewRequest(row.getString("id"), row.getString("server_id"),
                row.getString("name"), row.getString("local_address"), row.getString("protocol"),
                row.getString("state"), row.getString("forward_host"), row.getObject("forward_port", Integer.class),
                instant(row, "expires_at"), row.getLong("version")));
    }

    public Deployment createServer(String name, String listen, String remote, boolean enabled, String managementUrl) {
        return createServer(name, listen, remote, enabled, managementUrl, null);
    }

    public Deployment createServer(String name, String listen, String remote, boolean enabled, String managementUrl,
                                   String password) {
        advanceRevision();
        String origin = managementOrigin(managementUrl, null);
        if (listen != null || remote != null) {
            socketAddress(listen, true);
            websocketUrl(remote);
        }
        String id = UUID.randomUUID().toString();
        String token = "s_" + deploymentToken();
        String credential = password == null ? token : managementPasswordToken(true, password);
        db.update("""
                insert into summer_rathole_server(id,name,listen_address,remote_url,enabled,deploy_digest,version,management_url,management_secret)
                values(?,?,?,?,?,?,1,?,?)
                """, id, name, listen, remote, enabled, digest(token), origin, origin == null ? null : encrypt(credential));
        return new Deployment(id, password == null ? token : null);
    }

    public void updateServer(String id, long version, String name, String listen, String remote, boolean enabled,
                             String managementUrl, String token) {
        advanceRevision();
        Server current = server(id, true);
        requireVersion(version, current.version());
        configureManagement(true, id, managementUrl, token);
        db.update("update summer_rathole_server set name=? where id=?", name, id);
        saveServerForwarding(id, listen, remote, enabled);
    }

    public void updateServerForwarding(String id, long version, String listen, String remote, boolean enabled) {
        advanceRevision();
        requireVersion(version, server(id, true).version());
        saveServerForwarding(id, listen, remote, enabled);
    }

    private void saveServerForwarding(String id, String listen, String remote, boolean enabled) {
        int port = socketAddress(listen, true).getPort();
        websocketUrl(remote);
        if (portTaken(id, port, null)) throw CONFLICT.message("监听端口与已批准的转发端口冲突");
        db.update("""
                update summer_rathole_server
                set listen_address=?,remote_url=?,enabled=?,version=version+1 where id=?
                """, listen, remote, enabled, id);
    }

    public Deployment createClient(String serverId, String name, String local, String protocol, String managementUrl) {
        return createClient(serverId, name, local, protocol, managementUrl, null);
    }

    public Deployment createClient(String serverId, String name, String local, String protocol, String managementUrl,
                                   String password) {
        advanceRevision();
        String origin = managementOrigin(managementUrl, null);
        if (serverId != null) {
            requireForwardingServer(serverId);
            socketAddress(local, false);
        }
        String id = UUID.randomUUID().toString();
        String token = "c_" + deploymentToken();
        String credential = password == null ? token : managementPasswordToken(false, password);
        db.update("""
                insert into summer_rathole_client(id,server_id,name,local_address,protocol,deploy_digest,state,version,management_url,management_secret)
                values(?,?,?,?,?,?,'WAITING',1,?,?)
                """, id, serverId, name, local, protocol, digest(token), origin, origin == null ? null : encrypt(credential));
        return new Deployment(id, password == null ? token : null);
    }

    public void updateClient(String id, long version, String serverId, String name, String local, String protocol,
                             String managementUrl, String token) {
        advanceRevision();
        Client current = client(id).view();
        requireVersion(version, current.version());
        configureManagement(false, id, managementUrl, token);
        db.update("update summer_rathole_client set name=? where id=?", name, id);
        saveClientForwarding(current, serverId, local, protocol);
    }

    public void updateClientForwarding(String id, long version, String serverId, String local, String protocol) {
        advanceRevision();
        Client current = client(id).view();
        requireVersion(version, current.version());
        saveClientForwarding(current, serverId, local, protocol);
    }

    private void saveClientForwarding(Client current, String serverId, String local, String protocol) {
        requireForwardingServer(serverId);
        socketAddress(local, false);
        if (Objects.equals(current.serverId(), serverId) && Objects.equals(current.localAddress(), local)
                && Objects.equals(current.protocol(), protocol)) {
            db.update("update summer_rathole_client set version=version+1 where id=?", current.id());
            return;
        }
        db.update("""
                update summer_rathole_client
                set server_id=?,local_address=?,protocol=?,state='WAITING',request_nonce=null,expires_at=null,
                    forward_host=null,forward_port=null,reviewed_by=null,reviewed_at=null,version=version+1 where id=?
                """, serverId, local, protocol, current.id());
    }

    public void updateManagement(boolean server, String id, long version, String name, String managementUrl, String token) {
        updateManagement(server, id, version, name, managementUrl, token, null);
    }

    public void updateManagement(boolean server, String id, long version, String name, String managementUrl,
                                 String token, String password) {
        advanceRevision();
        requireVersion(version, server ? server(id, true).version() : client(id).view().version());
        configureManagement(server, id, managementUrl, token, password);
        String table = server ? "summer_rathole_server" : "summer_rathole_client";
        db.update("update " + table + " set name=?,version=version+1 where id=?", name, id);
    }

    private void requireForwardingServer(String id) {
        if (server(id, false).remoteUrl() == null) throw CONFLICT.message("所选服务端尚未保存转发配置");
    }

    public Deployment rotate(boolean server, String id, long version) {
        return rotate(server, id, version, !server);
    }

    public Deployment rotateManagementToken(boolean server, String id, long version) {
        return rotate(server, id, version, false);
    }

    private Deployment rotate(boolean server, String id, long version, boolean resetPairing) {
        advanceRevision();
        String managementUrl;
        if (server) {
            Server current = server(id, true);
            requireVersion(version, current.version());
            managementUrl = current.managementUrl();
        } else {
            Client current = client(id).view();
            requireVersion(version, current.version());
            managementUrl = current.managementUrl();
        }

        String token = (server ? "s_" : "c_") + deploymentToken();
        String cipher = managementUrl == null ? null : encrypt(token);
        if (!resetPairing) {
            String table = server ? "summer_rathole_server" : "summer_rathole_client";
            db.update("update " + table + " set deploy_digest=?,management_secret=?,last_poll_at=null,delivery_error=null,version=version+1 where id=?",
                    digest(token), cipher, id);
        } else {
            db.update("""
                    update summer_rathole_client
                    set deploy_digest=?,management_secret=?,last_poll_at=null,delivery_error=null,state='WAITING',request_nonce=null,expires_at=null,
                        forward_host=null,forward_port=null,reviewed_by=null,reviewed_at=null,version=version+1 where id=?
                    """, digest(token), cipher, id);
        }
        return new Deployment(id, token);
    }

    public void reapply(String id, long version) {
        advanceRevision();
        Client current = client(id).view();
        requireVersion(version, current.version());
        if (current.serverId() == null || !List.of("REJECTED", "REVOKED").contains(current.state())) {
            throw CONFLICT.message("当前状态无法重新发起审核");
        }
        db.update("""
                update summer_rathole_client set state='WAITING',request_nonce=null,expires_at=null,
                    reviewed_by=null,reviewed_at=null,version=version+1 where id=?
                """, id);
    }

    public void review(String id, long version, String decision, String pairingCode,
                       String forwardHost, Integer forwardPort, String actor) {
        advanceRevision();
        ClientRow row = client(id);
        Client current = row.view();
        requireVersion(version, current.version());
        String next;
        switch (decision) {
            case "APPROVE" -> {
                if (!current.state().equals("PENDING") || !current.expiresAt().isAfter(Instant.now())) {
                    throw CONFLICT.message("连接申请已变化或配对码已过期，请刷新后重试");
                }
                if (pairingCode == null || !MessageDigest.isEqual(
                        pairingCode.getBytes(StandardCharsets.US_ASCII), pairingCode(row).getBytes(StandardCharsets.US_ASCII))) {
                    throw INVALID.message("配对码错误");
                }
                if (forwardHost == null || forwardPort == null) throw INVALID.message("请填写转发监听 IP 和端口");
                socketAddress(forwardHost + ":" + forwardPort, true);
                Server server = server(current.serverId(), true);
                if (!server.enabled()) throw CONFLICT.message("服务端已停用");
                if (forwardPort == socketAddress(server.listenAddress(), true).getPort()
                        || portTaken(server.id(), forwardPort, id)) {
                    throw CONFLICT.message("转发端口在此服务端已被占用");
                }
                next = "APPROVED";
            }
            case "REJECT" -> {
                if (!current.state().equals("PENDING")) throw CONFLICT.message("当前状态无法拒绝");
                next = "REJECTED";
            }
            case "REVOKE" -> {
                if (!current.state().equals("APPROVED")) throw CONFLICT.message("当前状态无法撤销");
                next = "REVOKED";
            }
            default -> throw INVALID.message("无效的审核操作");
        }
        boolean approved = next.equals("APPROVED");
        db.update("""
                update summer_rathole_client
                set state=?,request_nonce=?,expires_at=null,forward_host=?,forward_port=?,
                    reviewed_by=?,reviewed_at=?,version=version+1 where id=?
                """, next, approved ? row.nonce() : null, approved ? forwardHost : null,
                approved ? forwardPort : null, actor, Timestamp.from(Instant.now()), id);
    }

    // Retain V224 polling for rows that have yet to be moved to an authenticated management origin.
    public AgentConfig poll(String authorization) {
        if (authorization == null || !authorization.matches("Bearer [sc]_[0-9a-f]{64}"))
            throw UNAUTHORIZED.message("无效的部署令牌");
        String token = authorization.substring(7);
        String hash = digest(token);
        if (token.startsWith("s_")) {
            Server server = only(db.query("""
                    select * from summer_rathole_server where deploy_digest=? and management_url is null for update
                    """, SERVER, hash), UNAUTHORIZED, "无效的部署令牌");
            db.update("update summer_rathole_server set last_poll_at=current_timestamp(6) where id=?", server.id());
            return serverConfig(server);
        }

        lockRevision();
        ClientRow row = only(db.query("""
                select * from summer_rathole_client where deploy_digest=? and management_url is null for update
                """, CLIENT, hash), UNAUTHORIZED, "无效的部署令牌");
        Client client = row.view();
        Instant now = Instant.now();
        db.update("update summer_rathole_client set last_poll_at=? where id=?", Timestamp.from(now), client.id());
        AgentConfig config = clientConfig(row, now);
        if (config.state().equals("WAITING") && client.serverId() != null) {
            createPairingRequest(client.id(), now);
            advanceRevision();
            return clientConfig(client(client.id()), now);
        }
        return config;
    }

    public List<Delivery> configurationSnapshot() {
        long latest = lockRevision();
        Instant now = Instant.now();
        int expired = db.update("""
                update summer_rathole_client set state='WAITING',request_nonce=null,expires_at=null,version=version+1
                where management_url is not null and state='PENDING' and expires_at<=?
                """, Timestamp.from(now));
        if (expired > 0) advanceRevision();
        long revision = expired > 0 ? latest + 1 : latest;
        var servers = targets(true).stream()
                .map(target -> new Delivery(target, revision, serverConfig(server(target.id(), false))));
        var clients = targets(false).stream()
                .map(target -> new Delivery(target, revision, clientConfig(client(target.id()), now)));
        return java.util.stream.Stream.concat(servers, clients).toList();
    }

    public String managementToken(Target target) {
        return encryptor().decrypt(target.cipher());
    }

    public void recordDelivery(Delivery delivery, String error) {
        Target target = delivery.target();
        if (error == null && !target.server() && delivery.config().state().equals("WAITING")) lockRevision();
        String assignment = error == null
                ? "last_poll_at=current_timestamp(6),delivery_error=null"
                : "delivery_error=?";
        String sql = "update " + target.table() + " set " + assignment + ",delivery_revision=?"
                + " where id=? and version=? and management_url=? and delivery_revision<=?";
        Object[] matching = {delivery.revision(), target.id(), target.version(), target.origin(), delivery.revision()};
        int changed;
        if (error == null) {
            changed = db.update(sql, matching);
        } else {
            var params = new java.util.ArrayList<Object>();
            params.add(error);
            params.addAll(java.util.Arrays.asList(matching));
            changed = db.update(sql, params.toArray());
        }
        if (changed == 1 && error == null && !target.server() && delivery.config().state().equals("WAITING")
                && client(target.id()).view().serverId() != null) {
            createPairingRequest(target.id(), Instant.now());
            advanceRevision();
        }
    }

    private List<Target> targets(boolean server) {
        String table = server ? "summer_rathole_server" : "summer_rathole_client";
        return db.query("select id,version,management_url,management_secret from " + table
                        + " where management_url is not null and management_secret is not null order by id",
                (row, index) -> new Target(row.getString(1), server, row.getLong(2), row.getString(3), row.getString(4)));
    }

    private AgentConfig serverConfig(Server server) {
        if (!server.enabled()) return new AgentConfig("DISABLED", "server", null, null, null);
        var approved = db.query("""
                select * from summer_rathole_client where server_id=? and state='APPROVED' order by id
                """, CLIENT, server.id());
        return new AgentConfig("READY", "server", serverToml(server, approved), null, null);
    }

    private AgentConfig clientConfig(ClientRow row, Instant now) {
        Client client = row.view();
        if (client.state().equals("PENDING") && !client.expiresAt().isAfter(now))
            return new AgentConfig("WAITING", "client", null, null, null);
        if (client.state().equals("PENDING"))
            return new AgentConfig("PENDING", "client", null, pairingCode(row), client.expiresAt());
        if (!client.state().equals("APPROVED"))
            return new AgentConfig(client.state(), "client", null, null, null);
        Server server = server(client.serverId(), false);
        if (!server.enabled()) return new AgentConfig("DISABLED", "client", null, null, null);
        return new AgentConfig("READY", "client", clientToml(server, row), null, null);
    }

    private void createPairingRequest(String id, Instant now) {
        db.update("""
                update summer_rathole_client set state='PENDING',request_nonce=?,expires_at=?,version=version+1 where id=?
                """, UUID.randomUUID().toString(), Timestamp.from(now.plus(15, ChronoUnit.MINUTES)), id);
    }

    private long lockRevision() {
        return db.queryForObject("select revision from summer_rathole_revision where id=1 for update", Long.class);
    }

    private void advanceRevision() {
        db.update("update summer_rathole_revision set revision=revision+1 where id=1");
    }

    private String managementOrigin(String requested, String id) {
        if (requested == null) return null;
        String origin = origins.requireAllowed(requested);
        List<String> ids = db.queryForList("""
                select id from summer_rathole_server where management_url=?
                union all select id from summer_rathole_client where management_url=?
                """, String.class, origin, origin);
        if (ids.stream().anyMatch(existing -> !existing.equals(id)))
            throw CONFLICT.message("此管理接口地址已被其他连接使用");
        return origin;
    }

    private void configureManagement(boolean server, String id, String requested, String token) {
        configureManagement(server, id, requested, token, null);
    }

    private void configureManagement(boolean server, String id, String requested, String token, String password) {
        if (requested == null && token == null && password == null) return;
        if (token != null && password != null)
            throw INVALID.message("请选择管理密码或现用部署令牌");
        String table = server ? "summer_rathole_server" : "summer_rathole_client";
        String origin = managementOrigin(requested, id);
        var prior = db.queryForMap("select management_url,management_secret,deploy_digest from " + table + " where id=?", id);
        String priorOrigin = (String) prior.get("management_url");
        String cipher = (String) prior.get("management_secret");
        if (origin == null) origin = priorOrigin;
        if (password != null) {
            cipher = encrypt(managementPasswordToken(server, password));
        } else if (token != null) {
            String expected = (String) prior.get("deploy_digest");
            if (!MessageDigest.isEqual(digest(token).getBytes(StandardCharsets.US_ASCII), expected.getBytes(StandardCharsets.US_ASCII)))
                throw INVALID.message("部署令牌与当前连接不匹配");
            cipher = encrypt(token);
        }
        if (origin == null || cipher == null)
            throw INVALID.message("请填写管理接口地址和管理密码，原有连接也可使用现用部署令牌");
        if (!origin.equals(priorOrigin) || token != null || password != null) {
            db.update("update " + table + " set management_url=?,management_secret=?,delivery_error=null,last_poll_at=null where id=?",
                    origin, cipher, id);
        }
    }

    private String encrypt(String value) {
        return encryptor().encrypt(value);
    }

    private TextEncryptor encryptor() {
        if (encryption == null) throw UNAVAILABLE.message("尚未配置 Summer 安全主密钥");
        return encryption;
    }

    private Server server(String id, boolean lock) {
        return only(db.query("select * from summer_rathole_server where id=?" + (lock ? " for update" : ""), SERVER, id),
                NOT_FOUND, "未找到连接服务端");
    }

    private ClientRow client(String id) {
        return only(db.query("select * from summer_rathole_client where id=? for update", CLIENT, id),
                NOT_FOUND, "未找到连接客户端");
    }

    private boolean portTaken(String serverId, int port, String exceptId) {
        String sql = "select id from summer_rathole_client where server_id=? and forward_port=?";
        return db.queryForList(sql, String.class, serverId, port).stream().anyMatch(id -> !id.equals(exceptId));
    }

    private <T> T only(List<T> rows, ConnectionError error, String message) {
        if (rows.isEmpty()) throw error.message(message);
        return rows.getFirst();
    }

    private void requireVersion(long given, long current) {
        if (given != current) throw CONFLICT.message("配置已变化，请刷新后重试");
    }

    private String serverToml(Server server, List<ClientRow> approved) {
        URI url = websocketUrl(server.remoteUrl());
        var toml = new StringBuilder("[server]\nbind_addr = ").append(quoted(server.listenAddress()))
                .append("\n\n[server.transport]\ntype = \"websocket\"\n\n[server.transport.websocket]\ntls = false\npath = ")
                .append(quoted(path(url))).append("\n\n[server.services]\n");
        for (ClientRow row : approved) {
            toml.append("\n[server.services.").append(serviceName(row.view())).append("]\ntype = ")
                    .append(quoted(row.view().protocol())).append("\nbind_addr = ")
                    .append(quoted(row.view().forwardHost() + ":" + row.view().forwardPort()))
                    .append("\ntoken = ").append(quoted(serviceToken(row))).append('\n');
        }
        return toml.toString();
    }

    private String clientToml(Server server, ClientRow row) {
        URI url = websocketUrl(server.remoteUrl());
        boolean tls = url.getScheme().equals("wss");
        int port = url.getPort() > 0 ? url.getPort() : tls ? 443 : 80;
        var toml = new StringBuilder("[client]\nremote_addr = ").append(quoted(url.getHost() + ":" + port))
                .append("\n\n[client.transport]\ntype = \"websocket\"\n\n[client.transport.websocket]\ntls = ")
                .append(tls).append("\npath = ").append(quoted(path(url))).append('\n');
        if (tls) {
            String tlsHost = url.getHost().replace("[", "").replace("]", "");
            toml.append("\n[client.transport.tls]\nhostname = ").append(quoted(tlsHost)).append('\n');
        }
        return toml.append("\n[client.services.").append(serviceName(row.view())).append("]\ntype = ")
                .append(quoted(row.view().protocol())).append("\nlocal_addr = ").append(quoted(row.view().localAddress()))
                .append("\ntoken = ").append(quoted(serviceToken(row))).append('\n').toString();
    }

    private static String serviceName(Client client) { return "connection_" + client.id().replace("-", ""); }

    // Callers validate these values as ASCII host/port, URL path, protocol or generated hexadecimal.
    private static String quoted(String value) { return "\"" + value + "\""; }

    private static String path(URI uri) { return uri.getRawPath().isEmpty() ? "/" : uri.getRawPath(); }

    private static URI socketAddress(String value, boolean listen) {
        URI uri = parse("http://" + value);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || !uri.getRawPath().isEmpty()
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPort() < 1 || uri.getPort() > 65535
                || !uri.getRawAuthority().matches("[A-Za-z0-9.\\[\\]:-]+")) {
            throw INVALID.message("地址应为有效的主机和端口，IPv6 地址需使用方括号");
        }
        if (listen && !uri.getHost().startsWith("[") && !uri.getHost().matches("[0-9]+(\\.[0-9]+){3}"))
            throw INVALID.message("监听地址应使用 IPv4 或 IPv6 地址");
        return uri;
    }

    private static URI websocketUrl(String value) {
        URI uri = parse(value);
        if (!List.of("ws", "wss").contains(Objects.toString(uri.getScheme(), "")) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getRawAuthority().endsWith(":")
                || !uri.getRawAuthority().matches("[A-Za-z0-9.\\[\\]:-]+")
                || !path(uri).matches("/[A-Za-z0-9._~/-]*") || path(uri).contains("//")
                || !uri.normalize().getRawPath().equals(uri.getRawPath())
                || List.of(path(uri).split("/")).stream().anyMatch(part -> part.equals(".") || part.equals(".."))) {
            throw INVALID.message("连接地址应为 ws:// 或 wss:// URL，可带端口及路径");
        }
        return uri;
    }

    private static URI parse(String value) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw INVALID.message("地址格式无效");
        }
    }

    private String serviceToken(ClientRow row) {
        return HEX.formatHex(derived("service", row.view().id(), row.nonce()));
    }

    private String pairingCode(ClientRow row) { return pairingCode(row.view().id(), row.nonce()); }

    private String pairingCode(String id, String nonce) {
        long value = Integer.toUnsignedLong(ByteBuffer.wrap(derived("pairing", id, nonce)).getInt());
        return String.format(Locale.ROOT, "%08d", value % 100_000_000);
    }

    private byte[] derived(String purpose, String id, String nonce) {
        if (masterKey.length == 0) throw UNAVAILABLE.message("尚未配置 Summer 安全主密钥");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(masterKey, "HmacSHA256"));
            return mac.doFinal(("rathole/" + purpose + "/" + id + "/" + nonce).getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException impossible) {
            throw new IllegalStateException("HmacSHA256 unavailable", impossible);
        }
    }

    private static String deploymentToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HEX.formatHex(bytes);
    }

    private static String managementPasswordToken(boolean server, String password) {
        String role = server ? "server" : "client";
        return role.charAt(0) + "_" + digest("summer-rathole-management-password:" + role + ":" + password);
    }

    private static String digest(String token) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        Timestamp value = row.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }
}
