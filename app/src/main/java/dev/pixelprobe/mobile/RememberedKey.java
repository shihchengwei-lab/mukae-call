package dev.pixelprobe.mobile;

import android.content.Context;
import android.util.AtomicFile;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Keeps the opt-in credential on this device, encrypted with an app-owned key. */
final class RememberedKey {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "mukae.openai.credential.v1";
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private final File file;

    RememberedKey(Context context) {
        file = new File(context.getNoBackupFilesDir(), "openai-credential.v1");
    }

    boolean exists() { return file.length() > 0; }

    String load() throws GeneralSecurityException, IOException {
        if (!exists()) return "";
        String record = new String(new AtomicFile(file).readFully(), StandardCharsets.US_ASCII);
        String[] parts = record.split(":", -1);
        if (parts.length != 2) throw new IOException("Invalid credential record");
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(false),
                new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.US_ASCII);
    }

    void save(String key) throws GeneralSecurityException, IOException {
        if (!PickupForm.validKey(key)) throw new IllegalArgumentException("Invalid credential");
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(true));
        byte[] encrypted = cipher.doFinal(key.getBytes(StandardCharsets.US_ASCII));
        String record = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        write(record.getBytes(StandardCharsets.US_ASCII));
    }

    void forget() throws IOException { write(new byte[0]); }

    private void write(byte[] bytes) throws IOException {
        AtomicFile storage = new AtomicFile(file);
        FileOutputStream output = storage.startWrite();
        try {
            output.write(bytes);
            output.getFD().sync();
            storage.finishWrite(output);
        } catch (IOException | RuntimeException failure) {
            storage.failWrite(output);
            throw failure;
        }
        // Android's AtomicFile logs rename failures. Check the persisted bytes before reporting success.
        if (!java.util.Arrays.equals(bytes, storage.readFully())) throw new IOException("Credential write did not persist");
    }

    private SecretKey encryptionKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance(PROVIDER);
        keys.load(null);
        if (keys.getKey(ALIAS, null) instanceof SecretKey existing) return existing;
        if (!create) throw new GeneralSecurityException("Credential encryption key is unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
