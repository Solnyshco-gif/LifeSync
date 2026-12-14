package org.lifesync.client;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.HashSet;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Settings {
    private static final String ALIAS = "LifeSync.access.v1";
    final SharedPreferences prefs;
    private static final Object QUEUE_LOCK = new Object();

    Settings(Context c) { prefs = c.getSharedPreferences("lifesync", Context.MODE_PRIVATE); }
    String endpoint() { return prefs.getString("endpoint", ""); }
    boolean insecure() { return prefs.getBoolean("insecure", false); }
    String folder() { return prefs.getString("folder", ""); }
    boolean automatic() { return prefs.getBoolean("automatic", false); }
    Set<String> queue() { return new HashSet<>(prefs.getStringSet("queue", new HashSet<>())); }
    void add(Set<String> uris) {
        synchronized (QUEUE_LOCK) {
            Set<String> q = queue(); q.addAll(uris);
            prefs.edit().putStringSet("queue", q).apply();
        }
    }
    void remove(String uri) {
        synchronized (QUEUE_LOCK) {
            Set<String> q = queue(); q.remove(uri);
            prefs.edit().putStringSet("queue", q).apply();
        }
    }
    void status(String s) { prefs.edit().putString("status", s).apply(); }

    private static synchronized SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey existing = (SecretKey) ks.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return kg.generateKey();
    }

    String token() throws Exception {
        String data = prefs.getString("secret", "");
        if (data.isEmpty()) throw new IllegalStateException("Set the server access key first.");
        String[] parts = data.split(":", -1);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    void save(String address, String token, boolean http) throws Exception {
        String validated = Endpoint.validate(address, http);
        if (!token.isEmpty() && !token.matches("[A-Za-z0-9_-]{16,256}"))
            throw new IllegalArgumentException("Invalid access key.");
        if (token.isEmpty()) {
            if (!validated.equals(endpoint())) throw new IllegalArgumentException("Enter the access key for this server.");
            token();
        }
        SharedPreferences.Editor e = prefs.edit().putString("endpoint", validated).putBoolean("insecure", http);
        if (!token.isEmpty()) {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            String packed = Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":" +
                Base64.encodeToString(c.doFinal(token.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
            e.putString("secret", packed);
        }
        if (!e.commit()) throw new IllegalStateException("Could not save settings.");
    }
}
