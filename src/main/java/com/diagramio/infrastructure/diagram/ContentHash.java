package com.diagramio.infrastructure.diagram;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Khóa nội dung của sơ đồ trong {@code diagram_contents} (B7, ADR-0009): SHA-256 của chuỗi JSON (UTF-8) mà app ghi vào
 * cột {@code data}. App tính khi ghi vì đã có sẵn chuỗi trong bộ nhớ; tính trong CSDL lúc snapshot phải đổi jsonb ra
 * text rồi mới băm (khoảng 15-20 ms mỗi MB, trên CSDL dùng chung thay vì trên app nhân bản được).
 *
 * <p>Cùng một chuỗi thì cùng một hash; hai chuỗi khác nhau của cùng một nội dung (thứ tự khóa, khoảng trắng) cho hai
 * hash khác nhau, khi đó nội dung chỉ bị lưu thừa một bản, không sai. Chuỗi được mã hóa UTF-8 từng khúc nhỏ để không
 * cấp phát thêm một mảng byte cỡ cả sơ đồ (tới 2 MB, là đối tượng humongous của G1).
 */
final class ContentHash {

    static final int BYTES = 32;
    private static final int CHUNK_CHARS = 8 * 1024;

    private ContentHash() {
    }

    static byte[] of(String json) {
        MessageDigest digest = sha256();
        // Ký tự UTF-16 hỏng (nửa cặp surrogate) được thay như String.getBytes, để hàm luôn trả về một hash
        CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        char[] chars = new char[CHUNK_CHARS];
        // Một ký tự UTF-16 thành tối đa 3 byte UTF-8 (cặp surrogate: 2 ký tự thành 4 byte), nên không bao giờ tràn
        ByteBuffer bytes = ByteBuffer.allocate(CHUNK_CHARS * 3);
        CharBuffer in = CharBuffer.wrap(chars).limit(0);
        int next = 0;
        int length = json.length();
        boolean end;
        do {
            // Phần còn lại của khúc trước (nửa đầu của một cặp surrogate) được dời lên đầu rồi nối thêm khúc mới
            in.compact();
            int take = Math.min(in.remaining(), length - next);
            json.getChars(next, next + take, chars, in.position());
            in.position(in.position() + take);
            next += take;
            in.flip();
            end = next == length;
            encoder.encode(in, bytes, end);
            update(digest, bytes);
        } while (!end);
        encoder.flush(bytes);
        update(digest, bytes);
        return digest.digest();
    }

    private static void update(MessageDigest digest, ByteBuffer bytes) {
        bytes.flip();
        digest.update(bytes);
        bytes.clear();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }
}
