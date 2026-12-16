package app.magpie.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class BackupPayload {
    private static final String FORMAT = "magpie-backup";
    private static final String KDF = "pbkdf2-sha256";
    private static final int MOVED_SIGN_INS_VERSION = 3;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String[] API_ADDRESSES = {
            "chat", "responses", "anthropic", "gemini", "decide", "mediaURL", "modelsURL", "balanceURL"
    };
    private static final String WORKBUDDY_PACKAGE = "@magpie-community/opencode-workbuddy-auth";
    private final JSONObject bundle;
    private int merged, separated;
    private int rewritten, retained;
    private boolean addressesChecked;

    private BackupPayload(JSONObject bundle) {
        this.bundle = bundle;
    }

    static BackupPayload open(File input, char[] password) throws Exception {
        JSONObject envelope = readObject(input);
        int version = envelope.getInt("version");
        if (!FORMAT.equals(envelope.optString("format"))) throw new IOException("请选择 Magpie 加密备份。");
        if (version < 1 || version > MOVED_SIGN_INS_VERSION || !KDF.equals(envelope.optString("kdf"))) {
            throw new IOException("此备份需要更新版本的 Magpie。");
        }
        int rounds = envelope.getInt("iterations");
        byte[] salt = decode(envelope, "salt"), nonce = decode(envelope, "nonce");
        if (rounds < 100000 || rounds > 10000000 || salt.length < 16 || nonce.length != 12) {
            throw new IOException("备份格式有误。");
        }
        Cipher decrypt = cipher(Cipher.DECRYPT_MODE, password, version, rounds, salt, nonce);
        byte[] plain;
        try {
            plain = decrypt.doFinal(decode(envelope, "data"));
        } catch (AEADBadTagException ex) {
            throw new IOException("备份口令不正确，或文件已损坏。");
        }
        try {
            return new BackupPayload(new JSONObject(new String(plain, StandardCharsets.UTF_8)));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    String summary() {
        JSONArray ps = array(bundle, "providers");
        int models = 0;
        for (int i = 0; i < ps.length(); i++) models += array(ps.optJSONObject(i), "models").length();
        JSONObject signIns = bundle.optJSONObject("signIns");
        return ps.length() + " 个供应商，" + models + " 个模型，" + array(bundle, "groups").length()
                + " 个分组，" + array(bundle, "plugins").length() + " 个插件，"
                + (count(signIns, "logins") + count(signIns, "plugins") + count(signIns, "moved")) + " 个登录记录"
                + (merged == 0 ? "" : "，合并 " + merged + " 个已有渠道")
                + (separated == 0 ? "" : "，另存 " + separated + " 个不同连接的渠道")
                + (addressesChecked ? "，改写 " + rewritten + " 个回环地址，保留 " + retained + " 个回环地址" : "")
                + (addressesChecked && rewritten + retained == 0 && workBuddyNeedsLogin()
                    ? "。WorkBuddy 插件的可迁移登录未随备份提供，可在手机管理台登录。" : "");
    }

    void writeMobile(File target, char[] password, File phoneProviders) throws Exception {
        writeMobile(target, password, phoneProviders, "");
    }

    void writeMobile(File target, char[] password, File phoneProviders, String bridgeHost) throws Exception {
        JSONObject mobile = new JSONObject(bundle.toString());
        for (String field : new String[]{"settings", "settingsKeys", "gatewayKeys", "accountGroups",
                "proxies", "agents", "agentFiles", "library", "libraryKeys", "memory", "profiles"}) {
            mobile.remove(field);
        }
        JSONArray incoming = array(mobile, "providers");
        rewriteBridgeAddresses(incoming, normalizeBridgeHost(bridgeHost));
        JSONObject store = phoneProviders.isFile() ? readObject(phoneProviders) : new JSONObject();
        reconcile(incoming, array(store, "providers"), mobile);

        // The filtered bundle has no Library, but moved sign-ins still require version 3.
        int version = count(mobile.optJSONObject("signIns"), "moved") > 0 ? MOVED_SIGN_INS_VERSION : 1;
        int rounds = 600000;
        byte[] salt = new byte[16], nonce = new byte[12];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(nonce);
        Cipher encrypt = cipher(Cipher.ENCRYPT_MODE, password, version, rounds, salt, nonce);
        byte[] plain = mobile.toString().getBytes(StandardCharsets.UTF_8);
        byte[] data;
        try {
            data = encrypt.doFinal(plain);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
        JSONObject envelope = new JSONObject().put("format", FORMAT).put("version", version).put("kdf", KDF)
                .put("iterations", rounds).put("salt", encode(salt)).put("nonce", encode(nonce)).put("data", encode(data));
        Files.write(target.toPath(), envelope.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String normalizeBridgeHost(String raw) throws IOException {
        String host = raw == null ? "" : raw.trim();
        if (host.isEmpty()) return "";
        String authority = bracketIPv6(host);
        try {
            URI uri = new URI("http://" + authority);
            if (authority.equals(uri.getHost())) {
                return host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
            }
        } catch (URISyntaxException ignored) { }
        throw new IOException("请输入单独的 IP 地址或主机名，不含协议、端口和路径。");
    }

    private static String bracketIPv6(String host) {
        return host.indexOf(':') >= 0 && !host.startsWith("[") ? "[" + host + "]" : host;
    }

    private void rewriteBridgeAddresses(JSONArray providers, String bridgeHost) throws JSONException {
        rewritten = retained = 0;
        String replacement = bracketIPv6(bridgeHost);
        for (int i = 0; i < providers.length(); i++) {
            JSONObject provider = providers.getJSONObject(i);
            for (String field : API_ADDRESSES) {
                Object value = provider.opt(field);
                if (!(value instanceof String)) continue;
                String address = (String) value;
                URI uri;
                try {
                    uri = new URI(address);
                } catch (URISyntaxException ignored) {
                    continue;
                }
                if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) continue;
                if (uri.getPort() > 65535 || !isLoopback(uri.getHost())) continue;
                if (replacement.isEmpty() || replacement.equalsIgnoreCase(uri.getHost())) {
                    retained++;
                    continue;
                }
                int start = uri.getScheme().length() + 3;
                if (uri.getRawUserInfo() != null) start += uri.getRawUserInfo().length() + 1;
                provider.put(field, address.substring(0, start) + replacement
                        + address.substring(start + uri.getHost().length()));
                rewritten++;
            }
        }
        addressesChecked = true;
    }

    private static boolean isLoopback(String host) {
        if (host == null) return false;
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if ("localhost".equalsIgnoreCase(host) || host.toLowerCase(java.util.Locale.ROOT).endsWith(".localhost")) return true;
        if (host.matches("127(?:\\.[0-9]{1,3}){3}")) return true;
        if (!host.startsWith("[")) return false;
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (UnknownHostException ignored) {
            return false;
        }
    }

    private boolean workBuddyNeedsLogin() {
        JSONArray plugins = array(bundle, "plugins");
        boolean installed = false;
        for (int i = 0; i < plugins.length(); i++) {
            JSONObject plugin = plugins.optJSONObject(i);
            if (plugin == null) continue;
            String spec = plugin.optString("spec");
            if (spec.equals(WORKBUDDY_PACKAGE) || spec.startsWith(WORKBUDDY_PACKAGE + "@")) {
                installed = true;
                break;
            }
        }
        if (!installed) return false;
        JSONObject signIns = bundle.optJSONObject("signIns");
        if (signIns == null) return true;
        for (String field : new String[]{"plugins", "moved"}) {
            JSONObject records = signIns.optJSONObject(field);
            if (records == null) continue;
            for (Iterator<String> it = records.keys(); it.hasNext();) {
                String key = it.next();
                int account = key.indexOf('#');
                if (workBuddyId(account < 0 ? key : key.substring(0, account)) && !records.isNull(key)) return false;
            }
        }
        JSONArray logins = array(signIns, "logins");
        for (int i = 0; i < logins.length(); i++) {
            JSONObject login = logins.optJSONObject(i);
            if (login != null && workBuddyId(login.optString("agent"))) return false;
        }
        return true;
    }

    private static boolean workBuddyId(String id) {
        if (id.startsWith("plugin:")) id = id.substring("plugin:".length());
        return id.equals("workbuddy") || id.equals("workbuddy-ai");
    }

    private void reconcile(JSONArray incoming, JSONArray local, JSONObject mobile) throws JSONException {
        Map<String, JSONObject> existing = new HashMap<>();
        Set<String> reserved = new HashSet<>();
        Map<String, String> aliases = new HashMap<>();
        for (int i = 0; i < local.length(); i++) {
            JSONObject row = local.getJSONObject(i);
            existing.put(row.getString("id"), row);
        }
        for (int i = 0; i < incoming.length(); i++) reserved.add(incoming.getJSONObject(i).getString("id"));
        Set<JSONObject> preserved = new HashSet<>();
        merged = separated = 0;
        boolean hasKeys = mobile.optBoolean("providersKeys", mobile.optBoolean("keys"));
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject desktop = incoming.getJSONObject(i);
            desktop.remove("proxy");
            desktop.remove("accountProxies");
            String id = desktop.getString("id");
            JSONObject phone = existing.get(id);
            if (phone == null) continue;
            if (!sameConnection(phone, desktop, hasKeys)) {
                String stem = id + "-desktop", alias = stem;
                int suffix = 2;
                while (reserved.contains(alias) || (existing.containsKey(alias)
                        && !sameConnection(existing.get(alias), desktop, hasKeys))) {
                    alias = stem + "-" + suffix++;
                }
                reserved.add(alias);
                aliases.put(id, alias);
                desktop.put("id", alias);
                desktop.put("name", desktop.optString("name", id) + "（桌面）");
                desktop.remove("was");
                desktop.remove("gave");
                separated++;
                phone = existing.get(alias);
                if (phone == null) continue;
            }
            JSONObject result = new JSONObject(phone.toString());
            mergeModels(result, desktop);
            incoming.put(i, result);
            preserved.add(result);
            merged++;
        }
        if (aliases.isEmpty()) return;
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject p = incoming.getJSONObject(i);
            if (!preserved.contains(p)) remapFields(p, aliases, "fallback");
        }
        JSONArray groups = array(mobile, "groups");
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.getJSONObject(i);
            remapFields(group, aliases, "members", "match", "matched", "placed", "off", "pick",
                    "review", "classifier", "classifierMore", "fast", "ultra", "seen", "weights", "effortMaps", "rules");
        }
        JSONArray order = array(mobile, "order");
        for (int i = 0; i < order.length(); i++) {
            String id = order.getString(i);
            if (aliases.containsKey(id)) order.put(i, aliases.get(id));
        }
    }

    private static void mergeModels(JSONObject phone, JSONObject desktop) throws JSONException {
        if (phone.optBoolean("noModels")) return;
        JSONArray current = array(phone, "models"), incoming = array(desktop, "models");
        // An empty list follows the provider's discovered catalogue.
        if (current.length() == 0 || incoming.length() == 0) return;
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < current.length(); i++) ids.add(current.getString(i));
        for (int i = 0; i < incoming.length(); i++) ids.add(incoming.getString(i));
        phone.put("models", new JSONArray(ids));
        JSONObject contexts = phone.optJSONObject("contexts"), other = desktop.optJSONObject("contexts");
        if (other != null) {
            if (contexts == null) contexts = new JSONObject();
            for (Iterator<String> it = other.keys(); it.hasNext();) {
                String id = it.next();
                if (!contexts.has(id) && ids.contains(id)) contexts.put(id, other.get(id));
            }
            phone.put("contexts", contexts);
        }
    }

    private static boolean sameConnection(JSONObject phone, JSONObject desktop, boolean hasKeys) {
        for (String key : new String[]{"chat", "responses", "anthropic", "gemini", "decide", "mediaURL", "modelsURL"}) {
            if (!phone.optString(key).replaceFirst("/+$", "").equals(desktop.optString(key).replaceFirst("/+$", ""))) return false;
        }
        if (hasKeys) {
            for (String key : new String[]{"key", "accessKeyID", "secretAccessKey", "sessionToken", "keys", "headers", "keyAccessKeys"}) {
                if (!equalJSON(phone.opt(key), desktop.opt(key))) return false;
            }
        }
        return true;
    }

    private static boolean equalJSON(Object left, Object right) {
        if (left == right) return true;
        if (left instanceof JSONObject && right instanceof JSONObject) {
            JSONObject a = (JSONObject) left, b = (JSONObject) right;
            if (a.length() != b.length()) return false;
            for (Iterator<String> it = a.keys(); it.hasNext();) {
                String key = it.next();
                if (!b.has(key) || !equalJSON(a.opt(key), b.opt(key))) return false;
            }
            return true;
        }
        if (left instanceof JSONArray && right instanceof JSONArray) {
            JSONArray a = (JSONArray) left, b = (JSONArray) right;
            if (a.length() != b.length()) return false;
            for (int i = 0; i < a.length(); i++) if (!equalJSON(a.opt(i), b.opt(i))) return false;
            return true;
        }
        return left != null && left.equals(right);
    }

    private static void remapFields(JSONObject obj, Map<String, String> aliases, String... fields) throws JSONException {
        for (String name : fields) if (obj.has(name)) obj.put(name, remap(obj.get(name), aliases));
    }

    private static Object remap(Object value, Map<String, String> aliases) throws JSONException {
        if (value instanceof String) {
            String s = (String) value;
            int slash = s.indexOf('/');
            if (slash > 0 && aliases.containsKey(s.substring(0, slash))) {
                return aliases.get(s.substring(0, slash)) + s.substring(slash);
            }
        } else if (value instanceof JSONArray) {
            JSONArray items = (JSONArray) value;
            for (int i = 0; i < items.length(); i++) items.put(i, remap(items.get(i), aliases));
        } else if (value instanceof JSONObject) {
            JSONObject fields = (JSONObject) value;
            ArrayList<String> keys = new ArrayList<>();
            for (Iterator<String> it = fields.keys(); it.hasNext();) keys.add(it.next());
            for (String key : keys) {
                String newKey = (String) remap(key, aliases);
                Object next = remap(fields.get(key), aliases);
                if (!newKey.equals(key)) fields.remove(key);
                fields.put(newKey, next);
            }
        }
        return value;
    }

    private static Cipher cipher(int mode, char[] password, int version, int rounds, byte[] salt, byte[] nonce)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, rounds, 256);
        byte[] key;
        try {
            key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        } finally {
            Arrays.fill(key, (byte) 0);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : salt) hex.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        String aad = FORMAT + "/" + version + "/" + KDF + "/" + rounds + "/" + hex;
        cipher.updateAAD(aad.getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }

    private static JSONObject readObject(File file) throws Exception {
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        return new JSONObject(text.startsWith("\ufeff") ? text.substring(1) : text);
    }

    private static String encode(byte[] data) {
        return Base64.getEncoder().encodeToString(data);
    }

    private static byte[] decode(JSONObject object, String key) throws JSONException {
        return Base64.getDecoder().decode(object.getString(key));
    }

    private static JSONArray array(JSONObject object, String key) {
        JSONArray items = object == null ? null : object.optJSONArray(key);
        return items == null ? new JSONArray() : items;
    }

    private static int count(JSONObject object, String key) {
        Object items = object == null ? null : object.opt(key);
        if (items instanceof JSONObject) return ((JSONObject) items).length();
        return items instanceof JSONArray ? ((JSONArray) items).length() : 0;
    }
}
