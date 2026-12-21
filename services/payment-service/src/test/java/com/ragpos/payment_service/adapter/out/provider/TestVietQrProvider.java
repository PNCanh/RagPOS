package com.ragpos.payment_service.adapter.out.provider;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.ragpos.payment_service.application.port.out.PaymentProviderPort;

/**
 * Test-only VietQR acquirer: builds an EMVCo-style payload (NAPAS 247 layout) and verifies webhooks signed with
 * HMAC-SHA256 over the raw body. Production bundles no provider; tests register this one to drive the QR flow.
 */
public class TestVietQrProvider implements PaymentProviderPort {

    public static final String NAME = "TEST_VIETQR";
    private static final String DEMO_BANK_BIN = "970422";
    private static final String DEMO_ACCOUNT = "RAGPOSDEMO";

    private final byte[] webhookSecret;
    private final Duration qrLifetime;

    public TestVietQrProvider(String webhookSecret, long qrExpiryMinutes) {
        this.webhookSecret = webhookSecret == null ? new byte[0] : webhookSecret.getBytes(StandardCharsets.UTF_8);
        this.qrLifetime = Duration.ofMinutes(qrExpiryMinutes);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public QrSession createQrSession(UUID paymentId, UUID orderId, BigDecimal amount, String currency) {
        String account = tlv("00", "A000000727")
                + tlv("01", tlv("00", DEMO_BANK_BIN) + tlv("01", DEMO_ACCOUNT))
                + tlv("02", "QRIBFTTA");
        String body = tlv("00", "01") + tlv("01", "12") + tlv("38", account) + tlv("52", "0000")
                + tlv("53", "VND".equals(currency) ? "704" : "000")
                + tlv("54", amount.stripTrailingZeros().toPlainString())
                + tlv("58", "VN")
                + tlv("62", tlv("08", orderId.toString().substring(0, 8).toUpperCase()))
                + "6304";
        return new QrSession("MQR-" + paymentId, body + crc16(body), Instant.now().plus(qrLifetime));
    }

    @Override
    public boolean verifySignature(String rawBody, String signature) {
        if (webhookSecret.length == 0 || rawBody == null || signature == null || signature.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(sign(rawBody).getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    /** Hex HMAC-SHA256 of the raw body; the value a provider puts in {@code X-Signature}. */
    public String sign(String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC unavailable", ex);
        }
    }

    private static String tlv(String tag, String value) {
        return tag + String.format("%02d", value.length()) + value;
    }

    /** CRC-16/CCITT-FALSE as required by EMVCo tag 63. */
    static String crc16(String input) {
        int crc = 0xFFFF;
        for (byte b : input.getBytes(StandardCharsets.UTF_8)) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return String.format("%04X", crc);
    }
}
