package md.andrbei.myac;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONException;
import org.json.JSONObject;

/** Настройки. Пароль и ключи лежат зашифрованными, ключ шифрования не покидает телефон. */
final class Store {
    private static final String ALIAS = "myac";
    private final SharedPreferences prefs;

    Store(Context c) {
        prefs = c.getSharedPreferences("myac", Context.MODE_PRIVATE);
    }

    private static SecretKey key() throws GeneralSecurityException, java.io.IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    void saveSecret(JSONObject o) throws java.io.IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] d = Frames.join(c.getIV(), c.doFinal(o.toString().getBytes(StandardCharsets.UTF_8)));
            prefs.edit().putString("secret", Base64.encodeToString(d, Base64.NO_WRAP)).apply();
        } catch (GeneralSecurityException e) {
            throw new java.io.IOException("не удалось сохранить вход", e);
        }
    }

    JSONObject secret() {
        String s = prefs.getString("secret", null);
        if (s == null) return null;
        try {
            byte[] d = Base64.decode(s, Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, d, 0, 12));
            return new JSONObject(new String(c.doFinal(Arrays.copyOfRange(d, 12, d.length)), StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | java.io.IOException | JSONException | IllegalArgumentException e) {
            return null;
        }
    }

    String get(String k, String def) {
        return prefs.getString(k, def);
    }

    void put(String k, String v) {
        prefs.edit().putString(k, v).apply();
    }

    void clear() {
        prefs.edit().clear().apply();
    }
}
