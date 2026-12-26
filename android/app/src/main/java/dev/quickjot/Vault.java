package dev.quickjot;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import static java.nio.charset.StandardCharsets.UTF_8;

final class Vault {
    private static final String ALIAS = "dev.quickjot.notion";
    static final String PORTAL = "https://app.notion.com/developers/connections";
    final SharedPreferences prefs;

    Vault(Context context) {
        prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE);
    }

    boolean connected() {
        return prefs.contains("secret");
    }

    String source() { return prefs.getString("source", ""); }

    String url() {
        return connected() ? "https://www.notion.so/" + prefs.getString("database", "").replace("-", "") : "";
    }

    private SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }

    void save(Notion.Inbox inbox, String token) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(inbox.source().getBytes(UTF_8));
        String secret = Base64.encodeToString(cipher.doFinal(token.getBytes(UTF_8)), Base64.NO_WRAP);
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        if (!prefs.edit().putString("secret", secret).putString("iv", iv).putString("source", inbox.source())
                .putString("database", inbox.database()).remove("error").remove("paused").commit())
            throw new IOException("Local credential storage failed");
        Recent.forget();
    }

    Notion client() throws GeneralSecurityException, IOException {
        byte[] iv = Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP);
        byte[] secret = Base64.decode(prefs.getString("secret", ""), Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        cipher.updateAAD(prefs.getString("source", "").getBytes(UTF_8));
        return new Notion(new String(cipher.doFinal(secret), UTF_8));
    }

    void disconnect() {
        prefs.edit().remove("secret").remove("iv").remove("error").remove("paused").apply();
        Recent.forget();
    }
}
