package com.cocos.game;

import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One remembered account per origin/installation. Android backup never copies the session. */
final class Rm64OnlineAccount {
    private static final String ALIAS = "rm64.online-account.v1";
    private static final int IV_BYTES = 12;
    private final AtomicFile file;
    private final byte[] owner;
    final String scope;

    Rm64OnlineAccount(File noBackup, String origin, String installationId) {
        scope = origin + "\n" + installationId;
        owner = scope.getBytes(StandardCharsets.UTF_8);
        // Keep the shipped production account at its existing path. Other origins never
        // read, clear or overwrite that record, including the old explicit dev fixture.
        String name = "https://www.tim321346659.cn".equals(origin)
                ? "rm64-online-account-v1" : "rm64-online-account-v1-" + scopeHash(owner);
        file = new AtomicFile(new File(noBackup, name));
    }

    private static String scopeHash(byte[] owner) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(owner);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    JSONObject read() throws IOException, GeneralSecurityException, JSONException {
        byte[] encoded;
        try { encoded = file.readFully(); }
        catch (FileNotFoundException e) {
            if (!file.getBaseFile().exists()) return null;
            throw e;
        }
        if (encoded.length <= IV_BYTES || encoded.length > 32768) throw new IOException("account record size");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, encoded, 0, IV_BYTES));
        cipher.updateAAD(owner);
        return new JSONObject(new String(cipher.doFinal(encoded, IV_BYTES, encoded.length - IV_BYTES),
                StandardCharsets.UTF_8));
    }

    void write(JSONObject record) throws IOException, GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD(owner);
        byte[] iv = cipher.getIV();
        if (iv.length != IV_BYTES) throw new GeneralSecurityException("account IV size");
        byte[] data = cipher.doFinal(record.toString().getBytes(StandardCharsets.UTF_8));
        byte[] encoded = Arrays.copyOf(iv, iv.length + data.length);
        System.arraycopy(data, 0, encoded, iv.length, data.length);
        FileOutputStream output = file.startWrite();
        try {
            output.write(encoded);
            file.finishWrite(output);
        } catch (IOException e) {
            file.failWrite(output);
            throw e;
        }
    }

    void clear() throws IOException {
        file.delete();
        if (file.getBaseFile().exists()) throw new IOException("account delete");
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        if (Build.VERSION.SDK_INT < 23) throw new GeneralSecurityException("account storage needs API 23");
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new GeneralSecurityException("account key missing");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
