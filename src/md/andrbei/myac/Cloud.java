package md.andrbei.myac;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Связь через облако MSmartHome: вход, список кондиционеров, ключ для домашней сети, команды издалека. */
final class Cloud implements Link {
    static final String BASE = "https://mp-prod.appsmb.com/mas/v5/app/proxy?alias=";
    private static final String APP_ID = "1010";
    private static final String APP_KEY = "ac21b9f9cbfe4ca5a88562ef25e2b768";
    private static final String IOT_KEY = "meicloud";
    private static final String HMAC_KEY = "PROD_VnoClJI9aikS8dyy";
    private static final Charset8 U = new Charset8();

    /** Ошибка облака с кодом. */
    static final class CloudError extends IOException {
        final int code;

        CloudError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    static final class Device {
        final String id, name, sn;
        final boolean online;

        Device(String id, String name, String sn, boolean online) {
            this.id = id;
            this.name = name;
            this.sn = sn;
            this.online = online;
        }
    }

    private static final class Charset8 {
        byte[] b(String s) {
            return s.getBytes(StandardCharsets.UTF_8);
        }
    }

    private final String base, account, password, deviceId;
    private String url, token, uid;
    private byte[] aesKey, aesIv;
    private String appliance;
    private long nextLogin;

    Cloud(String base, String account, String password, String deviceId) {
        this.base = base;
        this.url = base;
        this.account = account;
        this.password = password;
        this.deviceId = deviceId;
    }

    void use(String applianceId) {
        appliance = applianceId;
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        return Frames.hex(b);
    }

    private static String digest(String name, String s) throws GeneralSecurityException {
        return Frames.hex(MessageDigest.getInstance(name).digest(U.b(s)));
    }

    private static byte[] cbc(int mode, byte[] key, byte[] iv, byte[] d) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(mode, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return c.doFinal(d);
    }

    private static byte[] part(int from) throws GeneralSecurityException {
        return U.b(digest("SHA-256", APP_KEY).substring(from, from + 16));
    }

    private static String stamp() {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private JSONObject general() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("src", APP_ID).put("format", "2").put("stamp", stamp()).put("platformId", "1").put("deviceId", deviceId);
        o.put("reqId", randomHex(16)).put("uid", uid == null ? JSONObject.NULL : uid).put("clientType", "1");
        return o.put("appId", APP_ID).put("language", "en_US");
    }

