package com.aireview.review.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretMaskerTest {

    @Test
    @DisplayName("硬编码口令/密钥被脱敏并计数")
    void maskSecrets() {
        String code = """
                String password = "Root@123456";
                private String apiKey = "sk-abcdefghijklmn";
                String token: "abc123456789";
                """;
        SecretMasker.MaskResult result = SecretMasker.mask(code);

        assertTrue(result.maskedCount() >= 3, "应至少脱敏 3 处，实际=" + result.maskedCount());
        assertFalse(result.text().contains("Root@123456"));
        assertFalse(result.text().contains("sk-abcdefghijklmn"));
        assertTrue(result.text().contains("***"));
        assertTrue(result.text().contains("password"), "变量名应保留，便于模型理解上下文");
    }

    @Test
    @DisplayName("手机号与身份证脱敏")
    void maskPii() {
        String text = "user phone 13812345678, id 110101199001011234 end";
        SecretMasker.MaskResult result = SecretMasker.mask(text);

        assertEquals(2, result.maskedCount());
        assertFalse(result.text().contains("13812345678"));
        assertFalse(result.text().contains("110101199001011234"));
    }

    @Test
    @DisplayName("私钥整块脱敏，URL 中的口令脱敏")
    void maskPrivateKeyAndUrl() {
        String text = """
                -----BEGIN RSA PRIVATE KEY-----
                MIIEowIBAAKCAQEA1234567890
                -----END RSA PRIVATE KEY-----
                jdbc:mysql://root:pa55word@127.0.0.1:3306/db
                """;
        SecretMasker.MaskResult result = SecretMasker.mask(text);

        assertFalse(result.text().contains("MIIEowIBAAKCAQEA1234567890"));
        assertFalse(result.text().contains("pa55word"));
        assertTrue(result.maskedCount() >= 2);
    }

    @Test
    @DisplayName("普通代码不被误伤")
    void noFalsePositive() {
        String code = "int count = 10;\nString name = \"zhang san\";\nif (count == 10) { return; }";
        SecretMasker.MaskResult result = SecretMasker.mask(code);

        assertEquals(0, result.maskedCount());
        assertEquals(code, result.text());
    }
}
