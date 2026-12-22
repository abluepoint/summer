package com.abluepoint.summer.sample.connection;

import org.apache.commons.codec.digest.DigestUtils;
import static com.abluepoint.summer.sample.connection.ConnectionError.*;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.sample.persistence.JpaQueries.RowMapper;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class RatholeConnections {
    private static final int MAX_PENDING_PEERS = 32;
    private static final int PENDING_IDLE_DAYS = 1;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    // A remote peer stores its target rules in its own Summer instance.
    private static final String APP_SERVER_FORWARD_QUERY = """
            from summer_rathole_forward f
            join summer_rathole_client c on c.id=f.pair_id
            join summer_rathole_server s on s.id=f.owner_id and s.id=c.server_id
            where f.side='server' and f.protocol='tcp' and f.listen_port between 1024 and 65535
              and (f.address like '127.0.0.1:%' or f.address like '0.0.0.0:%')
              and c.state='APPROVED' and c.pair_enabled=true and c.deleted=false
              and s.enabled=true and s.deleted=false
              and (c.peer_digest is not null or exists (
                  select 1 from summer_rathole_forward peer where peer.side='client' and peer.pair_id=c.id
                    and peer.owner_id=c.id and peer.rule_name=f.rule_name and peer.protocol=f.protocol))
            """;

    record Server(String id, String name, String listenAddress, String remoteUrl, boolean enabled,
                  long version, Instant lastPollAt, String managementUrl, String deliveryError) {}
    record Client(String id, String serverId, String name, String localAddress, String protocol,
                  String state, String forwardHost, Integer forwardPort, Instant expiresAt,
                  String reviewedBy, Instant reviewedAt, long version, Instant lastPollAt,
                  String managementUrl, String deliveryError, String remoteUrl, String pairName, String purpose, boolean pairEnabled) {}
    record Inventory(List<Server> servers, List<Client> clients) {}
    record ServerOption(String id, String name, String remoteUrl, boolean enabled) {}
    record ReviewRequest(String id, String serverId, String name, String purpose, String state, long version,
                         boolean enabled) {}
    record Deployment(String id, @JsonInclude(JsonInclude.Include.NON_NULL) String deploymentToken) {}
    record AgentConfig(String state, String mode, String toml) {}
    record Forward(String id, String ownerId, String pairId, String name, String protocol, String address, long version,
                   String remark) {}
    record ManagementPassword(String password) {
        @Override public String toString() { return "ManagementPassword[redacted]"; }
    }
    record Target(String id, boolean server, long version, String origin, String cipher) {
        String table() { return server ? "summer_rathole_server" : "summer_rathole_client"; }
    }
    record Delivery(Target target, long revision, AgentConfig config) {}
    record PeerTarget(String clientId, String requestId, String name, String remoteUrl, String purpose, String action) {}
    record PeerRule(String name, String protocol) {}
    record PeerStatus(String state, String token, Instant expiresAt,
                      @JsonInclude(JsonInclude.Include.NON_NULL) List<PeerRule> rules) {
        PeerStatus(String state, String token, Instant expiresAt) {
            this(state, token, expiresAt, null);
        }
        @Override public String toString() { return "PeerStatus[" + state + "]"; }
    }
    private record ClientRow(Client view, String nonce, String peerId, String peerDigest,
                             String peerSecret, boolean peerActive, boolean deleted) {}

    private static final RowMapper<Server> SERVER = (row, index) -> new Server(
            row.getString("id"), row.getString("name"), row.getString("listen_address"),
            row.getString("remote_url"), row.getBoolean("enabled"), row.getLong("version"),
            row.getInstant("last_poll_at"), row.getString("management_url"), row.getString("delivery_error"));
    private static final RowMapper<ClientRow> CLIENT = (row, index) -> new ClientRow(new Client(
            row.getString("id"), row.getString("server_id"), row.getString("name"),
            row.getString("local_address"), row.getString("protocol"), row.getString("state"),
            row.getString("forward_host"), row.getObject("forward_port", Integer.class),
            row.getInstant("expires_at"), row.getString("reviewed_by"), row.getInstant("reviewed_at"),
            row.getLong("version"), row.getInstant("last_poll_at"), row.getString("management_url"),
            row.getString("delivery_error"), row.getString("remote_url"), row.getString("pair_name"),
            row.getString("purpose"), row.getBoolean("pair_enabled")), row.getString("request_nonce"),
            row.getString("peer_id"), row.getString("peer_digest"), row.getString("peer_secret"),
            row.getBoolean("peer_active"), row.getBoolean("deleted"));
    private static final RowMapper<Forward> FORWARD = (row, index) -> new Forward(row.getString(1), row.getString(2),
            row.getString(3), row.getString(4), row.getString(5), row.getString(6), row.getLong(7), row.getString(8));

    private final JpaQueries db;
    private final byte[] masterKey;
    private final TextEncryptor encryption;

    RatholeConnections(JpaQueries db,
            @Value("${SUMMER_SECURITY_MASTER_KEY:${summer.sample.security.master-key:}}") String masterKey) {
        this.db = db;
        this.encryption = masterKey.isBlank() ? null : Encryptors.delux(masterKey, "726174686f6c652d6d676d742d7631");
        this.masterKey = masterKey.getBytes(StandardCharsets.UTF_8);
    }

    @Transactional(readOnly = true)
    public Inventory inventory() {
        return new Inventory(servers(), clients());
    }

    @Transactional(readOnly = true)
    public List<Server> servers() {
        return db.query("select * from summer_rathole_server where deleted=false order by name,id", SERVER);
    }

    @Transactional(readOnly = true)
    public List<Client> clients() {
        return db.query("select * from summer_rathole_client where peer_digest is null and deleted=false order by name,id", CLIENT)
                .stream().map(ClientRow::view).toList();
    }

    @Transactional(readOnly = true)
    public List<ServerOption> serverOptions() {
        return db.query("""
                select id,name,remote_url,enabled from summer_rathole_server
                where remote_url is not null and deleted=false order by name,id
                """, (row, index) -> new ServerOption(row.getString(1), row.getString(2), row.getString(3), row.getBoolean(4)));
    }

    @Transactional(readOnly = true)
    public List<ReviewRequest> reviewRequests() {
        return db.query("""
                select c.id,c.server_id,coalesce(c.pair_name,c.name),c.purpose,c.state,c.version,c.pair_enabled and s.enabled
                from summer_rathole_client c join summer_rathole_server s on s.id=c.server_id
                where c.remote_url is null and c.deleted=false and s.deleted=false
                  and c.state not in ('WAITING','DELETED') order by c.name,c.id
                """, (row, index) -> new ReviewRequest(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getString(5), row.getLong(6), row.getBoolean(7)));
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
                insert into summer_rathole_server(id,name,listen_address,remote_url,enabled,deploy_digest,version,management_url,management_secret,management_password)
                values(?,?,?,?,?,?,1,?,?,?)
                """, id, name, listen, remote, enabled, digest(token), origin, origin == null ? null : encrypt(credential), password == null ? null : encrypt(password));
        return new Deployment(id, password == null ? token : null);
    }

    public void updateServer(String id, long version, String name, String listen, String remote, boolean enabled,
                             String managementUrl, String token) {
        updateServer(id, version, name, listen, remote, enabled, managementUrl, token, null);
    }

    public void updateServer(String id, long version, String name, String listen, String remote, boolean enabled,
                             String managementUrl, String token, String password) {
        advanceRevision();
        Server current = server(id, true);
        requireVersion(version, current.version());
        configureManagement(true, id, managementUrl, token, password);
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
        if (portTaken(id, port, "")) throw CONFLICT.message("监听端口与转发端口冲突");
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
                insert into summer_rathole_client(id,server_id,name,local_address,protocol,deploy_digest,state,version,management_url,management_secret,management_password)
                values(?,?,?,?,?,?,'WAITING',1,?,?,?)
                """, id, serverId, name, local, protocol, digest(token), origin, origin == null ? null : encrypt(credential), password == null ? null : encrypt(password));
        if (local != null) saveLegacyClientRule(id, local, protocol);
        return new Deployment(id, password == null ? token : null);
    }

    public void updateClient(String id, long version, String serverId, String name, String local, String protocol,
                             String managementUrl, String token) {
        advanceRevision();
        Client current = managedClient(id).view();
        requireVersion(version, current.version());
        configureManagement(false, id, managementUrl, token);
        db.update("update summer_rathole_client set name=? where id=?", name, id);
        saveClientForwarding(current, serverId, local, protocol);
    }

    public void updateClientForwarding(String id, long version, String serverId, String local, String protocol) {
        advanceRevision();
        Client current = managedClient(id).view();
        requireVersion(version, current.version());
        saveClientForwarding(current, serverId, local, protocol);
    }

    public void applyPair(String id, long version, String serverId, String remoteUrl, String name, String purpose) {
        if ((serverId == null) == (remoteUrl == null))
            throw INVALID.message("请选择本机服务端或填写远端 WebSocket 地址");
        advanceRevision();
        Client current = managedClient(id).view();
        requireVersion(version, current.version());
        if (current.serverId() != null || current.remoteUrl() != null)
            throw CONFLICT.message("请先删除现有配对，或使用重新申请");
        if (remoteUrl != null) {
            requirePeerUrl(remoteUrl);
            if (current.managementUrl() == null) throw CONFLICT.message("请先保存本机客户端管理接口");
        } else {
            requireForwardingServer(serverId);
        }
        db.update("""
                update summer_rathole_client set server_id=?,remote_url=?,peer_id=?,pair_name=?,purpose=?,
                    pair_enabled=true,state='WAITING',peer_secret=null,peer_seen_at=null,request_nonce=null,
                    expires_at=null,reviewed_by=null,reviewed_at=null,version=version+1 where id=?
                """, serverId, remoteUrl, remoteUrl == null ? null : UUID.randomUUID().toString(), name, purpose, id);
    }

    public void changeClientPair(String id, long version, String decision) {
        advanceRevision();
        Client current = managedClient(id).view();
        requireVersion(version, current.version());
        if (current.serverId() == null && current.remoteUrl() == null)
            throw NOT_FOUND.message("未找到配对");
        switch (decision) {
            case "ENABLE", "DISABLE" -> db.update("""
                    update summer_rathole_client set pair_enabled=?,version=version+1 where id=?
                    """, decision.equals("ENABLE"), id);
            case "DELETE" -> {
                queuePeerRemoval(id);
                db.update("delete from summer_rathole_forward where side='server' and pair_id=?", id);
                db.update("""
                        update summer_rathole_client set server_id=null,remote_url=null,peer_id=null,pair_name=null,
                            purpose=null,peer_secret=null,peer_seen_at=null,request_nonce=null,expires_at=null,
                            forward_host=null,forward_port=null,reviewed_by=null,reviewed_at=null,
                            state='WAITING',pair_enabled=true,version=version+1 where id=?
                        """, id);
            }
            default -> throw INVALID.message("无效的配对操作");
        }
    }

    private void saveClientForwarding(Client current, String serverId, String local, String protocol) {
        if (current.serverId() == null && current.remoteUrl() == null)
            applyPair(current.id(), current.version(), serverId, null, current.name(), null);
        else if (!Objects.equals(current.serverId(), serverId))
            throw CONFLICT.message("请在配对配置中更换服务端");
        saveLegacyClientRule(current.id(), local, protocol);
        db.update("update summer_rathole_client set version=version+1 where id=?", current.id());
    }

    private void saveLegacyClientRule(String id, String local, String protocol) {
        socketAddress(local, false);
        if (db.update("""
                update summer_rathole_forward set address=?,protocol=?,version=version+1
                where side='client' and owner_id=? and rule_name='default'
                """, local, protocol, id) == 0)
            db.update("""
                    insert into summer_rathole_forward(id,side,owner_id,pair_id,rule_name,protocol,address,version)
                    values(?,'client',?,?,'default',?,?,1)
                    """, id, id, id, protocol, local);
    }

    public void updateManagement(boolean server, String id, long version, String name, String managementUrl, String token) {
        updateManagement(server, id, version, name, managementUrl, token, null);
    }

    public void updateManagement(boolean server, String id, long version, String name, String managementUrl,
                                 String token, String password) {
        advanceRevision();
        requireVersion(version, server ? server(id, true).version() : managedClient(id).view().version());
        configureManagement(server, id, managementUrl, token, password);
        String table = server ? "summer_rathole_server" : "summer_rathole_client";
        db.update("update " + table + " set name=?,version=version+1 where id=?", name, id);
    }

    private void requireForwardingServer(String id) {
        if (server(id, false).remoteUrl() == null) throw CONFLICT.message("所选服务端尚未保存转发配置");
    }

    public Deployment rotate(boolean server, String id, long version) {
        return rotateManagementToken(server, id, version);
    }

    public Deployment rotateManagementToken(boolean server, String id, long version) {
        advanceRevision();
        String managementUrl;
        if (server) {
            Server current = server(id, true);
            requireVersion(version, current.version());
            managementUrl = current.managementUrl();
        } else {
            Client current = managedClient(id).view();
            requireVersion(version, current.version());
            managementUrl = current.managementUrl();
        }
        String token = (server ? "s_" : "c_") + deploymentToken();
        String cipher = managementUrl == null ? null : encrypt(token);
        db.update("update " + table(server) + """
                set deploy_digest=?,management_secret=?,management_password=null,last_poll_at=null,
                    delivery_error=null,version=version+1 where id=?
                """, digest(token), cipher, id);
        return new Deployment(id, token);
    }

    public void reapply(String id, long version) {
        advanceRevision();
        Client current = managedClient(id).view();
        requireVersion(version, current.version());
        if ((current.serverId() == null && current.remoteUrl() == null)
                || !List.of("REJECTED", "REVOKED", "EXPIRED", "DELETED").contains(current.state())) {
            throw CONFLICT.message("当前状态无法重新发起审核");
        }
        if (current.serverId() != null) requireForwardingServer(current.serverId());
        db.update("""
                update summer_rathole_client set state='WAITING',pair_enabled=true,request_nonce=null,expires_at=null,
                    peer_id=?,peer_secret=null,peer_seen_at=null,reviewed_by=null,reviewed_at=null,version=version+1 where id=?
                """, current.remoteUrl() == null ? null : UUID.randomUUID().toString(), id);
    }

    public void review(String id, long version, String decision, String actor) {
        advanceRevision();
        Client current = client(id).view();
        if (current.remoteUrl() != null || current.serverId() == null || current.state().equals("DELETED"))
            throw NOT_FOUND.message("未找到服务端配对");
        requireVersion(version, current.version());
        server(current.serverId(), true);
        String next = switch (decision) {
            case "APPROVE" -> current.state().equals("PENDING") ? "APPROVED" : null;
            case "REJECT" -> current.state().equals("PENDING") ? "REJECTED" : null;
            case "DISABLE", "REVOKE" -> current.state().equals("APPROVED")
                    ? (decision.equals("REVOKE") ? "REVOKED" : "DISABLED") : null;
            case "ENABLE" -> current.state().equals("DISABLED") ? "APPROVED" : null;
            case "DELETE" -> "DELETED";
            default -> throw INVALID.message("无效的审核操作");
        };
        if (next == null) throw CONFLICT.message("配对状态已变化，请刷新后重试");
        if (next.equals("DELETED"))
            db.update("delete from summer_rathole_forward where side='server' and pair_id=?", id);
        db.update("""
                update summer_rathole_client set state=?,expires_at=null,
                    reviewed_by=?,reviewed_at=?,peer_active=false,version=version+1 where id=?
                """, next, actor, Timestamp.from(Instant.now()), id);
    }

    @Transactional(readOnly = true)
    public List<Forward> forwards(boolean server) {
        String table = server ? "summer_rathole_server" : "summer_rathole_client";
        return db.query("""
                select f.id,f.owner_id,f.pair_id,f.rule_name,f.protocol,f.address,f.version,f.remark
                from summer_rathole_forward f join %s a on a.id=f.owner_id
                where f.side=? and a.deleted=false order by f.rule_name,f.id
                """.formatted(table), FORWARD, side(server));
    }

    public String saveForward(boolean server, String owner, String id, Long version, String pair, String name,
                              String protocol, String address) {
        return saveForward(server, owner, id, version, pair, name, protocol, address, null);
    }

    public String saveForward(boolean server, String owner, String id, Long version, String pair, String name,
                              String protocol, String address, String remark) {
        advanceRevision();
        int port = socketAddress(address, server).getPort();
        String key = id == null ? UUID.randomUUID().toString() : id;
        String normalizedRemark = remark == null ? null : remark.strip();
        if (server) {
            var endpoint = server(owner, true);
            var relationship = client(pair).view();
            if (!owner.equals(relationship.serverId()) || relationship.state().equals("DELETED"))
                throw NOT_FOUND.message("未找到此服务端的配对");
            if ((endpoint.listenAddress() != null && socketAddress(endpoint.listenAddress(), true).getPort() == port)
                    || portTaken(owner, port, key))
                throw CONFLICT.message("此端口在服务端已被使用");
        } else {
            managedClient(owner);
            pair = owner;
        }
        int duplicates = db.queryForObject("""
                select count(*) from summer_rathole_forward where side=? and owner_id=? and pair_id=? and rule_name=? and id<>?
                """, Integer.class, side(server), owner, pair, name, key);
        if (duplicates != 0) throw CONFLICT.message("此配对已存在同名转发");
        if (id == null) {
            db.update("""
                    insert into summer_rathole_forward(id,side,owner_id,pair_id,rule_name,protocol,address,listen_port,remark,version)
                    values(?,?,?,?,?,?,?,?,nullif(?,''),1)
                    """, key, side(server), owner, pair, name, protocol, address, server ? port : null, normalizedRemark);
        } else if (db.update("""
                update summer_rathole_forward set pair_id=?,rule_name=?,protocol=?,address=?,listen_port=?,
                    remark=nullif(coalesce(?,remark),''),version=version+1
                where side=? and owner_id=? and id=? and version=?
                """, pair, name, protocol, address, server ? port : null, normalizedRemark, side(server), owner, key, version) == 0) {
            throw CONFLICT.message("转发配置已变化，请刷新后重试");
        }
        return key;
    }

    public record RuntimeForward(String id, String address, long version) {}

    @Transactional(readOnly = true)
    List<Forward> appServerForwardOptions() {
        return db.query("select f.id,f.owner_id,f.pair_id,f.rule_name,f.protocol,f.address,f.version,f.remark "
                + APP_SERVER_FORWARD_QUERY + " order by f.rule_name,f.id", FORWARD);
    }

    @Transactional(readOnly = true)
    public RuntimeForward selectedRuntimeForward(String pairId, String forwardId, String runtimeId) {
        return db.query("select f.id,f.address,f.version " + APP_SERVER_FORWARD_QUERY + """
                  and f.id=? and f.pair_id=?
                  and (f.rule_name not like 'appserver!_%' escape '!' or f.rule_name=?)
                """, (row, index) -> new RuntimeForward(row.getString(1), loopbackAddress(row.getString(2)), row.getLong(3)),
                forwardId, pairId, runtimeRule(runtimeId)).stream().findFirst().orElse(null);
    }

    private static String loopbackAddress(String listener) {
        return listener.replaceFirst("^0\\.0\\.0\\.0:", "127.0.0.1:");
    }

    public String approvedRuntimePair(String pairId) {
        var pair = client(pairId).view();
        if (!"APPROVED".equals(pair.state()) || !pair.pairEnabled() || pair.serverId() == null
                || !server(pair.serverId(), true).enabled())
            throw CONFLICT.message("请选择已批准且启用的服务端配对");
        return pair.serverId();
    }

    public RuntimeForward reportRuntimeForward(String pairId, String runtimeId, String target) {
        lockRevision();
        String serverId = approvedRuntimePair(pairId);
        String rule = runtimeRule(runtimeId);
        var existing = runtimeForward(pairId, runtimeId);
        if (existing != null) {
            var current = rules("client", pairId, pairId).stream().filter(r -> r.name().equals(rule)).findFirst();
            if (current.isEmpty()) {
                saveForward(false, pairId, null, null, pairId, rule, "tcp", target);
                return existing;
            }
            if (current.isPresent() && current.get().address().equals(target)) return existing;
            advanceRevision();
            db.update("""
                    update summer_rathole_forward set address=?,version=version+1
                    where side='client' and owner_id=? and pair_id=? and rule_name=?
                    """, target, pairId, pairId, rule);
            db.update("update summer_rathole_forward set version=version+1 where id=?", existing.id());
            return runtimeForward(pairId, runtimeId);
        }
        var endpoint = server(serverId, true);
        int port = 18700;
        while (port < 19000 && (portTaken(serverId, port, "") || socketAddress(endpoint.listenAddress(), true).getPort() == port)) port++;
        if (port == 19000) throw CONFLICT.message("App Server 转发端口已用完");
        saveForward(true, serverId, null, null, pairId, rule, "tcp", "127.0.0.1:" + port);
        saveForward(false, pairId, null, null, pairId, rule, "tcp", target);
        return runtimeForward(pairId, runtimeId);
    }

    @Transactional(readOnly = true)
    public RuntimeForward runtimeForward(String pairId, String runtimeId) {
        return db.query("""
                select f.id,f.address,f.version from summer_rathole_forward f
                join summer_rathole_client c on c.id=f.pair_id
                join summer_rathole_server s on s.id=f.owner_id and s.id=c.server_id
                where f.side='server' and f.protocol='tcp' and f.pair_id=? and f.rule_name=?
                  and c.state='APPROVED' and c.pair_enabled=true and c.deleted=false
                  and s.enabled=true and s.deleted=false
                """, (row, index) -> new RuntimeForward(row.getString(1), row.getString(2), row.getLong(3)),
                pairId, runtimeRule(runtimeId)).stream().findFirst().orElse(null);
    }

    public void removeRuntimeForward(String pairId, String runtimeId) {
        advanceRevision();
        db.update("delete from summer_rathole_forward where pair_id=? and rule_name=?", pairId, runtimeRule(runtimeId));
    }

    private static String runtimeRule(String runtimeId) {
        return "appserver_" + UUID.fromString(runtimeId).toString().replace("-", "");
    }

    public void deleteForward(boolean server, String owner, String id, long version) {
        advanceRevision();
        if (server) server(owner, true); else managedClient(owner);
        if (db.update("delete from summer_rathole_forward where side=? and owner_id=? and id=? and version=?",
                side(server), owner, id, version) == 0) throw CONFLICT.message("转发配置已变化，请刷新后重试");
    }

    @Transactional(readOnly = true)
    public ManagementPassword managementPassword(boolean server, String id) {
        String cipher = only(db.query("select management_password from " + table(server)
                + " where id=? and deleted=false" + (server ? "" : " and peer_digest is null"),
                (row, index) -> row.getString(1), id), NOT_FOUND, "未找到管理接口");
        return new ManagementPassword(cipher == null ? null : encryptor().decrypt(cipher));
    }

    public void deleteManagement(boolean server, String id, long version) {
        advanceRevision();
        requireVersion(version, server ? server(id, true).version() : managedClient(id).view().version());
        db.update("update " + table(server) + " set deleted=true,management_password=null,version=version+1 where id=?", id);
        if (server) {
            db.update("update summer_rathole_server set enabled=false where id=?", id);
            db.update("""
                    update summer_rathole_client set state='DELETED',peer_active=false,version=version+1 where server_id=?
                    """, id);
        } else {
            queuePeerRemoval(id);
            db.update("delete from summer_rathole_forward where side='server' and pair_id=?", id);
        }
        db.update("delete from summer_rathole_forward where side=? and owner_id=?", side(server), id);
    }

    private void queuePeerRemoval(String id) {
        db.update("""
                insert into summer_rathole_peer_removal(request_id,client_id,name,remote_url)
                select peer_id,id,coalesce(pair_name,name),remote_url from summer_rathole_client
                where id=? and remote_url is not null and peer_id is not null and state<>'DELETED'
                """, id);
    }

    private static String side(boolean server) { return server ? "server" : "client"; }

    private static String table(boolean server) {
        return server ? "summer_rathole_server" : "summer_rathole_client";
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
        AgentConfig config = clientConfig(row);
        if (!row.deleted() && client.pairEnabled() && client.state().equals("WAITING") && client.serverId() != null) {
            createPairingRequest(client.id());
            advanceRevision();
            return clientConfig(client(client.id()));
        }
        return config;
    }

    public List<Delivery> configurationSnapshot() {
        long latest = lockRevision();
        Instant now = Instant.now();
        int expired = db.update("""
                update summer_rathole_client set state='EXPIRED',version=version+1
                where peer_digest is not null and state='PENDING' and peer_seen_at<=?
                """, Timestamp.from(now.minus(PENDING_IDLE_DAYS, ChronoUnit.DAYS)));
        if (expired > 0) advanceRevision();
        long revision = expired > 0 ? latest + 1 : latest;
        var servers = targets(true).stream()
                .map(target -> new Delivery(target, revision, serverConfig(server(target.id(), false, true))));
        var clients = targets(false).stream()
                .map(target -> new Delivery(target, revision, clientConfig(client(target.id()))));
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
        if (changed != 1 || error != null) return;
        if (delivery.config().state().equals("DISABLED"))
            db.update("update " + target.table() + """
                     set management_url=null,management_secret=null where id=? and deleted=true and version=?
                    """, target.id(), target.version());
        if (!target.server() && delivery.config().state().equals("WAITING")) {
            var row = client(target.id());
            if (!row.deleted() && row.view().pairEnabled() && row.view().state().equals("WAITING")
                    && row.view().serverId() != null) {
                createPairingRequest(target.id());
                advanceRevision();
            }
        }
    }

    private List<Target> targets(boolean server) {
        String table = server ? "summer_rathole_server" : "summer_rathole_client";
        return db.query("select id,version,management_url,management_secret from " + table
                        + " where management_url is not null and management_secret is not null order by id",
                (row, index) -> new Target(row.getString(1), server, row.getLong(2), row.getString(3), row.getString(4)));
    }

    private AgentConfig serverConfig(Server server) {
        if (!server.enabled()) return new AgentConfig("DISABLED", "server", null);
        var approved = db.query("""
                select * from summer_rathole_client where server_id=? and state='APPROVED' and deleted=false
                    and pair_enabled=true and (peer_digest is null or peer_active=true) order by id
                """, CLIENT, server.id());
        return new AgentConfig("READY", "server", serverToml(server, approved));
    }

    private AgentConfig clientConfig(ClientRow row) {
        Client client = row.view();
        if (row.deleted() || !client.pairEnabled() || client.state().equals("DISABLED") || client.state().equals("DELETED"))
            return new AgentConfig("DISABLED", "client", null);
        if (!client.state().equals("APPROVED")) {
            String state = List.of("REJECTED", "REVOKED").contains(client.state()) ? client.state() : "WAITING";
            return new AgentConfig(state, "client", null);
        }
        if (client.remoteUrl() != null) {
            if (row.peerSecret() == null) return new AgentConfig("WAITING", "client", null);
            return readyClient(client, client.remoteUrl(), row.peerId(), encryptor().decrypt(row.peerSecret()));
        }
        Server server = server(client.serverId(), false, true);
        if (!server.enabled()) return new AgentConfig("DISABLED", "client", null);
        return readyClient(client, server.remoteUrl(), client.id(), serviceToken(row));
    }

    private AgentConfig readyClient(Client client, String remoteUrl, String serviceId, String token) {
        var rules = rules("client", client.id(), client.id());
        return rules.isEmpty() ? new AgentConfig("WAITING", "client", null)
                : new AgentConfig("READY", "client", clientToml(remoteUrl, serviceId, token, rules));
    }

    @Transactional(readOnly = true)
    public List<PeerTarget> peerTargets() {
        return db.query("""
                select id,peer_id,coalesce(pair_name,name),remote_url,coalesce(purpose,'存量连接'),
                       case when pair_enabled=true then 'SYNC' else 'PAUSE' end
                from summer_rathole_client
                where remote_url is not null and peer_id is not null and management_url is not null and last_poll_at is not null
                  and deleted=false and state in ('WAITING','PENDING','APPROVED','DISABLED')
                union all
                select client_id,request_id,name,remote_url,null,'DELETE' from summer_rathole_peer_removal
                """, (row, i) -> new PeerTarget(row.getString(1), row.getString(2), row.getString(3),
                        row.getString(4), row.getString(5), row.getString(6)));
    }

    public String peerProof(PeerTarget target) {
        return "p_" + HEX.formatHex(derived("peer", target.clientId(), target.requestId()));
    }

    public PeerStatus acceptPeer(String id, String remoteUrl, String name, String purpose, String action, String authorization) {
        return acceptPeer(id, remoteUrl, name, purpose, action, authorization, false);
    }

    public PeerStatus acceptPeer(String id, String remoteUrl, String name, String purpose, String action, String authorization,
                                 boolean includeRules) {
        requirePeerUrl(remoteUrl);
        if (authorization == null || !authorization.matches("Bearer p_[0-9a-f]{64}"))
            throw UNAUTHORIZED.message("无效的配对请求凭据");
        String proofDigest = digest(authorization.substring(7));
        lockRevision();
        Instant now = Instant.now();
        var known = db.query("select * from summer_rathole_client where id=? for update", CLIENT, id);
        if (!known.isEmpty()) {
            ClientRow row = known.getFirst();
            if (row.peerDigest() == null || !MessageDigest.isEqual(HEX.parseHex(row.peerDigest()), HEX.parseHex(proofDigest)))
                throw UNAUTHORIZED.message("无效的配对请求凭据");
            Client current = row.view();
            if (current.state().equals("DELETED")) return new PeerStatus("DELETED", null, null);
            Server server = server(current.serverId(), false);
            if ("DELETE".equals(action)) {
                db.update("delete from summer_rathole_forward where side='server' and pair_id=?", id);
                db.update("update summer_rathole_client set state='DELETED',peer_active=false,version=version+1 where id=?", id);
                advanceRevision();
                return new PeerStatus("DELETED", null, null);
            }
            if (!remoteUrl.equals(server.remoteUrl()))
                throw CONFLICT.message("配对申请的连接地址已变化");
            if (current.state().equals("PENDING")) {
                db.update("update summer_rathole_client set peer_seen_at=? where id=?", Timestamp.from(now), id);
            }
            if ("PAUSE".equals(action)) {
                if (row.peerActive()) {
                    db.update("update summer_rathole_client set peer_active=false where id=?", id);
                    advanceRevision();
                }
                return new PeerStatus("DISABLED", null, null);
            }
            if (!current.state().equals("APPROVED")) return new PeerStatus(current.state(), null, null);
            if (!server.enabled()) return new PeerStatus("DISABLED", null, null);
            db.update("update summer_rathole_client set peer_seen_at=?,peer_active=true where id=?",
                    Timestamp.from(now), id);
            if (!row.peerActive()) advanceRevision();
            // A desktop peer chooses its own local targets. Only disclose matching keys for this approved pair.
            var available = includeRules ? rules("server", server.id(), id).stream()
                    .map(rule -> new PeerRule(rule.name(), rule.protocol())).toList() : null;
            return new PeerStatus("APPROVED", serviceToken(row), null, available);
        }
        List<Server> matches = db.query("select * from summer_rathole_server where remote_url=? and enabled=true and deleted=false", SERVER, remoteUrl)
                .stream().filter(row -> remoteUrl.equals(row.remoteUrl())).toList();
        if (matches.size() != 1) throw NOT_FOUND.message("服务端没有唯一匹配且启用的连接地址");
        String serverId = matches.getFirst().id();
        if ("PAUSE".equals(action)) return new PeerStatus("DISABLED", null, null);
        if ("DELETE".equals(action)) {
            db.update("""
                    insert into summer_rathole_client(id,server_id,name,deploy_digest,state,version,peer_digest)
                    values(?,?,?,?,'DELETED',1,?)
                    """, id, serverId, name, digest(deploymentToken()), proofDigest);
            return new PeerStatus("DELETED", null, null);
        }
        int pending = db.queryForObject("""
                select count(*) from summer_rathole_client
                where server_id=? and peer_digest is not null and state='PENDING'
                """, Integer.class, serverId);
        if (pending >= MAX_PENDING_PEERS) throw CONFLICT.message("服务端待审核申请已满");
        if (purpose == null || purpose.isBlank()) throw INVALID.message("请输入客户端用途");
        db.update("""
                insert into summer_rathole_client(id,server_id,name,purpose,deploy_digest,state,version,
                    peer_digest,request_nonce,peer_seen_at) values(?,?,?,?,?,'PENDING',1,?,?,?)
                """, id, serverId, name, purpose, digest(deploymentToken()), proofDigest, UUID.randomUUID().toString(), Timestamp.from(now));
        return new PeerStatus("PENDING", null, null);
    }

    public void recordPeer(PeerTarget target, PeerStatus status) {
        Instant now = Instant.now();
        if (!validPeerStatus(status, now)) return;
        if (target.action().equals("DELETE")) {
            if (status.state().equals("DELETED"))
                db.update("delete from summer_rathole_peer_removal where request_id=?", target.requestId());
            return;
        }
        if (target.action().equals("PAUSE")) return;
        lockRevision();
        ClientRow row = client(target.clientId());
        if (row.deleted() || !row.view().pairEnabled() || !target.requestId().equals(row.peerId())) return;
        Client view = row.view();
        String previous = row.peerSecret() == null ? null : encryptor().decrypt(row.peerSecret());
        boolean changed = !view.state().equals(status.state()) || !Objects.equals(previous, status.token())
                || !Objects.equals(view.expiresAt(), status.expiresAt());
        if (!changed) {
            db.update("update summer_rathole_client set peer_seen_at=? where id=?", Timestamp.from(now), view.id());
            return;
        }
        db.update("""
                update summer_rathole_client set state=?,peer_secret=?,expires_at=?,peer_seen_at=?,version=version+1 where id=?
                """, status.state(), status.token() == null ? null : encrypt(status.token()),
                status.expiresAt() == null ? null : Timestamp.from(status.expiresAt()), Timestamp.from(now), view.id());
        advanceRevision();
    }

    static boolean validPeerStatus(PeerStatus status, Instant now) {
        if (status == null || status.state() == null) return false;
        return switch (status.state()) {
            case "APPROVED" -> status.token() != null && status.token().matches("[0-9a-f]{64}") && status.expiresAt() == null;
            case "WAITING", "PENDING", "REJECTED", "REVOKED", "EXPIRED", "DISABLED", "DELETED" -> status.token() == null && status.expiresAt() == null;
            default -> false;
        };
    }

    private void createPairingRequest(String id) {
        db.update("""
                update summer_rathole_client set state='PENDING',request_nonce=?,expires_at=null,version=version+1 where id=?
                """, UUID.randomUUID().toString(), id);
    }

    private long lockRevision() {
        return db.queryForObject("select revision from summer_rathole_revision where id=1 for update", Long.class);
    }

    private void advanceRevision() {
        db.update("update summer_rathole_revision set revision=revision+1 where id=1");
    }

    private String managementOrigin(String requested, String id) {
        if (requested == null) return null;
        String origin = RatholeManagementOrigins.normalize(requested);
        List<String> ids = db.queryForList("""
                select id from summer_rathole_server where management_url=? and deleted=false
                union all select id from summer_rathole_client where management_url=? and deleted=false
                """, String.class, origin, origin);
        if (ids.stream().anyMatch(existing -> !existing.equals(id)))
            throw CONFLICT.message("此管理接口地址已被其他连接使用");
        for (String table : List.of("summer_rathole_server", "summer_rathole_client"))
            db.update("update " + table + " set management_url=null,management_secret=null where management_url=? and deleted=true",
                    origin);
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
        var prior = db.queryForMap("select management_url,management_secret,management_password,deploy_digest from " + table + " where id=?", id);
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
            db.update("update " + table + " set management_url=?,management_secret=?,management_password=?,delivery_error=null,last_poll_at=null where id=?",
                    origin, cipher, password != null ? encrypt(password)
                            : token == null ? prior.get("management_password") : null, id);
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
        return server(id, lock, false);
    }

    private Server server(String id, boolean lock, boolean includeDeleted) {
        return only(db.query("select * from summer_rathole_server where id=?"
                        + (includeDeleted ? "" : " and deleted=false") + (lock ? " for update" : ""), SERVER, id),
                NOT_FOUND, "未找到连接服务端");
    }

    private ClientRow managedClient(String id) {
        ClientRow row = client(id);
        if (row.deleted() || row.peerDigest() != null) throw NOT_FOUND.message("未找到本机管理的客户端");
        return row;
    }

    private ClientRow client(String id) {
        return only(db.query("select * from summer_rathole_client where id=? for update", CLIENT, id),
                NOT_FOUND, "未找到连接客户端");
    }

    private boolean portTaken(String serverId, int port, String exceptId) {
        return db.queryForObject("""
                select count(*) from summer_rathole_forward where side='server' and owner_id=? and listen_port=? and id<>?
                """, Integer.class, serverId, port, exceptId) > 0;
    }

    private record Rule(String name, String protocol, String address) {}

    private List<Rule> rules(String side, String owner, String pair) {
        return db.query("""
                select rule_name,protocol,address from summer_rathole_forward where side=? and owner_id=? and pair_id=?
                order by rule_name
                """, (row, index) -> new Rule(row.getString(1), row.getString(2), row.getString(3)), side, owner, pair);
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
            for (Rule rule : rules("server", server.id(), row.view().id()))
                appendRule(toml, "server", row.view().id(), rule, serviceToken(row));
        }
        return toml.toString();
    }

    private static String clientToml(String remoteUrl, String serviceId, String token, List<Rule> rules) {
        URI url = websocketUrl(remoteUrl);
        boolean tls = url.getScheme().equals("wss");
        int port = url.getPort() > 0 ? url.getPort() : tls ? 443 : 80;
        var toml = new StringBuilder("[client]\nremote_addr = ").append(quoted(url.getHost() + ":" + port))
                .append("\n\n[client.transport]\ntype = \"websocket\"\n\n[client.transport.websocket]\ntls = ")
                .append(tls).append("\npath = ").append(quoted(path(url))).append('\n');
        if (tls) {
            String tlsHost = url.getHost().replace("[", "").replace("]", "");
            toml.append("\n[client.transport.tls]\nhostname = ").append(quoted(tlsHost)).append('\n');
        }
        for (Rule rule : rules) appendRule(toml, "client", serviceId, rule, token);
        return toml.toString();
    }

    private static void appendRule(StringBuilder toml, String side, String pairId, Rule rule, String token) {
        String service = "connection_" + pairId.replace("-", "");
        if (!rule.name().equals("default")) service += "_" + rule.name() + "_" + rule.protocol();
        toml.append("\n[").append(side).append(".services.").append(service).append("]\ntype = ")
                .append(quoted(rule.protocol())).append("\n")
                .append(side.equals("server") ? "bind_addr" : "local_addr").append(" = ")
                .append(quoted(rule.address())).append("\ntoken = ").append(quoted(token)).append('\n');
    }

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

    static URI requirePeerUrl(String value) {
        URI uri = websocketUrl(value);
        if (!uri.getScheme().equals("wss")) throw INVALID.message("远端配对须填写 wss:// 连接地址");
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
        return DigestUtils.sha256Hex(token);
    }
}
