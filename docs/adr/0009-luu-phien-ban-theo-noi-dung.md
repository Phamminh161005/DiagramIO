# ADR-0009: Lưu nội dung phiên bản một lần cho mỗi sơ đồ, khóa bằng SHA-256 (B7)

- Trạng thái: Đã triển khai và đo trên Kaggle. WH giảm 15% dung lượng, dưới mục tiêu giảm 50% của QA-ST1. W3 có p95 lưu phiên bản tăng 28%: nguyên nhân là CSDL phải băm các sơ đồ ghi trước B7 ở mỗi lần snapshot, đã sửa bằng migration V8 (mục 7), số đo lại ở lượt đo cuối. [Kết quả B7](../pha-2/ket-qua.md#11-b7-lưu-phiên-bản-theo-nội-dung)
- Mốc: B7 trong [kế hoạch pha 2](../ke-hoach-pha-2.md)
- Phạm vi: thay đổi cách lưu, không đổi API; hai điểm khác kế hoạch (phạm vi khử trùng lặp, nén LZ4) ghi ở mục Quyết định
- Liên quan: [ADR-0002](0002-toi-uu-truy-cap-du-lieu.md) (chép `data` ngay trong CSDL), [ADR-0003](0003-cache-hai-tang-etag.md) (cache phiên bản), [ADR-0006](0006-mo-rong-ngang-san-sang.md) (khởi động lại cuốn chiếu), [ADR-0001](0001-phuong-phap-do.md) (phương pháp đo)

## Bối cảnh

- **Mỗi phiên bản là một bản sao đầy đủ của `data`** (tới 2 MB) trong `diagram_versions.data`. PostgreSQL nén giá trị lớn trong TOAST bằng pglz: bộ dữ liệu đo ở scale 1 có 148.345 phiên bản, 1.841 MB JSON, chiếm 605 MB.
- **Có những bản sao trùng hệt một bản đã có**:
  - Khôi phục: server lưu trạng thái hiện tại thành một phiên bản sao lưu trước khi khôi phục. Người dùng thường vừa lưu phiên bản rồi mới quay lại một bản cũ, nên bản sao lưu trùng hệt bản vừa lưu.
  - Lưu phiên bản khi chưa sửa gì (bấm lưu hai lần, hay lưu ngay sau khi khôi phục).
- **Phần còn lại là các phiên bản khác nhau một chút**: mỗi lần sửa thường chỉ đổi vài phần trăm số node. Khử trùng lặp theo nguyên nội dung không gộp được chúng; chỉ cách lưu theo từng phần tử hay theo phần thay đổi (delta) mới gộp được.
- Bài toán xuất phát từ đánh giá hiện trạng (dung lượng tăng theo số phiên bản nhân kích thước sơ đồ) và từ đặc tả (phiên bản bất biến, khôi phục an toàn).

## Quyết định

### 1. Bảng nội dung, khóa `(diagram_id, hash)`

Migration V7:

```sql
CREATE TABLE diagram_contents (
    diagram_id UUID NOT NULL REFERENCES diagrams(id) ON DELETE CASCADE,
    hash BYTEA NOT NULL CHECK (octet_length(hash) = 32),
    data JSONB NOT NULL,
    PRIMARY KEY (diagram_id, hash)
);
ALTER TABLE diagrams ADD COLUMN content_hash BYTEA;          -- SHA-256 của nội dung hiện tại, NULL: ghi trước B7
-- diagram_versions: thêm content_hash NOT NULL, bỏ data, khóa ngoại (diagram_id, content_hash) -> diagram_contents
```

- Mỗi nội dung khác nhau của một sơ đồ là một dòng; phiên bản chỉ còn các cột nhỏ và hash (khoảng 100 byte một dòng).
- Khóa ngoại từ phiên bản tới nội dung là `NO ACTION` (kiểm tra ở cuối câu lệnh), nên xóa sơ đồ cascade sang cả hai bảng theo thứ tự nào cũng được.
- Model `DiagramVersion` của domain và API không đổi.

### 2. Hash do app tính khi ghi sơ đồ

- Mọi lần ghi `diagrams.data` đặt luôn `diagrams.content_hash`: tạo và sửa sơ đồ dùng SHA-256 của đúng chuỗi JSON app gửi xuống (`ContentHash.of`, mã hóa UTF-8 từng khúc nên không cấp phát thêm một mảng byte cỡ cả chuỗi; khoảng 1,7 ms cho 1 MB trên máy dev); khôi phục chép hash của nội dung cùng với nội dung.
- Snapshot chỉ đọc cột này. Tính hash trong CSDL lúc snapshot (`sha256(convert_to(data::text, 'UTF8'))`) phải giải nén, dựng lại text từ `jsonb` (khoảng 13 ms mỗi MB) rồi băm (2-3 ms mỗi MB), đúng lúc đang giữ khóa dòng của sơ đồ. Bản V7 còn dùng cách đó cho dữ liệu ghi trước B7 (`content_hash` NULL); từ V8 cột là `NOT NULL` và snapshot không bao giờ băm trong CSDL (mục 7).
- Hai cách tính có thể cho hai hash khác nhau với cùng một nội dung (chuỗi của app so với dạng chuẩn hóa của `jsonb`): khi đó lưu thừa một bản, không sai. Ngược lại, cùng một hash luôn là cùng một nội dung (SHA-256 không có va chạm biết trước).

### 3. Snapshot vẫn là một câu lệnh, `data` vẫn không đi qua app

```sql
WITH d AS (
    SELECT id, data, COALESCE(content_hash, sha256(convert_to(data::text, 'UTF8'))) AS hash
    FROM diagrams WHERE id = :diagramId
), content AS (
    INSERT INTO diagram_contents (diagram_id, hash, data)
    SELECT id, hash, data FROM d
    ON CONFLICT (diagram_id, hash) DO NOTHING
), version AS (
    INSERT INTO diagram_versions (id, diagram_id, version_number, content_hash, note, created_by, created_at)
    SELECT :id, d.id, COALESCE((SELECT max(version_number) FROM diagram_versions WHERE diagram_id = d.id), 0) + 1,
           d.hash, :note, :createdBy, :createdAt
    FROM d
    RETURNING version_number
)
SELECT version.version_number FROM version
```

- Nội dung đã có thì `ON CONFLICT DO NOTHING` phát hiện qua index trước khi chép giá trị; chỉ thêm một dòng phiên bản.
- Khôi phục: `UPDATE diagrams ... SET data = c.data, content_hash = c.hash FROM diagram_versions v JOIN diagram_contents c ...`; bản sao lưu ngay trước khi khôi phục là chính câu snapshot ở trên, trong cùng transaction và dưới cùng khóa dòng như trước.
- Số câu SQL, số transaction của mọi endpoint không đổi (`SqlPerRequestE2eTest`).

### 4. Phạm vi khử trùng lặp là từng sơ đồ (khác kế hoạch)

Kế hoạch dự kiến khóa chính chỉ là `hash`, dùng chung cho mọi sơ đồ, cộng một job định kỳ dọn nội dung không còn phiên bản nào trỏ tới. Chọn `(diagram_id, hash)` vì:
- **Không có kênh phụ giữa người dùng.** Với bảng dùng chung, snapshot một nội dung đã có (của bất kỳ ai) nhanh hơn hẳn snapshot một nội dung mới 1 MB, nên một người đo được thời gian snapshot là biết người khác đã lưu một nội dung nào đó hay chưa (kiểu tấn công đã biết của khử trùng lặp giữa người dùng trong lưu trữ đám mây). Trong một sơ đồ, ai lưu được phiên bản thì cũng xem được lịch sử của nó.
- **Không cần dọn rác.** Phiên bản không bao giờ bị xóa riêng (bất biến), nên một nội dung chỉ hết phiên bản trỏ tới khi cả sơ đồ bị xóa, và lúc đó cascade xóa luôn. Bảng dùng chung thì xóa sơ đồ không được xóa nội dung mà sơ đồ khác còn dùng; job dọn phải chạy đua với snapshot đang thêm tham chiếu tới đúng nội dung nó định xóa.
- Cái mất là trùng lặp giữa các sơ đồ khác nhau (sơ đồ rỗng, bản chép của cùng một mẫu): nhỏ, vì nội dung lớn hầu như luôn riêng của một sơ đồ.

### 5. Giữ nén pglz mặc định; LZ4 là cấu hình của CSDL (khác kế hoạch)

Đo trên một mẫu 93 MB JSON cùng dạng với bộ dữ liệu đo (PostgreSQL 16, máy dev):

| | pglz (mặc định) | LZ4 |
|---|---|---|
| Dung lượng | 22 MB (nén 4,3 lần) | 27 MB (**+23%**) |
| Đọc (giải nén) | 1 | nhanh hơn 1,8 lần |
| Ghi | 1 | rẻ hơn khoảng 16 ms mỗi MB |

- QA-ST1 là về dung lượng, nên bật LZ4 đi ngược mục tiêu. Kế hoạch chọn LZ4 vì nhanh hơn; cái giá về dung lượng chỉ thấy khi đo.
- `INSERT ... SELECT` chép nguyên giá trị đã nén, không nén lại. Đặt `ALTER TABLE diagram_contents ALTER COLUMN data SET COMPRESSION lz4` không có tác dụng với snapshot, vì giá trị đến từ `diagrams` đã nén bằng pglz. Muốn LZ4 phải đặt cho giá trị mới của cả CSDL: `ALTER DATABASE ... SET default_toast_compression = lz4` (hay trong `postgresql.conf`), không phải trong migration.
- Ma trận `b7` đo cả hai (C7 so với C7z) để biết LZ4 đổi được bao nhiêu độ trễ lấy bao nhiêu dung lượng.

### 6. Migration chuyển dữ liệu cũ

V7 tính hash từ dạng text của `jsonb` cho mọi phiên bản đã có, chép mỗi nội dung khác nhau của một sơ đồ một lần sang `diagram_contents` (chép nguyên giá trị đã nén), bỏ cột `data`, thêm khóa ngoại, rồi `CLUSTER` bảng phiên bản theo `(diagram_id, version_number)`: `DROP COLUMN` chỉ đánh dấu cột đã bỏ, dữ liệu cũ vẫn chiếm chỗ tới khi bảng được viết lại. Trên mẫu 93 MB: tính hash 1,7 giây, chép nội dung 0,43 giây, `CLUSTER` 12 ms. Mọi bước chạy trong transaction của Flyway: lỗi giữa chừng thì không đổi gì.

### 7. Sau phiên Kaggle: V8 điền hash cho sơ đồ ghi trước B7, cột thành `NOT NULL`

Phiên `b7` cho thấy p95 lưu phiên bản trên W3 tăng 28% (47,0 → 60,2 ms) và câu snapshot từ 1,8-2,1 lên 6,9-9,2 ms trung bình (cả C7 lẫn C7z), trong khi ở WH thì không chậm đi chút nào. Khác biệt giữa hai kịch bản là nguồn gốc của sơ đồ: WH tạo sơ đồ mới qua API (app ghi hash), W3 dùng 50.000 sơ đồ có sẵn của dữ liệu chuẩn, ghi trước B7 nên `content_hash` NULL tới khi được sửa lần đầu. Snapshot một sơ đồ như vậy rơi vào nhánh băm trong CSDL: đo trên máy dev (PostgreSQL 16, 5 sơ đồ lớn nhất của bộ sinh, 1,3-1,6 MB) là 12,7 ms mỗi MB, so với 0,02 ms khi đọc hash có sẵn. Với sơ đồ W3 cỡ 0,5-1,5 MB, mức tăng trung bình 5-7 ms ứng với khoảng một nửa số lần snapshot rơi vào sơ đồ chưa có hash; tỉ lệ này không đọc được từ log của phiên, nhưng không cách giải thích nào khác khớp với việc WH không chậm đi.

Đây không phải chi phí của khử trùng lặp mà của cách V7 chuyển dữ liệu: để migration nhanh, V7 không tính hash cho sơ đồ, đẩy việc đó sang mọi lần snapshot về sau. Trên hệ thống thật, một sơ đồ ít khi sửa mà hay được lưu phiên bản sẽ trả giá đó mãi. V8 trả nó một lần:

- `UPDATE diagrams SET content_hash = sha256(convert_to(data::text, 'UTF8')) WHERE content_hash IS NULL`, cùng cách tính V7 đã dùng cho các phiên bản, nên nội dung hiện tại trùng một phiên bản đã chuyển thì snapshot sau đó dùng lại nội dung đó.
- Cột thành `NOT NULL`: quy tắc "không ghi `data` mà thiếu hash" do CSDL giữ, một đường ghi mới (B8) quên hash thì lỗi ngay thay vì chậm đi lặng lẽ. Snapshot bỏ nhánh `COALESCE(...)`.
- Giá: đo trên máy dev 0,57 giây cho 1.000 sơ đồ (36 MB text, khoảng 15,7 ms mỗi MB kể cả ghi lại dòng), ước khoảng 25 giây cho 1.582 MB của dữ liệu chuẩn trên máy dev, chậm hơn trên Kaggle (lượt đo cuối ghi thời gian thật ở `template-*.txt`). UPDATE không đổi `data` nên giá trị ở TOAST được giữ nguyên, chỉ dòng chính được viết lại: bảng `diagrams` lớn thêm khoảng 12% (dòng chết) tới khi autovacuum dọn. Không đổi `version`, nên cache sơ đồ (không chứa hash) vẫn đúng.
- V8 tương thích với code của B7: mọi đường ghi của `v2.7-b7` đã đặt hash. Bộ đo nạp sơ đồ của dữ liệu chuẩn kèm hash khi schema có cột này (`prepare_data.sh`), để cấu hình B7 trở đi được đo như một CSDL đã nâng cấp.

## Các phương án đã cân nhắc

| Vấn đề | Phương án | Chọn và lý do |
|---|---|---|
| Đơn vị khử trùng lặp | Nguyên nội dung; từng phần tử (node, edge); delta (JSON Patch) với bản đầy đủ định kỳ | **Nguyên nội dung**: một câu SQL, đọc hay khôi phục một phiên bản vẫn là chép một giá trị trong CSDL, TOAST vẫn nén cả khối. Từng phần tử: sơ đồ L có vài nghìn dòng nhỏ (100-300 byte, dưới ngưỡng TOAST nên không được nén, cộng 24 byte đầu dòng và index mỗi dòng), đọc hay khôi phục phải dựng lại JSON (mất cách chép trong CSDL của B1). Delta: khôi phục phải cộng dồn chuỗi patch, phức tạp và chậm (kế hoạch đã loại). Hai cách sau mới gộp được các phiên bản khác nhau một chút |
| Phạm vi | Toàn hệ thống; từng sơ đồ | **Từng sơ đồ** (mục 4): không kênh phụ, không dọn rác |
| Nơi tính hash | CSDL lúc snapshot; app lúc ghi | **App lúc ghi** (mục 2): khoảng 1,7 so với 15-20 ms mỗi MB, và không nằm trong lúc giữ khóa dòng |
| Hàm băm | MD5; SHA-256 | **SHA-256**: có sẵn trong JDK và PostgreSQL (`sha256()`); MD5 có va chạm tạo được, một người có thể làm hai nội dung khác nhau trùng khóa trong lịch sử của chính sơ đồ mình |
| Nén | pglz; LZ4 | **pglz** (mục 5); LZ4 là cấu hình của CSDL, đo ở C7z |
| Giữ phiên bản (tùy chọn của kế hoạch) | Chỉ giữ N bản sao lưu gần nhất | **Không làm**: xóa phiên bản là đổi hành vi (phiên bản bất biến), cần quyết định về sản phẩm; bản sao lưu đã gần như không tốn chỗ nhờ khử trùng lặp |

## Hệ quả

- **Chỉ gộp được bản trùng hệt.** Trong WH, 9.000/59.000 phiên bản là bản sao lưu dùng lại nội dung đã có. Dung lượng giảm 15% trên Kaggle. Lưu delta là hướng tiếp để giảm thêm trên lịch sử có nhiều bản chỉ khác nhau một chút.
- **Bảng phiên bản hẹp lại**: lịch sử của một sơ đồ nằm liền nhau sau `CLUSTER`, đọc danh sách phiên bản chạm ít trang hơn.
- **Mọi đường ghi `diagrams.data` phải đặt `content_hash`** (quy tắc trong `AGENTS.md`); từ V8 cột là `NOT NULL`, thiếu thì CSDL từ chối. Ba đường hiện có: tạo, sửa (`UPDATE ... WHERE version = :expected`), khôi phục.
- **Mỗi lần tạo và sửa sơ đồ tốn thêm một lần băm** (khoảng 1,7 ms cho 1 MB, ngoài transaction) và 32 byte mỗi dòng.
- **V7 không tương thích ngược**: instance cũ ghi và đọc `diagram_versions.data`, cột không còn sau migration. Nâng cấp lên bản này cần dừng mọi instance cũ trước khi instance mới chạy migration; khởi động lại cuốn chiếu (`deploy/rolling-restart.sh`) thì trong lúc cuốn, lưu, khôi phục và xem phiên bản trên instance cũ trả lỗi. Migration giữ khóa `ACCESS EXCLUSIVE` trên `diagram_versions` trong lúc chạy (phiên `b7` ghi thời gian trên dữ liệu chuẩn).
- Cache phiên bản (ADR-0003) không đổi: nó giữ `DiagramVersion` đầy đủ, không biết nội dung được lưu thế nào.
- Bộ đo: kịch bản WH (`bench/k6/history.js`), kích thước bảng trước và sau mỗi lần chạy (`pg_table_sizes_before.csv`), CSDL mẫu đã chạy migration (`migrate_template.sh`, `MIGRATE_TEMPLATES`), cấu hình CSDL theo cấu hình (`DB_SETTINGS`), ma trận `b7`, mục "Dung lượng phiên bản" trong báo cáo.

## Kiểm chứng

- PostgreSQL thật (Testcontainers): `VersionContentStorageTest` (snapshot không đổi nội dung dùng chung một dòng nội dung; bản sao lưu khi khôi phục một trạng thái đã lưu không thêm nội dung, sơ đồ nhận lại đúng hash; khóa nội dung là SHA-256 của chuỗi JSON của app; CSDL từ chối dòng sơ đồ không có hash (V8); cùng nội dung ở hai sơ đồ lưu riêng cho từng sơ đồ; xóa sơ đồ xóa luôn phiên bản và nội dung), `VersionContentsMigrationTest` (Flyway tới V6, thêm dữ liệu cũ có bản trùng trong và giữa các sơ đồ và một phiên bản 600 KB, chạy V7: số nội dung, nội dung đọc lại đúng, cột `data` đã bỏ, bảng phiên bản được viết lại; chạy tiếp V8: sơ đồ ghi trước B7 có hash, trùng hash của phiên bản cùng nội dung, cột `NOT NULL`).
- Đơn vị: `ContentHashTest` (khớp `MessageDigest` trên `getBytes(UTF_8)` ở ranh giới khúc 8.192 ký tự với chữ tiếng Việt và emoji, surrogate lẻ, sơ đồ lớn).
- Không đổi hành vi: `VersionE2eTest` (44 ca: lưu, xem, khôi phục, quyền), `DiagramVersionConcurrencyTest`, `SqlPerRequestE2eTest` (số câu SQL, transaction, số lần chở `data` như trước), `ArchitectureTest`.

## Đo

### Chạy thử trên máy dev (dung lượng)

Ma trận `b7` thu nhỏ trên máy dev (Docker trên Windows, dữ liệu scale 0,02, `HISTORY_DIAGRAMS=200`, một lần lặp). Nội dung WH sinh theo seed, nên dung lượng không phụ thuộc máy; 200 sơ đồ giữ đúng tỉ lệ cỡ của 1.000 (80% S, 18% M, 2% L). Cả ba cấu hình làm đúng cùng một việc: 200 sơ đồ, 10.000 phiên bản người dùng lưu, 1.800 bản sao lưu khi khôi phục. Dung lượng là phần tăng của `diagram_versions` cộng `diagram_contents` (gồm TOAST và index) trong cả lần chạy.

| Cấu hình | Dòng nội dung thêm | Tăng `diagram_versions` | Tăng `diagram_contents` | Tổng | Mỗi phiên bản | So với C6 |
|---|---|---|---|---|---|---|
| C6 (`v2.6.1`, mỗi phiên bản một bản sao) | – | 109,0 MB | – | 109,0 MB | 9,46 KB | |
| C7 (B7, pglz) | 10.000 | 2,4 MB | 92,2 MB | **94,7 MB** | 8,22 KB | **−13%** |
| C7z (B7, LZ4) | 10.000 | 2,5 MB | 109,2 MB | 111,7 MB | 9,69 KB | +2% |

- **Khử trùng lặp làm đúng việc**: cả 1.800 bản sao lưu không thêm nội dung nào (10.000 dòng nội dung cho 11.800 phiên bản), mỗi bản chỉ tốn một dòng phiên bản khoảng 200 byte.
- **QA-ST1 (giảm ≥ 50%) không đạt: −13%**, đúng như tính trước từ tỉ lệ bản trùng (1.800/11.800 = 15%, trừ phần hash và index). 10.000 phiên bản còn lại khác nhau từng đôi một (mỗi lần lưu sửa 2% số node), khử trùng lặp nguyên khối không gộp được. Lịch sử có nhiều lần lưu không sửa gì, hay khôi phục thường xuyên hơn, thì lợi hơn theo đúng tỉ lệ đó.
- **LZ4 lưu nhiều hơn pglz 18%** (C7z so với C7), mất gần hết phần B7 tiết kiệm được: khớp với số đo trên mẫu (mục 5).
- **Lợi ích phụ thuộc kiểu lịch sử.** Trong W2 và W3 cùng phiên (thao tác chọn ngẫu nhiên, lưu phiên bản và khôi phục không gắn với lần sửa), 38% và 51% phiên bản là bản trùng, nên dung lượng mỗi phiên bản giảm 35% và 47% (mẫu nhỏ: 2.197 và 93 phiên bản). Kịch bản của QA-ST1, mỗi lần lưu đều có sửa, là trường hợp bất lợi nhất cho khử trùng lặp.
- Migration V7 trên CSDL mẫu scale 0,02 (khoảng 3.000 phiên bản sinh sẵn, không có bản trùng): 0,52 giây, app sẵn sàng sau 10,2 giây. Bảng phiên bản cộng bảng nội dung lớn hơn trước 7% (11,6 → 12,5 MB): không có gì để gộp, còn thêm hash, khóa chính của bảng nội dung và dòng phiên bản riêng.

Độ trễ đo trên máy dev không dùng để kết luận: lần chạy WH chỉ dài 53-75 giây, gần hết nằm trong warm-up.

### Phiên Kaggle `b7`

Phiên [`20261207-201055-b7`](../../bench/results/20261207-201055-b7/report.md) chạy tag `v2.7-b7`, với C6 (`v2.6.1`) làm mốc. Cả ba cấu hình hoàn tất WH với 1.000 sơ đồ và 59.000 phiên bản mỗi lượt. C7 (pglz) giảm từ 550,7 xuống 468,0 MB (−15,0%), dùng lại nội dung cho cả 9.000 bản sao lưu. C7z (LZ4) tăng lên 548,3 MB, cao hơn 17% so với C7. Mức giảm dung lượng và số phiên bản trùng là lý do giữ pglz mặc định.

W3 ở 20 req/s cho thấy p95 lưu phiên bản 47,0 → 60,2 ms ở C7 (+28%). Câu SQL snapshot tăng từ 1,8–2,1 lên 6,9–8,1 ms trung bình mỗi lần gọi trong hai lượt (C7z: 6,9–9,2 ms). Nguyên nhân là nhánh băm trong CSDL cho sơ đồ ghi trước B7, không phải bước chèn nội dung: WH, nơi mọi sơ đồ có hash, không chậm đi (mục 7, đã sửa bằng V8). p95 khôi phục 73,0 → 71,9 ms và xem phiên bản 39,4 → 38,7 ms nằm trong khoảng dao động của C6. LZ4 hạ p95 chung của W3 xuống 94,1 ms so với 117,5 ms ở C7, còn p95 lưu phiên bản là 56,7 ms.

Ở W2 400 req/s, cặp lượt 1 có p95 17,9 → 17,1 ms. Lượt 2 của C7 bị bỏ 1.891 iteration nên chỉ dùng cặp lượt 1 để so. Với WH, k6 đạt 0,98–0,99 CPU trong cả sáu lượt; số độ trễ theo cỡ sơ đồ dùng để tham khảo, còn phép so dung lượng dùng đủ hai lượt vì các cấu hình hoàn thành cùng khối lượng công việc. [Phân tích độ trễ](../pha-2/ket-qua.md#113-độ-trễ-trên-w3-wh-và-w2)

Migration V7 trên 148.345 phiên bản mất 46,888 giây và app sẵn sàng sau 66,1 giây (gồm migration). Sau `VACUUM`, tổng kích thước hai bảng phiên bản và nội dung tăng từ 604,7 lên 650,3 MB. [Số đo migration](../../bench/results/20261207-201055-b7/template-C7.txt)

### Hướng tiếp

1. **Muốn giảm ≥ 50% thì phải gộp các phiên bản khác nhau một chút.** Cách hợp lý là delta với một bản đầy đủ sau mỗi k phiên bản: với lịch sử "sửa 2% mỗi lần", một patch khoảng 2% JSON gốc, cỡ một phần mười bản đã nén bằng pglz (nén khoảng 4 lần), nên k = 10 lưu khoảng 20% so với hiện nay. Cái giá: đọc hay khôi phục một phiên bản phải dựng lại JSON trong app từ bản đầy đủ gần nhất cộng tối đa k-1 patch (mất cách chép trong CSDL của B1), và snapshot phải tính patch từ bản trước. Lưu theo phần tử (mỗi node, edge một dòng có hash, phiên bản là danh sách hash) lợi ít hơn: riêng danh sách 32 byte mỗi phần tử của sơ đồ L (vài nghìn node) đã cỡ một phần ba bản nén. Đáng làm khi dung lượng phiên bản thật sự là vấn đề; số đo của WH cho biết lợi được bao nhiêu.
2. **Chính sách giữ** cho bản sao lưu tự động hay phiên bản cũ: cần quyết định về sản phẩm (phiên bản đang là bất biến).
3. **LZ4** có thể cân nhắc cho cấu hình ưu tiên p95 chung trên W3 và chấp nhận tăng khoảng 17% dung lượng phiên bản trong WH. Cấu hình mặc định tiếp tục dùng pglz.
