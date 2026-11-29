package io.github.dreamgallery.idoly.localify;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.UUID;

/** The saved selection is separate from the connection used by the current game process. */
final class ServerProfiles {
    static final String OFFICIAL = "official";
    private static final int LIMIT = 64, MAX_BYTES = 3 * 1024 * 1024;
    final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final File file;
    private String initialScope = OFFICIAL, legacySdkScope = "", legacySdkHash = "";
    String selected = "";
    boolean enabled;

    static final class Entry {
        final String id, name, scope;
        final JSONObject connection;
        Entry(String id, String name, JSONObject connection) throws Exception {
            this.id = id;
            this.name = name.trim();
            if (this.name.isEmpty() || this.name.length() > 80 || this.name.matches("(?s).*\\p{Cntrl}.*"))
                throw new IOException("名称应为 1 至 80 个可见字符");
            this.connection = normalize(connection);
            boolean sdk = usesSdk(this.connection);
            this.scope = digest((sdk ? "firebase" : "token") + "\n" + this.connection.getString("endpoint") + "\n" +
                (sdk ? this.connection.getInt("auth_port") : this.connection.getString("login_token")));
        }
    }
    private ServerProfiles(File file) { this.file = file; }
    static ServerProfiles load(Context context) throws Exception {
        return load(new File(context.getNoBackupFilesDir(), "idoly-server.json"));
    }
    static ServerProfiles load(File file) throws Exception {
        ServerProfiles result = new ServerProfiles(file);
        if (!file.exists()) return result;
        JSONObject json = AccountCredentials.readJson(file, MAX_BYTES);
        if (json.getInt("schema_version") != 3) {
            if (json.getInt("schema_version") != 1 && json.getInt("schema_version") != 2)
                throw new IOException("不支持此配置版本");
            if (json.getBoolean("enabled")) {
                Entry old = result.put(null, json.getString("endpoint"), json);
                result.enabled = true;
                result.initialScope = old.scope;
                if (usesSdk(old.connection)) {
                    result.legacySdkScope = old.scope;
                    result.legacySdkHash = digest(json.getString("endpoint"));
                }
            }
            result.save();
            return result;
        }
        result.initialScope = checkScope(json.getString("initial_scope"));
        result.legacySdkScope = json.getString("legacy_sdk_scope");
        result.legacySdkHash = json.getString("legacy_sdk_hash");
        if (!(result.legacySdkScope.isEmpty() && result.legacySdkHash.isEmpty()) &&
            !(isHash(result.legacySdkScope) && isHash(result.legacySdkHash)))
            throw new IOException("旧账号关联无效");
        JSONArray list = json.getJSONArray("profiles");
        if (list.length() > LIMIT) throw new IOException("配置数量过多");
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            String id = item.getString("id");
            if (!UUID.fromString(id).toString().equals(id) || result.entries.containsKey(id))
                throw new IOException("服务器编号无效");
            Entry entry = new Entry(id, item.getString("name"), item.getJSONObject("connection"));
            result.ensureUnique(entry);
            result.entries.put(id, entry);
        }
        result.selected = json.getString("selected");
        result.enabled = json.getBoolean("enabled");
        if (!result.selected.isEmpty() && !result.entries.containsKey(result.selected) ||
            result.enabled && result.selected.isEmpty()) throw new IOException("已选服务器不存在");
        return result;
    }
    Entry put(String id, String name, JSONObject connection) throws Exception {
        if (id != null && !entries.containsKey(id)) throw new IOException("服务器配置已不存在");
        if (id == null && entries.size() >= LIMIT) throw new IOException("最多可保存 64 个服务器");
        Entry entry = new Entry(id == null ? UUID.randomUUID().toString() : id, name, connection);
        ensureUnique(entry);
        entries.put(entry.id, entry);
        if (selected.isEmpty()) selected = entry.id;
        return entry;
    }
    private void ensureUnique(Entry entry) throws IOException {
        for (Entry other : entries.values())
            if (!other.id.equals(entry.id) && other.scope.equals(entry.scope))
                throw new IOException("同一连接已保存，请修改已有配置");
    }
    void select(String id) throws IOException {
        if (!entries.containsKey(id)) throw new IOException("请先添加并选择一个服务器");
        selected = id;
    }
    void setEnabled(boolean value) throws IOException {
        if (value) select(selected);
        enabled = value;
    }
    void remove(String id) {
        entries.remove(id);
        if (id.equals(selected)) {
            enabled = false;
            selected = entries.isEmpty() ? "" : entries.keySet().iterator().next();
        }
    }
    Entry active() { return enabled ? entries.get(selected) : null; }
    String initialScope() { return initialScope; }
    String sdkHash(Entry entry) { return legacySdkScope.equals(entry.scope) ? legacySdkHash : entry.scope; }
    void save() throws Exception {
        JSONArray list = new JSONArray();
        for (Entry entry : entries.values()) list.put(new JSONObject().put("id", entry.id)
            .put("name", entry.name).put("connection", entry.connection));
        JSONObject value = new JSONObject().put("schema_version", 3).put("enabled", enabled)
            .put("selected", selected).put("initial_scope", initialScope).put("legacy_sdk_scope", legacySdkScope)
            .put("legacy_sdk_hash", legacySdkHash).put("profiles", list);
        AccountCredentials.write(file, value.toString());
    }
    static boolean usesSdk(JSONObject value) { return value.optInt("schema_version") == 2; }
    static JSONObject official() throws Exception {
        return new JSONObject().put("schema_version", 1).put("enabled", false)
            .put("endpoint", "").put("login_token", "").put("ca_pem", "");
    }
    static String checkScope(String value) throws IOException {
        if (!OFFICIAL.equals(value) && !isHash(value)) throw new IOException("账号目录标识无效");
        return value;
    }
    private static boolean isHash(String value) { return value.matches("[a-f0-9]{64}"); }
    private static String digest(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        char[] digits = "0123456789abcdef".toCharArray(), out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            out[i * 2] = digits[(bytes[i] & 255) >>> 4];
            out[i * 2 + 1] = digits[bytes[i] & 15];
        }
        return new String(out);
    }
    private static JSONObject normalize(JSONObject raw) throws Exception {
        int version = raw.getInt("schema_version");
        boolean sdk = version == 2;
        if (version != 1 && !sdk) throw new IOException("不支持此连接格式");
        String address = raw.getString("endpoint").trim();
        URI uri = new URI(address);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if (host.isEmpty() || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null ||
            !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")) || port == 0 || port > 65535 ||
            !(scheme.equals("https") || scheme.equals("http") && !sdk &&
                (host.equals("127.0.0.1") || host.equals("[::1]") || host.equals("localhost"))))
            throw new IOException("请填写 HTTPS 服务地址；仅本机凭据连接可使用 HTTP");
        int defaultPort = scheme.equals("https") ? 443 : 80;
        String endpoint = scheme + "://" + host + (port == -1 || port == defaultPort ? "" : ":" + port);
        String pem = raw.getString("ca_pem").trim();
        if (pem.length() > 32768 || pem.contains("PRIVATE KEY")) throw new IOException("请仅填写公开的 CA 证书");
        if (!pem.isEmpty()) {
            try (ByteArrayInputStream stream = new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII))) {
                if (!pem.startsWith("-----BEGIN CERTIFICATE-----") || !pem.endsWith("-----END CERTIFICATE-----") ||
                    CertificateFactory.getInstance("X.509").generateCertificates(stream).isEmpty())
                    throw new IOException("CA 证书格式无效");
            }
        }
        JSONObject connection = new JSONObject().put("schema_version", version).put("enabled", true)
            .put("endpoint", endpoint).put("ca_pem", pem);
        if (sdk) {
            String provider = raw.getString("provider");
            Object p = raw.get("auth_port");
            if (!(provider.equals("firebase") || provider.equals("sumire")) ||
                !(p instanceof Integer || p instanceof Long) || ((Number)p).longValue() < 1 || ((Number)p).longValue() > 65535)
                throw new IOException("请填写 1 至 65535 的本机认证端口");
            connection.put("provider", "firebase").put("auth_port", p);
        } else {
            String token = raw.getString("login_token");
            if (!token.matches("[A-Za-z0-9_.~-]{16,1024}")) throw new IOException("请填写服务器提供的独立凭据（16 至 1024 位）");
            connection.put("login_token", token);
        }
        return connection;
    }
}
