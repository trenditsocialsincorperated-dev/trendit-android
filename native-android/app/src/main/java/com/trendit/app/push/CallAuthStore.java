package com.trendit.app.push;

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
import com.google.firebase.auth.FirebaseAuth;
import com.google.android.gms.tasks.Tasks;

/** Stores the Firebase refresh token encrypted with a non-exportable Android Keystore key. */
public final class CallAuthStore {
    private static final String PREFS = "trendit_native_call_auth";
    private static final String PREF_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_ALIAS = "trendit_native_call_refresh_v1";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private CallAuthStore() {}

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    public static void save(Context context, String refreshToken) throws Exception {
        if (refreshToken == null || refreshToken.trim().isEmpty()) {
            throw new IllegalArgumentException("A Firebase refresh token is required.");
        }

        byte[] plaintext = refreshToken.getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(plaintext);
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);

            SharedPreferences preferences = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            preferences.edit()
                    .putString(PREF_REFRESH_TOKEN, Base64.encodeToString(combined, Base64.NO_WRAP))
                    .apply();
            java.util.Arrays.fill(combined, (byte) 0);
        } finally {
            java.util.Arrays.fill(plaintext, (byte) 0);
        }
    }

    public static String read(Context context) throws Exception {
        SharedPreferences preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String encoded = preferences.getString(PREF_REFRESH_TOKEN, null);
        if (encoded == null || encoded.isEmpty()) return null;

        byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
        if (combined.length <= IV_BYTES) {
            throw new IllegalStateException("Stored call authentication data is invalid.");
        }

        byte[] iv = java.util.Arrays.copyOfRange(combined, 0, IV_BYTES);
        byte[] encrypted = java.util.Arrays.copyOfRange(combined, IV_BYTES, combined.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(TAG_BITS, iv));
            byte[] plaintext = cipher.doFinal(encrypted);
            try {
                return new String(plaintext, StandardCharsets.UTF_8);
            } finally {
                java.util.Arrays.fill(plaintext, (byte) 0);
            }
        } finally {
            java.util.Arrays.fill(combined, (byte) 0);
            java.util.Arrays.fill(iv, (byte) 0);
            java.util.Arrays.fill(encrypted, (byte) 0);
        }
    }

    public static CallBackendClient.Session getSession(Context context) throws Exception {
        com.google.firebase.auth.FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) throw new IllegalStateException("Sign in to Trendit before using calls.");
        String idToken = Tasks.await(user.getIdToken(false)).getToken();
        if (idToken == null || idToken.isEmpty()) throw new IllegalStateException("Could not obtain a Firebase session.");
        return new CallBackendClient.Session(idToken, user.getUid(), "");
    }

    public static void clear(Context context) {
        context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(PREF_REFRESH_TOKEN)
                .apply();
    }
}
