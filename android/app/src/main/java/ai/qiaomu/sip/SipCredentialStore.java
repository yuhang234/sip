package ai.qiaomu.sip;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Hardware-backed Android Keystore AES-256-GCM credential vault for WebDAV and API secrets.
 * Ciphertext and IV are stored in private SharedPreferences; raw secrets never touch disk in plaintext.
 */
public final class SipCredentialStore {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "sip_android_master_aes_v1";
    private static final String PREFS_NAME = "sip_secure_vault_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    private SipCredentialStore() {}

    private static SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        KeyStore.Entry existing = ks.getEntry(KEY_ALIAS, null);
        if (existing instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) existing).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }

    public static void putSecret(Context context, String name, String secret) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (secret == null || secret.isEmpty()) {
            prefs.edit().remove(name + "_ct").remove(name + "_iv").apply();
            return;
        }
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey());
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
        prefs.edit()
                .putString(name + "_iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(name + "_ct", Base64.encodeToString(ct, Base64.NO_WRAP))
                .apply();
    }

    public static String getSecret(Context context, String name) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String ivB64 = prefs.getString(name + "_iv", null);
            String ctB64 = prefs.getString(name + "_ct", null);
            if (ivB64 == null || ctB64 == null) return "";
            byte[] iv = Base64.decode(ivB64, Base64.NO_WRAP);
            byte[] ct = Base64.decode(ctB64, Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    public static void saveWebDavConfig(Context context, String baseUrl, String remoteDir,
                                        String username, String password) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit()
                .putString("webdav_url", baseUrl == null ? "" : baseUrl.trim())
                .putString("webdav_dir", remoteDir == null || remoteDir.trim().isEmpty() ? "/SipBooks" : remoteDir.trim())
                .putString("webdav_user", username == null ? "" : username.trim())
                .apply();
        if (password != null && !password.isEmpty()) {
            putSecret(context, "webdav_pass", password);
        }
    }

    public static String getWebDavUrl(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("webdav_url", "");
    }

    public static String getWebDavDir(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("webdav_dir", "/SipBooks");
    }

    public static String getWebDavUser(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("webdav_user", "");
    }

    public static String getWebDavPassword(Context context) {
        return getSecret(context, "webdav_pass");
    }
}
