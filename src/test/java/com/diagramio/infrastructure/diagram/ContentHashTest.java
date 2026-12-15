package com.diagramio.infrastructure.diagram;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Mã hóa từng khúc phải cho đúng SHA-256 của cả chuỗi UTF-8, kể cả ký tự nhiều byte nằm vắt qua ranh giới khúc. */
class ContentHashTest {

    @Test
    void emptyAndAsciiMatchTheDigestOfTheUtf8Bytes() {
        assertSameAsGetBytes("");
        assertSameAsGetBytes("{\"nodes\": [], \"edges\": []}");
    }

    @ParameterizedTest
    @ValueSource(ints = {8190, 8191, 8192, 8193, 16383, 16384})
    void multiByteCharactersAcrossChunkBoundariesMatch(int prefix) {
        // Tiếng Việt (2-3 byte) và emoji (cặp surrogate, 4 byte) bắt đầu ngay quanh ranh giới 8192 ký tự
        String text = "a".repeat(prefix) + "😀Khách hàng 😀" + "ệ".repeat(9000) + "😀";
        assertSameAsGetBytes(text);
    }

    @Test
    void largeDiagramMatches() {
        StringBuilder json = new StringBuilder("{\"nodes\": [");
        for (int i = 0; i < 40_000; i++) {
            json.append(i == 0 ? "" : ",").append("{\"id\": \"n").append(i).append("\", \"label\": \"Đơn hàng ")
                    .append(i).append(" 📦\"}");
        }
        assertSameAsGetBytes(json.append("], \"edges\": []}").toString());
    }

    @Test
    void loneSurrogatesAreReplacedLikeGetBytes() {
        assertSameAsGetBytes("x\uD83Dy");
        assertSameAsGetBytes("a".repeat(8191) + "\uD83D");
        assertSameAsGetBytes("\uDE00 tail");
    }

    @Test
    void differentContentGivesADifferentHash() {
        assertThat(ContentHash.of("{\"nodes\": [1], \"edges\": []}"))
                .hasSize(ContentHash.BYTES)
                .isNotEqualTo(ContentHash.of("{\"nodes\": [2], \"edges\": []}"));
    }

    private static void assertSameAsGetBytes(String text) {
        assertThat(ContentHash.of(text)).isEqualTo(sha256(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
