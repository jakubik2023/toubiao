package com.aitoubiao.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 登录图形验证码：生成 4 位字符图片，验证码一次性有效，默认 5 分钟过期。
 */
@Service
public class CaptchaService {
    private static final String KEY_PREFIX = "aitoubiao:captcha:";
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final String CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 4;
    private static final int WIDTH = 128;
    private static final int HEIGHT = 44;

    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public CaptchaService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 生成新的验证码，返回 captcha_id、data URL 图片和有效期秒数。 */
    public Map<String, Object> create() {
        String id = UUID.randomUUID().toString().replace("-", "");
        String code = randomCode();
        redis.opsForValue().set(KEY_PREFIX + id, code, TTL);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("captcha_id", id);
        out.put("image", "data:image/png;base64," + render(code));
        out.put("expires_in", TTL.toSeconds());
        return out;
    }

    /** 校验并消费验证码；单个验证码只能使用一次，校验不区分大小写。 */
    public boolean verify(String captchaId, String captchaCode) {
        if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) return false;
        String key = KEY_PREFIX + captchaId.trim();
        String expected = redis.opsForValue().get(key);
        if (expected == null) return false;
        redis.delete(key);
        return expected.equalsIgnoreCase(captchaCode.trim());
    }

    private String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) sb.append(CHARS.charAt(random.nextInt(CHARS.length())));
        return sb.toString();
    }

    private String render(String code) {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(0xF5, 0xF8, 0xFF));
            g.fillRect(0, 0, WIDTH, HEIGHT);

            // 干扰线条
            g.setStroke(new BasicStroke(1.2f));
            for (int i = 0; i < 5; i++) {
                g.setColor(new Color(150 + random.nextInt(80), 170 + random.nextInt(70), 200 + random.nextInt(50), 150));
                g.drawLine(random.nextInt(WIDTH), random.nextInt(HEIGHT), random.nextInt(WIDTH), random.nextInt(HEIGHT));
            }
            // 干扰噪点
            for (int i = 0; i < 70; i++) {
                g.setColor(new Color(120 + random.nextInt(100), 130 + random.nextInt(100), 160 + random.nextInt(90), 170));
                int x = random.nextInt(WIDTH), y = random.nextInt(HEIGHT);
                g.fillOval(x, y, 1 + random.nextInt(2), 1 + random.nextInt(2));
            }

            Font font = new Font("SansSerif", Font.BOLD, 27);
            g.setFont(font);
            int step = 27;
            int startX = 13;
            for (int i = 0; i < code.length(); i++) {
                AffineTransform old = g.getTransform();
                double angle = (random.nextDouble() - 0.5) * 0.42;
                int x = startX + i * step;
                int y = 32 + random.nextInt(5) - 2;
                g.rotate(angle, x + 10, y - 10);
                g.setColor(new Color(20 + random.nextInt(60), 55 + random.nextInt(70), 130 + random.nextInt(90)));
                g.drawString(String.valueOf(code.charAt(i)), x, y);
                g.setTransform(old);
            }
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new IllegalStateException("生成验证码图片失败", e);
        }
    }
}
