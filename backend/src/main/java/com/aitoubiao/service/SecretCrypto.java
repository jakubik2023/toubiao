package com.aitoubiao.service;

import com.aitoubiao.config.AppProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

@Component
public class SecretCrypto {
    public static final String PREFIX = "enc:v1:";
    private final AppProperties props;
    private byte[] key;
    private final SecureRandom random = new SecureRandom();

    public SecretCrypto(AppProperties props) { this.props = props; }

    @PostConstruct
    public void init() throws Exception {
        String raw = props.getEncryptionKey();
        if (raw == null || raw.isBlank()) {
            Path dir = Path.of(props.getDataDir());
            Files.createDirectories(dir);
            Path file = dir.resolve("encryption.key");
            if (Files.exists(file)) {
                raw = Files.readString(file).trim();
            } else {
                byte[] bytes = new byte[32];
                random.nextBytes(bytes);
                raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                Files.writeString(file, raw);
            }
        }
        key = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
    }

    public String encrypt(String plain) {
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[nonce.length + ct.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(ct, 0, out, nonce.length, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("设置项加密失败", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) return stored;
        try {
            byte[] data = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            byte[] nonce = new byte[12];
            System.arraycopy(data, 0, nonce, 0, 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("设置项解密失败", e);
        }
    }

    public boolean isEncrypted(String value) { return value != null && value.startsWith(PREFIX); }
}
