package md.andrbei.myac;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Логика: выбирает связь (дом или интернет), читает показания, выполняет команды. Вызывается из одного потока. */
final class Engine {
    interface Env {
        boolean wifi();
        Lan.Binder binder();
        JSONObject secret();
        void saveSecret(JSONObject o) throws IOException;
        String get(String k, String def);
        void put(String k, String v);
    }

    private static final String[] MODES = {"", "AUTO", "COOL", "DRY", "HEAT", "FAN"};
    private static final int[] FANS = {102, 40, 60, 80};
    private static final String[] FAN_NAMES = {"AUTO", "LOW", "MEDIUM", "HIGH"};
    private static final int[] SWINGS = {0, 12, 3, 15};
    private static final String[] SWING_NAMES = {"OFF", "UPDOWN", "LEFTRIGHT", "BOTH"};

    private final Env env;
    private final String cloudBase;
    private JSONObject conf;
    private Lan lan;
    private Cloud cloud;
    private long lanRetry;
    private boolean home;
    private int round;
    private final ArrayDeque<double[]> ticks = new ArrayDeque<>();
    private double lastTotal = -1;
    private JSONObject last;

    Engine(Env env, String cloudBase) {
        this.env = env;
        this.cloudBase = cloudBase;
        conf = env.secret();
    }

    boolean ready() {
        return conf != null && conf.has("id");
    }

    boolean atHome() {
        return home;
    }

    private Cloud cloud() {
        if (cloud == null) {
            cloud = new Cloud(cloudBase, conf.optString("account"), conf.optString("password"), conf.optString("device"));
            cloud.use(conf.optString("id"));
        }
        return cloud;
    }

    /** Вход. Возвращает список кондиционеров аккаунта. */
    JSONArray login(String account, String password) throws IOException, JSONException {
        String device = Cloud.randomHex(8);
        Cloud c = new Cloud(cloudBase, account, password, device);
        c.login();
        JSONObject o = new JSONObject().put("account", account).put("password", password).put("device", device);
        JSONArray out = new JSONArray();
        for (Cloud.Device d : c.devices()) out.put(new JSONObject().put("id", d.id).put("name", d.name));
        cloud = c;
        conf = o;
        return out;
    }

    void choose(String id, String name) throws IOException, JSONException {
        cloud.use(id);
        JSONArray keys = new JSONArray();
        try {
            for (String[] k : cloud.keys(Long.parseLong(id))) keys.put(new JSONArray().put(k[0]).put(k[1]));
        } catch (IOException | NumberFormatException e) {
            // без ключа останется связь через интернет
        }
        conf.put("id", id).put("name", name).put("keys", keys);
        env.saveSecret(conf);
        lanRetry = 0;
    }

    void logout() {
        close();
        conf = null;
        cloud = null;
        last = null;
        ticks.clear();
        lastTotal = -1;
    }

    void close() {
        if (lan != null) lan.close();
        lan = null;
        lanRetry = 0;
    }

    private Link link() {
        if (!env.wifi()) {
            if (lan != null) lan.close();
            lan = null;
        } else if (lan == null || !lan.isOpen()) {
            lan = null;
            if (System.currentTimeMillis() >= lanRetry) openLan();
        }
        home = lan != null;
        return home ? lan : cloud();
    }