    private JSONObject request(String endpoint, JSONObject data) throws IOException, JSONException, GeneralSecurityException {
        String text = data.toString();
        String random = String.valueOf(System.currentTimeMillis() / 1000);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(U.b(HMAC_KEY), "HmacSHA256"));
        String sign = Frames.hex(mac.doFinal(U.b(IOT_KEY + text + random)));
        HttpURLConnection c = (HttpURLConnection) new URL(url + endpoint).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestMethod("POST");
            c.setInstanceFollowRedirects(false);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("secretVersion", "1");
            c.setRequestProperty("sign", sign);
            c.setRequestProperty("random", random);
            c.setRequestProperty("x-recipe-app", APP_ID);
            c.setRequestProperty("Authorization", "Basic " + base64(U.b(APP_KEY + ":" + IOT_KEY)));
            if (uid != null) c.setRequestProperty("uid", uid);
            if (token != null) c.setRequestProperty("accessToken", token);
            try (OutputStream o = c.getOutputStream()) {
                o.write(U.b(text));
            }
            int http = c.getResponseCode();
            if (http != 200) throw new IOException("облако ответило " + http);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[4096];
                for (int n; (n = in.read(b)) > 0; ) buf.write(b, 0, n);
            }
            JSONObject r = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
            int code = Integer.parseInt(r.optString("code", "-1"));
            if (code != 0) throw new CloudError(code, r.optString("msg", ""));
            JSONObject d = r.optJSONObject("data");
            return d == null ? new JSONObject() : d;
        } finally {
            c.disconnect();
        }
    }

    static String base64(byte[] d) {
        String abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int v = (d[i] & 0xFF) << 16 | (i + 1 < d.length ? (d[i + 1] & 0xFF) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 0xFF : 0);
            s.append(abc.charAt(v >> 18)).append(abc.charAt(v >> 12 & 63));
            s.append(i + 1 < d.length ? abc.charAt(v >> 6 & 63) : '=').append(i + 2 < d.length ? abc.charAt(v & 63) : '=');
        }
        return s.toString();
    }

    /** Адрес сервера приходит от облака: принимаем только https-серверы Midea. */
    private boolean trusted(String u) {
        if (!base.equals(BASE)) return true; // проверка на имитации
        return u.matches("https://[a-z0-9.-]+\\.(appsmb\\.com|smartmidea\\.net|midea\\.com)(:443)?/.*");
    }

    synchronized void login() throws IOException {
        try {
            token = null;
            uid = null;
            url = base;
            try {
                JSONObject q = general();
                q.put("clientType", 8).put("clientSrc", 8).put("userType", "0");
                q.put("userName", Frames.hex(cbc(Cipher.ENCRYPT_MODE, part(0), part(16), U.b(account))));
                String mas = request("/v1/unitcenter/router/user/name", q).optString("masUrl", "");
                if (!mas.isEmpty() && trusted(mas)) url = mas;
            } catch (CloudError ignored) {
                // сервер по умолчанию
            }
            String loginId = request("/v1/user/login/id/get", general().put("loginAccount", account)).getString("loginId");
            JSONObject iot = general();
            iot.remove("uid");
            String st = stamp();
            iot.put("iampwd", digest("SHA-256", loginId + digest("MD5", digest("MD5", password)) + APP_KEY));
            iot.put("password", digest("SHA-256", loginId + digest("SHA-256", password) + APP_KEY));
            iot.put("loginAccount", account).put("stamp", st);
            JSONObject body = new JSONObject().put("iotData", iot).put("stamp", st);
            body.put("data", new JSONObject().put("appKey", APP_KEY).put("deviceId", deviceId).put("platform", "2"));
            JSONObject r = request("/mj/user/login", body);
            aesKey = cbc(Cipher.DECRYPT_MODE, part(0), part(16), Frames.hex(r.getString("accessToken")));
            aesIv = cbc(Cipher.DECRYPT_MODE, part(0), part(16), Frames.hex(r.getString("randomData")));
            uid = r.getString("uid");
            token = r.getJSONObject("mdata").getString("accessToken");
        } catch (JSONException | GeneralSecurityException e) {
            throw new IOException("непонятный ответ облака", e);
        }
    }

    /** Вход, если сеанса нет. После отказа ждём, чтобы облако не заблокировало аккаунт. */
    private void ready() throws IOException {
        if (token != null) return;
        long now = System.currentTimeMillis();
        if (now < nextLogin) throw new IOException("жду перед новым входом");
        nextLogin = now + 60000;
        login();
        nextLogin = System.currentTimeMillis() + 15000;
    }

    synchronized List<Device> devices() throws IOException {
        ready();
        try {
            JSONArray list = request("/v1/appliance/user/list/get", general()).optJSONArray("list");
            List<Device> out = new ArrayList<>();
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject a = list.getJSONObject(i);
                if (!"0xac".equalsIgnoreCase(a.optString("type"))) continue;
                String sn = a.optString("sn", "");
                if (!sn.isEmpty()) {
                    try {
                        sn = new String(cbc(Cipher.DECRYPT_MODE, aesKey, aesIv, Frames.hex(sn)), StandardCharsets.UTF_8);
                    } catch (GeneralSecurityException | NumberFormatException e) {
                        sn = "";
                    }
                }
                out.add(new Device(a.get("id").toString(), a.optString("name", "Кондиционер"), sn, "1".equals(a.optString("onlineStatus"))));
            }
            return out;
        } catch (JSONException | GeneralSecurityException e) {
            throw new IOException("непонятный ответ облака", e);
        }
    }

    /** Ключи для прямой связи дома: пары token, key. */
    synchronized List<String[]> keys(long id) throws IOException {
        ready();
        List<String[]> out = new ArrayList<>();
        for (int order = 0; order < 2; order++) {
            try {
                byte[] b = new byte[6];
                for (int i = 0; i < 6; i++) b[order == 0 ? i : 5 - i] = (byte) (id >> 8 * i);
                byte[] h = Lan.hash("SHA-256", b);
                byte[] u = new byte[16];
                for (int i = 0; i < 16; i++) u[i] = (byte) (h[i] ^ h[i + 16]);
                String udp = Frames.hex(u);
                JSONArray list = request("/v1/iot/secure/getToken", general().put("udpid", udp).put("applianceCodes", String.valueOf(id)))
                        .optJSONArray("tokenlist");
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject t = list.getJSONObject(i);
                    if (udp.equals(t.optString("udpId"))) out.add(new String[] {t.getString("token"), t.getString("key")});
                }
            } catch (CloudError ignored) {
                // второй порядок байт может подойти
            } catch (JSONException | GeneralSecurityException e) {
                throw new IOException("непонятный ответ облака", e);
            }
        }
        return out;
    }

    static String decimal(byte[] d) {
        StringBuilder s = new StringBuilder();
        for (byte b : d) s.append(s.length() == 0 ? "" : ",").append((int) b);
        return s.toString();
    }

    static byte[] undecimal(String s) {
        String[] p = s.trim().split(",");
        byte[] b = new byte[p.length];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(p[i].trim());
        return b;
    }

    @Override
    public synchronized byte[] ask(byte[] frame, int group) throws IOException {
        for (int attempt = 0; ; attempt++) {
            ready();
            try {
                JSONObject q = general().put("applianceCode", appliance).put("timestamp", "true").put("isFull", "false");
                q.put("order", Frames.hex(cbc(Cipher.ENCRYPT_MODE, aesKey, aesIv, U.b(decimal(frame)))));
                String reply = request("/v1/appliance/transparent/send", q).optString("reply", "");
                if (reply.isEmpty()) return null;
                byte[] b = Frames.body(undecimal(new String(cbc(Cipher.DECRYPT_MODE, aesKey, aesIv, Frames.hex(reply)), StandardCharsets.UTF_8)));
                return (group < 0 ? Frames.isState(b) : Frames.isGroup(b, group)) ? b : null;
            } catch (CloudError e) {
                if (e.code == 1306) return null; // команда принята, ответа нет
                if (e.code == 1307) throw e; // кондиционер не в сети
                token = null; // сеанс устарел
                if (attempt > 0) throw e;
            } catch (JSONException | GeneralSecurityException | NumberFormatException e) {
                throw new IOException("непонятный ответ облака", e);
            }
        }
    }

    @Override
    public void close() {
        // отдельного соединения нет
    }

}
