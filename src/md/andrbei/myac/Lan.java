package md.andrbei.myac;

import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Calendar;
import java.util.TimeZone;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Прямая связь с кондиционером в домашней сети (протокол V3). */
final class Lan implements Link {
    /** Привязывает сокеты к Wi-Fi, чтобы они не ушли через мобильный интернет. */
    interface Binder {
        void bind(Socket s) throws IOException;
        void bind(DatagramSocket s) throws IOException;
    }

    private static final byte[] SIGN = "xhdiwjnchekd4d512chdjx5d8e4c394D2D7S".getBytes();
    private static final byte[] ENC = Frames.hex("6a92ef406bad2f0359baad994171ea6d");
    private static final byte[] DISCOVER = Frames.hex("5a5a01114800920000000000000000000000000000000000000000000000000000000000000000"
            + "007f75bd6b3e4f8b762e849c6e578d6590036e9d4342a50f1f569eb8ec918e92e5");

    private final String host;
    private final int port;
    private final long id;
    private Socket socket;
    private byte[] key;
    private int count;

    Lan(String host, int port, long id) {
        this.host = host;
        this.port = port;
        this.id = id;
    }

    static byte[] aes(int mode, byte[] key, boolean cbc, String pad, byte[] d) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance((cbc ? "AES/CBC/" : "AES/ECB/") + pad);
        SecretKeySpec k = new SecretKeySpec(key, "AES");
        if (cbc) c.init(mode, k, new IvParameterSpec(new byte[16]));
        else c.init(mode, k);
        return c.doFinal(d);
    }

    static byte[] hash(String name, byte[]... parts) throws GeneralSecurityException {
        MessageDigest m = MessageDigest.getInstance(name);
        for (byte[] p : parts) m.update(p);
        return m.digest();
    }

    /** Ищет кондиционер по номеру: адрес в сети мог поменяться. */
    static String find(long id, Binder binder, String target, int port, int waitMs) {
        try (DatagramSocket s = new DatagramSocket()) {
            binder.bind(s);
            s.setBroadcast(true);
            s.setSoTimeout(400);
            long end = System.currentTimeMillis() + waitMs;
            long next = 0;
            byte[] buf = new byte[1024];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= next) {
                    s.send(new DatagramPacket(DISCOVER, DISCOVER.length, InetAddress.getByName(target), port));
                    next = System.currentTimeMillis() + 800;
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (IOException e) {
                    continue;
                }
                byte[] d = Arrays.copyOf(p.getData(), p.getLength());
                int off = d.length > 40 && (d[0] & 0xFF) == 0x83 && d[1] == 0x70 ? 8 : 0;
                if (d.length < off + 40 || d[off] != 0x5A) continue;
                long got = 0;
                for (int i = 5; i >= 0; i--) got = got << 8 | d[off + 20 + i] & 0xFF;
                if (got == id) return p.getAddress().getHostAddress();
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    void open(byte[] token, byte[] cloudKey, Binder binder) throws IOException {
        close();
        try {
            Socket s = new Socket();
            socket = s;
            binder.bind(s);
            s.connect(new InetSocketAddress(host, port), 2500);
            s.setTcpNoDelay(true);
            s.setSoTimeout(3500);
            s.getOutputStream().write(Frames.join(new byte[] {(byte) 0x83, 0x70, 0, (byte) token.length, 0x20, 0, 0, 0}, token));
            byte[] r = packet();
            if ((r[5] & 0x0F) != 1 || r.length != 72) throw new KeyRejected();
            byte[] plain = aes(Cipher.DECRYPT_MODE, cloudKey, true, "NoPadding", Arrays.copyOfRange(r, 8, 40));
            if (!Arrays.equals(hash("SHA-256", plain), Arrays.copyOfRange(r, 40, 72))) throw new KeyRejected();
            key = new byte[32];
            for (int i = 0; i < 32; i++) key[i] = (byte) (plain[i] ^ cloudKey[i]);
            count = 1;
            Thread.sleep(900);
        } catch (GeneralSecurityException e) {
            close();
            throw new IOException(e);
        } catch (InterruptedException e) {
            close();
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    static final class KeyRejected extends IOException {
        KeyRejected() {
            super("ключ не подошёл");
        }
    }

    boolean isOpen() {
        return socket != null && !socket.isClosed();
    }

    @Override
    public void close() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // уже закрыт
            }
        }
        socket = null;
    }

    private byte[] exact(int n) throws IOException {
        byte[] b = new byte[n];
        InputStream in = socket.getInputStream();
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) throw new IOException("связь закрыта");
            got += r;
        }
        return b;
    }

    private byte[] packet() throws IOException {
        byte[] h = exact(6);
        if ((h[0] & 0xFF) != 0x83 || h[1] != 0x70 || h[4] != 0x20) throw new IOException("непонятный ответ");
        return Frames.join(h, exact(((h[2] & 0xFF) << 8 | h[3] & 0xFF) + 2));
    }

    private void write(byte[] frame) throws IOException, GeneralSecurityException {
        byte[] body = aes(Cipher.ENCRYPT_MODE, ENC, false, "PKCS5Padding", frame);
        byte[] h = new byte[40];
        int len = 40 + body.length + 16;
        h[0] = h[1] = 0x5A;
        h[2] = 1;
        h[3] = 0x11;
        h[4] = (byte) len;
        h[5] = (byte) (len >> 8);
        h[6] = 0x20;
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        h[13] = (byte) c.get(Calendar.SECOND);
        h[14] = (byte) c.get(Calendar.MINUTE);
        h[15] = (byte) c.get(Calendar.HOUR_OF_DAY);
        h[16] = (byte) c.get(Calendar.DAY_OF_MONTH);
        h[17] = (byte) (c.get(Calendar.MONTH) + 1);
        h[18] = (byte) (c.get(Calendar.YEAR) % 100);
        h[19] = (byte) (c.get(Calendar.YEAR) / 100);
        for (int i = 0; i < 8; i++) h[20 + i] = (byte) (id >> 8 * i);
        byte[] in = Frames.join(h, body);
        in = Frames.join(in, hash("MD5", in, SIGN));
        int pad = (16 - (in.length + 2) % 16) % 16;
        int size = in.length + pad + 32;
        byte[] head = {(byte) 0x83, 0x70, (byte) (size >> 8), (byte) size, 0x20, (byte) (pad << 4 | 6)};
        byte[] p = Frames.join(new byte[] {(byte) (count >> 8), (byte) count}, in, new byte[pad]);
        count = count + 1 & 0xFFF;
        socket.getOutputStream().write(Frames.join(head, aes(Cipher.ENCRYPT_MODE, key, true, "NoPadding", p), hash("SHA-256", head, p)));
    }

    private byte[] read() throws IOException, GeneralSecurityException {
        byte[] r = packet();
        if ((r[5] & 0x0F) != 3 || r.length < 6 + 16 + 32) return null;
        byte[] head = Arrays.copyOf(r, 6);
        byte[] p = aes(Cipher.DECRYPT_MODE, key, true, "NoPadding", Arrays.copyOfRange(r, 6, r.length - 32));
        if (!Arrays.equals(hash("SHA-256", head, p), Arrays.copyOfRange(r, r.length - 32, r.length))) return null;
        byte[] in = Arrays.copyOfRange(p, 2, p.length - ((r[5] & 0xFF) >> 4));
        if (in.length < 72 || in[0] != 0x5A || in[1] != 0x5A) return null;
        int len = in[4] & 0xFF | (in[5] & 0xFF) << 8;
        if (len > in.length || len < 72) return null;
        if (!Arrays.equals(hash("MD5", Arrays.copyOf(in, len - 16), SIGN), Arrays.copyOfRange(in, len - 16, len))) return null;
        return aes(Cipher.DECRYPT_MODE, ENC, false, "PKCS5Padding", Arrays.copyOfRange(in, 40, len - 16));
    }

    @Override
    public byte[] ask(byte[] frame, int group) throws IOException {
        try {
            write(frame);
            long end = System.currentTimeMillis() + 3500;
            while (System.currentTimeMillis() < end) {
                byte[] b = Frames.body(read());
                if (group < 0 ? Frames.isState(b) : Frames.isGroup(b, group)) return b;
            }
        } catch (GeneralSecurityException e) {
            close();
            throw new IOException(e);
        } catch (IOException e) {
            close();
            throw e;
        }
        return null;
    }
}
