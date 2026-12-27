package com.zyro.downloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

/** AES-GCM encrypted storage for the optional backend bearer token. */
public final class BackendKeyStore {
    private static final String PREFS = "zyro_backend_secret";
    private static final String VALUE = "key_v1";
    private static final String ALIAS = "com.zyro.downloader.backend.key.v1";
    private BackendKeyStore() {}

    public static synchronized void write(Context context, String value) {
        try {
            String plain = value == null ? "" : value.trim();
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (plain.isEmpty()) { prefs.edit().remove(VALUE).apply(); return; }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[1 + iv.length + encrypted.length];
            all[0] = (byte) iv.length;
            System.arraycopy(iv, 0, all, 1, iv.length);
            System.arraycopy(encrypted, 0, all, 1 + iv.length, encrypted.length);
            prefs.edit().putString(VALUE, Base64.encodeToString(all, Base64.NO_WRAP)).apply();
        } catch (Exception error) {
            throw new IllegalStateException("Could not encrypt backend API key.", error);
        }
    }

    public static synchronized String read(Context context) {
        try {
            String encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(VALUE, "");
            if (encoded == null || encoded.isEmpty()) return "";
            byte[] all = Base64.decode(encoded, Base64.NO_WRAP);
            int length = all[0] & 0xff;
            if (length < 12 || all.length <= length + 1) return "";
            byte[] iv = new byte[length], encrypted = new byte[all.length - length - 1];
            System.arraycopy(all, 1, iv, 0, length);
            System.arraycopy(all, length + 1, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception error) {
            return "";
        }
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build());
            return generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }
}