    private void openLan() {
        lanRetry = System.currentTimeMillis() + 60000;
        JSONArray keys = conf.optJSONArray("keys");
        long id;
        try {
            id = Long.parseLong(conf.optString("id"));
        } catch (NumberFormatException e) {
            return;
        }
        if (keys == null || keys.length() == 0) return;
        String host = env.get("host", "");
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1 || host.isEmpty()) {
                String found = Lan.find(id, env.binder(), "255.255.255.255", 6445, 2500);
                if (found == null || pass == 1 && found.equals(host)) return;
                host = found;
                env.put("host", host);
            }
            for (int i = 0; i < keys.length(); i++) {
                JSONArray k = keys.optJSONArray(i);
                Lan l = new Lan(host, 6444, id);
                try {
                    l.open(Frames.hex(k.optString(0)), Frames.hex(k.optString(1)), env.binder());
                    lan = l;
                    return;
                } catch (Lan.KeyRejected e) {
                    // попробуем второй ключ
                } catch (IOException e) {
                    break;
                }
            }
        }
    }

    /** Состояние блока; если домашняя связь оборвалась, сразу пробуем ещё раз другим путём. */
    private byte[] state() throws IOException {
        IOException error = null;
        for (int i = 0; i < 2; i++) {
            Link l = link();
            try {
                byte[] b = l.ask(Frames.stateQuery(), -1);
                if (b != null) return b;
                if (l == lan) lan.close();
            } catch (IOException e) {
                error = e;
            }
            if (l != lan && lan == null) break;
        }
        throw error != null ? error : new IOException("кондиционер не ответил");
    }

    private byte[] group(int g) throws IOException {
        Link l = lan != null && lan.isOpen() ? lan : cloud();
        return l.ask(Frames.groupQuery(g), g);
    }

    JSONObject poll() throws IOException, JSONException {
        JSONObject o = describe(Frames.State.parse(state()));
        // Издалека спрашиваем реже, чтобы не нагружать облако
        boolean all = home || round % 3 == 0;
        round++;
        JSONObject more = last != null && last.has("more") ? last.getJSONObject("more") : new JSONObject();
        try {
            readMore(more, all);
        } catch (IOException e) {
            // главное уже прочитано, дополнительные показания обновятся в следующий раз
        }
        o.put("more", more);
        last = o;
        return o;
    }

    private void readMore(JSONObject more, boolean all) throws IOException, JSONException {
        byte[] b;
        if ((b = group(1)) != null) {
            more.put("freq", b[4] & 0xFF).put("volt", (b[8] & 0xFF) * 32 / 25 + 40);
            more.put("t2", ((b[11] & 0xFF) - 30) / 2.0).put("t3", ((b[12] & 0xFF) - 50) / 2.0);
        }
        if ((b = group(4)) != null) energy(b, more);
        if (all) {
            if ((b = group(2)) != null) more.put("fanIn", (b[5] & 0xFF) * 8);
            if ((b = group(3)) != null) more.put("fanOut", (b[10] & 0xFF) * 8);
        }
    }

    private static int bcd(byte x) {
        return (x >> 4 & 0x0F) * 10 + (x & 0x0F);
    }

    void energy(byte[] b, JSONObject more) throws JSONException {
        double total = bcd(b[4]) * 10000 + bcd(b[5]) * 100 + bcd(b[6]) + bcd(b[7]) / 100.0;
        if (total <= 0) return;
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        for (String[] p : new String[][] {{"day", day}, {"month", day.substring(0, 7)}}) {
            String[] saved = env.get(p[0], "").split("\\|");
            double from = total;
            try {
                if (saved.length == 2 && saved[0].equals(p[1]) && Double.parseDouble(saved[1]) <= total) from = Double.parseDouble(saved[1]);
                else env.put(p[0], p[1] + "|" + total);
            } catch (NumberFormatException e) {
                env.put(p[0], p[1] + "|" + total);
            }
            more.put(p[0], Math.round((total - from) * 100) / 100.0);
        }
        more.put("total", total);
        double now = System.currentTimeMillis() / 1000.0;
        if (lastTotal >= 0 && total != lastTotal) ticks.add(new double[] {now, total});
        lastTotal = total;
        while (!ticks.isEmpty() && now - ticks.peek()[0] > 300) ticks.poll();
        Object w = JSONObject.NULL;
        if (more.optInt("freq", 1) == 0) {
            ticks.clear();
            w = 0;
        } else if (ticks.size() > 1 && ticks.peekLast()[0] - ticks.peek()[0] >= 45) {
            double[] a = ticks.peek(), z = ticks.peekLast();
            double v = Math.min((z[1] - a[1]) * 3.6e6 / (z[0] - a[0]), 36000 / Math.max(now - z[0], 1));
            w = Math.round(v / 10) * 10;
        }
        more.put("watts", w);
    }

    private JSONObject describe(Frames.State s) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("home", home).put("name", conf.optString("name", "Кондиционер"));
        o.put("power", s.power).put("mode", s.mode > 0 && s.mode < 6 ? MODES[s.mode] : "AUTO").put("set", s.set);
        o.put("fan", name(FANS, FAN_NAMES, s.fan)).put("swing", name(SWINGS, SWING_NAMES, s.swing));
        o.put("turbo", s.turbo).put("eco", s.eco).put("sleep", s.sleep).put("freeze", s.freeze);
        o.put("room", s.room == null ? JSONObject.NULL : s.room).put("outdoor", s.outdoor == null ? JSONObject.NULL : s.outdoor);
        o.put("error", s.error).put("filter", s.filter).put("at", System.currentTimeMillis());
        if (last != null && last.has("more")) o.put("more", last.getJSONObject("more"));
        return o;
    }

    private static String name(int[] values, String[] names, int v) {
        for (int i = 0; i < values.length; i++) if (values[i] == v) return names[i];
        return "";
    }

    private static int value(int[] values, String[] names, String n) {
        for (int i = 0; i < names.length; i++) if (names[i].equals(n)) return values[i];
        throw new IllegalArgumentException(n);
    }

    /** Меняет только перечисленные настройки, остальное берёт из свежего состояния блока. */
    JSONObject set(JSONObject want) throws IOException, JSONException {
        Frames.State s = Frames.State.parse(state());
        s.beep = "1".equals(env.get("beep", "0"));
        for (java.util.Iterator<String> it = want.keys(); it.hasNext(); ) {
            String k = it.next();
            boolean on = want.optBoolean(k);
            switch (k) {
                case "power": s.power = on; break;
                case "set":
                    double t = want.getDouble(k);
                    if (!(t >= 16 && t <= 30) || t * 2 != Math.floor(t * 2)) throw new IllegalArgumentException(k);
                    s.set = t;
                    break;
                case "mode":
                    int m = java.util.Arrays.asList(MODES).indexOf(want.getString(k));
                    if (m < 1) throw new IllegalArgumentException(k);
                    s.mode = m;
                    break;
                case "fan": s.fan = value(FANS, FAN_NAMES, want.getString(k)); break;
                case "swing": s.swing = value(SWINGS, SWING_NAMES, want.getString(k)); break;
                case "turbo": case "eco": case "sleep": case "freeze":
                    if (on) s.turbo = s.eco = s.sleep = s.freeze = false; // взаимоисключающие режимы
                    if (k.equals("turbo")) s.turbo = on;
                    if (k.equals("eco")) s.eco = on;
                    if (k.equals("sleep")) s.sleep = on;
                    if (k.equals("freeze")) s.freeze = on;
                    break;
                default: throw new IllegalArgumentException(k);
            }
        }
        Link l = lan != null && lan.isOpen() ? lan : cloud();
        l.ask(s.command(), -1);
        try {
            Thread.sleep(home ? 600 : 1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        JSONObject o = describe(Frames.State.parse(state()));
        last = o;
        return o;
    }
}
