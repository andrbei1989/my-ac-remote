package md.andrbei.myac;

import java.io.ByteArrayOutputStream;
import java.util.Random;

/** Команды и ответы кондиционера (кадры AA). Без зависимостей от Android. */
final class Frames {
    static final int QUERY = 3, CONTROL = 2;
    private static final Random RND = new Random();

    private Frames() {}

    static int crc8(byte[] d, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc ^= d[i] & 0xFF;
            for (int k = 0; k < 8; k++) crc = (crc & 1) != 0 ? (crc >> 1) ^ 0x8C : crc >> 1;
        }
        return crc;
    }

    static byte[] frame(int type, int... body) {
        byte[] p = new byte[body.length + 2];
        for (int i = 0; i < body.length; i++) p[i] = (byte) body[i];
        p[body.length] = (byte) RND.nextInt(256);
        p[body.length + 1] = (byte) crc8(p, body.length + 1);
        byte[] f = new byte[10 + p.length + 1];
        f[0] = (byte) 0xAA;
        f[1] = (byte) (10 + p.length);
        f[2] = (byte) 0xAC;
        f[9] = (byte) type;
        System.arraycopy(p, 0, f, 10, p.length);
        int sum = 0;
        for (int i = 1; i < f.length - 1; i++) sum += f[i];
        f[f.length - 1] = (byte) -sum;
        return f;
    }

    static byte[] stateQuery() {
        return frame(QUERY, 0x41, 0x81, 0, 0xFF, 3, 0xFF, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 3);
    }

    static byte[] groupQuery(int g) {
        return frame(QUERY, 0x41, 0x21, 1, 0x40 | g, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** Тело ответа после проверки контрольной суммы или null. */
    static byte[] body(byte[] f) {
        if (f == null || f.length < 13 || (f[0] & 0xFF) != 0xAA || (f[2] & 0xFF) != 0xAC) return null;
        int len = (f[1] & 0xFF) + 1;
        if (len > f.length || len < 13) return null;
        int sum = 0;
        for (int i = 1; i < len; i++) sum += f[i];
        if ((sum & 0xFF) != 0) return null;
        byte[] b = new byte[len - 11];
        System.arraycopy(f, 10, b, 0, b.length);
        return b;
    }

    static boolean isState(byte[] b) {
        return b != null && (b[0] & 0xFF) == 0xC0 && b.length >= 17;
    }

    static boolean isGroup(byte[] b, int g) {
        return b != null && (b[0] & 0xFF) == 0xC1 && b.length >= 18 && (b[3] & 0x0F) == g;
    }

    /** Состояние кондиционера, которым можно управлять. */
    static final class State {
        boolean power, turbo, eco, sleep, freeze, fahrenheit, followMe, purifier, filter, beep = true;
        int mode, fan, swing, humidity = 40, error;
        double set;
        Double room, outdoor;

        static State parse(byte[] b) {
            State s = new State();
            s.power = (b[1] & 1) != 0;
            s.mode = (b[2] >> 5) & 7;
            s.set = (b[2] & 0x0F) + 16;
            s.fan = b[3] & 0x7F;
            s.swing = b[7] & 0x0F;
            s.turbo = (b[8] & 0x20) != 0 || (b[10] & 2) != 0;
            s.followMe = (b[8] & 0x80) != 0;
            s.eco = (b[9] & 0x10) != 0;
            s.purifier = (b[9] & 0x20) != 0;
            s.sleep = (b[10] & 1) != 0;
            s.fahrenheit = (b[10] & 4) != 0;
            s.room = temp(b[11], b[15] & 0x0F, s.fahrenheit);
            s.outdoor = temp(b[12], (b[15] >> 4) & 0x0F, s.fahrenheit);
            int alt = b[13] & 0x1F;
            if (alt != 0) s.set = alt + 12;
            if ((b[2] & 0x10) != 0) s.set += 0.5;
            s.filter = (b[13] & 0x20) != 0;
            s.error = b[16] & 0xFF;
            // Последние два байта тела - номер сообщения и CRC
            if (b.length - 1 > 19) s.humidity = b[19] & 0x7F;
            if (b.length - 1 > 21) s.freeze = (b[21] & 0x80) != 0;
            return s;
        }

        private static Double temp(byte raw, int tenths, boolean fahrenheit) {
            int r = raw & 0xFF;
            if (r == 0xFF) return null;
            double t = (r - 50) / 2.0;
            if (!fahrenheit && tenths > 0) return Math.round(((int) t + (t >= 0 ? tenths : -tenths) / 10.0) * 10) / 10.0;
            if (tenths >= 5) return (int) t + (t >= 0 ? 0.5 : -0.5);
            return t;
        }

        byte[] command() {
            int whole = (int) set;
            boolean half = set - whole > 0;
            int t = whole >= 17 && whole <= 30 ? (whole - 16) & 0x0F : 0;
            int alt = whole >= 17 && whole <= 30 ? 0 : (whole - 12) & 0x1F;
            return frame(CONTROL, 0x40, 2 | (beep ? 0x40 : 0) | (power ? 1 : 0),
                    t | (half ? 0x10 : 0) | (mode & 7) << 5, fan, 0x7F, 0x7F, 0, 0x30 | swing,
                    (followMe ? 0x80 : 0) | (turbo ? 0x20 : 0), (eco ? 0x80 : 0) | (purifier ? 0x20 : 0),
                    (sleep ? 1 : 0) | (turbo ? 2 : 0) | (fahrenheit ? 4 : 0),
                    0, 0, 0, 0, 0, 0, 0, alt, humidity & 0x7F, 0, freeze ? 0x80 : 0, 0, 0);
        }
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xFF));
        return s.toString();
    }

    static byte[] join(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
}
