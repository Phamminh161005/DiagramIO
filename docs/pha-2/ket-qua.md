# Kết quả pha 2

| | |
|---|---|
| Trạng thái | B1–B8 đã đo; lượt tổng cuối C0 → C-final (`v2.8.1`) đã chạy trong cùng phiên Kaggle `20261213-135759-final`, mục 13. Báo cáo máy sinh, CSV và biểu đồ ở [`bench/results/20261213-135759-final`](../../bench/results/20261213-135759-final/). |
| Phiên đo | Các phiên B1–B8 ở những mục tương ứng; lượt tổng cuối [`20261213-135759-final`](../../bench/results/20261213-135759-final/report.md), Kaggle CPU, 13/12/2026 (giờ Việt Nam) |
| Notebook Kaggle công khai | [`notebookb7` – tab Output](https://www.kaggle.com/code/toannguyvn18/notebookb7/output) |
| Phương pháp | [ADR-0001](../adr/0001-phuong-phap-do.md); cách chạy lại: [bench/README.md](../../bench/README.md) |
| Quyết định liên quan | [ADR-0002](../adr/0002-toi-uu-truy-cap-du-lieu.md) (B1), [ADR-0003](../adr/0003-cache-hai-tang-etag.md) (B2), [ADR-0004](../adr/0004-cache-token-chia-se.md) (B3), [ADR-0006](../adr/0006-mo-rong-ngang-san-sang.md) (B4), [ADR-0007](../adr/0007-bao-ve-dang-nhap.md) (B5), [ADR-0008](../adr/0008-xuat-so-do-bat-dong-bo.md) (B6), [ADR-0009](../adr/0009-luu-phien-ban-theo-noi-dung.md) (B7), [ADR-0010](../adr/0010-cong-tac-theo-thao-tac.md) (B8) |
| Mốc so sánh | [Đánh giá hiện trạng](danh-gia-hien-trang.md) (C0, phiên M0) |

## 1. Tóm tắt

- **B1 (C0 → C1) đạt và vượt mục tiêu chính.** Sức chứa W2 với p95 ≤ 100 ms tăng từ **200 lên 800 req/s** (gấp 4, mục tiêu QA-P1 là gấp 2). Ở 200 req/s, p95 giảm từ 100,8 xuống 9,0 ms, CPU PostgreSQL từ 1,12 xuống 0,26 nhân, số khối CSDL mỗi request từ 839 xuống 101. W1 (ghi nhiều) tăng 43% throughput. W3 (sơ đồ 0,5-1,5 MB) phục vụ kịp tới 70 req/s, trước đây là 30.
- **B2 (C1 → C2, cache trong JVM) giảm việc của CSDL, độ trễ W2 gần như không đổi.** Tỉ lệ trúng L1 là 80%. Số câu SQL mỗi request của W2 giảm 42% (1,49 → 0,87). Ở trạng thái gần ổn định, CPU PostgreSQL giảm 18% (W2) và 53% (W3), thời gian xử lý phía server của W3 giảm 44%. p95 của W2 vẫn khoảng 9-14 ms: phần còn lại là danh sách, tìm kiếm, lịch sử và các lần ghi, không thuộc phạm vi cache. Sức chứa theo SLO vẫn là 800 req/s, vì ở mức đó máy tạo tải (k6, 1 vCPU) đã là nút thắt. Tốc độ còn phục vụ kịp tăng từ khoảng 850 lên khoảng 1.000 req/s.
- **C3 (thêm Redis, một instance) đắt hơn C2 mà không nhẹ thêm cho CSDL.** CPU app cao hơn 15%, W1 chậm hơn 18%. Đúng như dự kiến: L2 chỉ có ích khi nhiều instance dùng chung (B4).
- **Phiên đo phát hiện hai lỗi thật của B2 và hai thiếu sót của bộ đo, đều đã sửa** (mục 6). Lỗi B2 là 6 lần 409 sai ở C3, do cache trả bản cũ sau các lần Redis hết thời gian chờ. Thiếu sót của bộ đo là warm-up 60 giây chưa đủ, và lần "mở lại" hầu như không gửi ETag hợp lệ. Vì vậy số của C3 (và một phần của C2) ở phiên này bị ảnh hưởng; phiên `b3` đo lại C2, C3 bằng mã đã sửa.
- **Bản sửa của B2 đứng vững khi đo lại (phiên `b3`, mục 7.2).** Không có lần 409 nào trong cả 28 lần chạy. Trong đó 10 lần chạy có Redis mà mỗi lần vẫn có 71-268 lệnh Redis hết thời gian chờ lúc warm-up (phiên `b12`: 6 lần 409 sai trong hoàn cảnh đó). 304 tăng từ 0,3% lên 2,5-3,0% số request. Hai tầng trên một instance vẫn tốn hơn C2 khoảng 15% CPU app.
- **B3 (cache token) bỏ được việc của CSDL, không đổi được độ trễ hay sức chứa trên máy này** (mục 7.3). Số câu SQL mỗi request giảm 19-20%, số transaction giảm 21-22%, tỉ lệ trúng cache token 80%. Một instance: p50 của request qua link giảm từ 2,0 xuống 1,1 ms ở lần lặp không bị nhiễu. Hai tầng: một lượt Redis thay một câu SQL, p50 giữ 2,1 ms. Sức chứa của bốn cấu hình là 700-750 req/s, chênh nhau không quá một bậc. Hai lần chạy có cache token trùng lúc máy ảo bị chiếm CPU (steal tới 10,6%), nên chênh lệch CPU app (−7% đến +9% tùy lát cắt) không tách được khỏi nhiễu.
- **B4 (nhiều instance sau Nginx): sẵn sàng đạt, mở rộng trên một máy thì không, đúng như kế hoạch dự báo** (mục 8). Một instance chết đột ngột (`kill -9`, 400 req/s) chỉ làm mất đúng request POST đang chạy trên nó (0,002% số request trong cửa sổ sự cố), và 1 giây sau hệ thống phục vụ bình thường. Khởi động lại cuốn chiếu không mất request nào. Nhưng 3 instance chia nhau 3 CPU và 2 GB heap thì sức chứa giảm từ 800 xuống 600-700 req/s.
- **Phiên `b4` tìm ra ba chỗ phải sửa, đều đã sửa** (mục 8.4):
  - PUT qua Nginx chậm thêm 40 ms khi body trên 16 KB: body ra file tạm, gặp Nagle cộng delayed ACK. Đây là lỗi cấu hình.
  - Khởi động lại cuốn chiếu không chờ JVM ấm, nên p99 lên tới 12 giây.
  - Heap chia nhỏ (682 MB mỗi instance) làm G1 hụt chỗ và phải Full GC.

  Chỗ sửa thứ nhất đã được kiểm lại ở phiên `b5` (mục 9.5): không còn body nào ra file tạm, p99 sau Nginx từ 54 xuống 35-44 ms.
- **B5 (bảo vệ phần đăng nhập): hết sụp đổ, nhưng chưa đạt mức "tăng không quá 20%"** (mục 9). Một cơn bão 100 lần đăng nhập mỗi giây trong 60 giây làm hệ thống không có B5 sụp hẳn: p95 của các endpoint khác từ 15 ms lên 10,5 **giây**, 20 nghìn request không gửi được, 0,5% lỗi, 20-30 giây sau bão mới hồi lại. Có B5 (bulkhead 1 phép băm), p95 chỉ từ 16 lên 31 ms, không lỗi, hồi ngay khi bão tan. Mỗi tài khoản bị dò chịu đúng 5 lần sai, 94% lượt dò từ ít địa chỉ bị chặn trước khi băm. Cái giá: chỉ 21% lượt đăng nhập thật thành công trong bão, còn lại nhận 503 kèm `Retry-After`. Bulkhead 2 cho đăng nhập thật qua nhiều hơn (35%) nhưng p95 các endpoint khác lên 45 ms, nên mặc định giữ 1 trên máy 3 CPU. Khi không có bão, B5 không tốn gì đo được.
- **B6 (xuất sơ đồ qua hàng đợi): API không còn sụp vì một đợt xuất, mọi yêu cầu có file, nhưng p95 vẫn tăng 64%** (mục 10). 30 yêu cầu xuất PNG sơ đồ lớn trong 10 giây, vẽ ngay trong request, làm 30 lần vẽ chạy cùng lúc trong app: app hết heap 2 GB, p95 của các endpoint khác từ 11 lên 238 ms, một phần ba yêu cầu xuất không có file (500, 504). Qua hàng đợi với một worker riêng, p95 chỉ từ 11 lên 18 ms, không lỗi, 30/30 có file sau 19 giây (p50), và giết worker giữa chừng thì job được làm lại, không mất job nào. Mức "tăng không quá 20%" chưa đạt vì worker vẽ trên chính các CPU của API: `nice` chia phần CPU nhưng không tách được hai luồng hyper-thread của một nhân. Worker thứ hai trên cùng máy không xuất nhanh hơn mà làm API chậm thêm.
- **B7 giảm 15% dung lượng phiên bản trên Kaggle, dưới mục tiêu giảm 50% của QA-ST1.** Với 1.000 sơ đồ trong WH, 9.000 bản sao lưu dùng lại nội dung đã có. Trên W3, p95 lưu phiên bản tăng từ 47,0 lên 60,2 ms (+28%) vì CSDL phải băm các sơ đồ ghi trước B7 ở mỗi lần snapshot; migration V8 điền hash một lần và bỏ hẳn việc băm trong CSDL (mục 11.3). Khôi phục và xem phiên bản nằm trong khoảng dao động của mốc trước B7. LZ4 tăng khoảng 17% dung lượng so với pglz trong WH. Migration V7 mất 46,9 giây trên 148.345 phiên bản. [Chi tiết B7](#11-b7-lưu-phiên-bản-theo-nội-dung)
- **B8 (cộng tác theo thao tác) đạt QA-C1 ở 20 người sửa, cả 1 và 3 instance** (mục 12). 20 người cùng sửa một sơ đồ 50 KB, mỗi người một node, khoảng 1 lần mỗi giây:
  - cách cũ (đọc rồi PUT cả sơ đồ) bị 409 ở 88% số lần ghi, chỉ 7,2 trong 20 lần sửa mỗi giây xong, lan truyền p95 2,7 giây;
  - PATCH từng thao tác cộng WebSocket không có 409 nào, theo kịp 19,9 lần sửa mỗi giây, lan truyền p95 62-68 ms, mỗi lần sửa gửi 117 byte thay vì khoảng 420 KB.

  50 người sửa cùng một sơ đồ thì vượt trần của PATCH: vẫn không có 409 và mọi lần sửa đều xong (48-49 lần mỗi giây), nhưng các lần sửa xếp hàng trên khóa dòng của sơ đồ và lan truyền p95 lên 538-579 ms. Phiên đo tìm ra một lỗi: với 3 instance, khoảng 0,01% sự kiện tới phiên sai thứ tự (không mất gì, client bắt kịp được). Đã sửa ở `v2.8.1`: mỗi instance giao sự kiện của một sơ đồ theo thứ tự version.

## 2. Phiên đo

- Máy: Kaggle CPU, Intel Xeon 2,20 GHz, 4 vCPU (2 nhân × 2 luồng), RAM 31 GB, Ubuntu 24.04. JDK Temurin 21.0.13.1, k6 2.3.0, PostgreSQL 16.16, Redis 7.4.12. Steal dưới 0,6%. Phiên M0 chạy trên AMD EPYC 7B12, nhanh hơn, nên C0 ở đây thấp hơn số của M0 (sức chứa W2 200 so với 300 req/s): chỉ so các cấu hình trong cùng một phiên.
- Bố trí CPU: CPU 0-2 cho hệ thống được đo (app, PostgreSQL, Redis), CPU 3 cho k6 và bộ thu số liệu. Heap 2 GB, G1.
- Dữ liệu: scale 1,0, seed 20261123: 2.000 user, 50.000 sơ đồ (1.582 MB data), 148.345 phiên bản, 20.000 link; CSDL chép lại từ bản mẫu trước mỗi lần chạy.
- Cấu hình:

| Cấu hình | Mã | Tham số |
|---|---|---|
| C0 | `v2.0-m0` (`15f2356`), pha 1 cộng phần đo | |
| C1 | `v2.1-b1` (`1383937`), B1 | |
| C2 | `v2.2-b2` (`3aa8d6a`), B2 | `--diagramio.cache.mode=local` |
| C3 | `v2.2-b2` (`3aa8d6a`), B2 | `--diagramio.cache.mode=two-level` |

- 2 lần lặp cho mỗi phép đo, các cấu hình chạy xen kẽ; warm-up 60 giây, đo 180 giây. Tổng 56 lần chạy, khoảng 4,7 giờ (14:45 tới 19:25 UTC, kể cả cài đặt, build và nạp dữ liệu). Các bảng dưới là trung vị qua các lần lặp (khoảng min-max trong báo cáo đầy đủ).
- Phiên B7 chạy trên cùng loại máy Kaggle CPU với dữ liệu chuẩn scale 1,0, seed 20261123. Ma trận chạy xen kẽ 16 lượt, mỗi cặp cấu hình và kịch bản lặp hai lần. Từ đầu ma trận đến khi có báo cáo mất 112 phút, chưa tính cài đặt. [Báo cáo phiên `b7`](../../bench/results/20261207-201055-b7/report.md)
- Phiên B8 cũng vậy: 16 lượt xen kẽ (W4 ở ba cấu hình với 20 và 50 người sửa, W2 400 req/s ở hai cấu hình), warm-up 180 giây, đo 180 giây, ma trận chạy khoảng 2 giờ. [Báo cáo phiên `b8`](../../bench/results/20261213-044756-b8/report.md)
- Lượt tổng cuối C0 so với C-final (`v2.8.1`) chạy trong cùng phiên Kaggle `20261213-135759-final`; [báo cáo phiên](../../bench/results/20261213-135759-final/report.md). Notebook công khai (bản sao chạy ma trận cuối): [`notebookb7` – Output](https://www.kaggle.com/code/toannguyvn18/notebookb7/output).

## 3. B1: C0 → C1

### 3.1 W2, tốc độ đến cố định

| Cấu hình | Tốc độ | Đạt (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | CPU app | CPU PostgreSQL | SQL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|---|
| C0 | 200 | 200 | 6,6 | 100,8 | 429,9 | 0,99 | 1,12 | 2,14 | 839 |
| C1 | 200 | 200 | 2,4 | **9,0** | 20,7 | 0,44 | **0,26** | 1,49 | **101** |
| C0 | 400 | 259 (quá tải) | 3.674 | 5.624 | 6.836 | 1,38 | 1,58 | 2,15 | 859 |
| C1 | 400 | 400 | 2,6 | **12,8** | 31,3 | 0,70 | 0,59 | 1,49 | 199 |

Ở 400 req/s, C0 không phục vụ kịp: 200/200 luồng Tomcat bận, tới 192 request chờ kết nối CSDL. C1 không có request nào phải chờ kết nối (tối đa 1-2 kết nối đang dùng). p95 theo thao tác ở C1, 400 req/s: danh sách của tôi 7,6 ms, tìm theo tên 25,7 ms, danh sách công khai 15,0 ms, sửa 19,5 ms, khôi phục 15,6 ms (C0: 5-7 giây cho mọi thao tác vì xếp hàng).

### 3.2 Sức chứa

Sức chứa là bậc cuối cùng còn giữ p95 ≤ 100 ms, lỗi < 1% và đạt ≥ 95% tốc độ yêu cầu. Cột "Phục vụ kịp tới" bỏ điều kiện p95, chỉ cho biết hệ thống còn xử lý hết tải tới đâu.

| Kịch bản | Cấu hình | Sức chứa theo SLO (req/s) | Phục vụ kịp tới (req/s, 2 lần lặp) | CPU k6 cao nhất |
|---|---|---|---|---|
| W2 | C0 | 200 | 300, 300 | 0,36 |
| W2 | C1 | **800** | 800, 900 | 0,80 |
| W3 | C0 | không bậc nào | 30, 30 | 0,31 |
| W3 | C1 | 10 ở một lần lặp | **70, 70** | 0,41 |

Ở bậc 900 req/s, C1 đã dùng hết CPU của hệ thống được đo (app 1,16 + PostgreSQL 1,61 trên 3 nhân), nên 800 req/s là trần thật của C1 trên máy này. Với W3, SLO p95 ≤ 100 ms gần như không đạt được ở bất kỳ mức nào, vì riêng các lần PUT sơ đồ 1 MB đã có p95 khoảng 145 ms ngay ở tải thấp. Cột "Phục vụ kịp tới" phản ánh W3 đúng hơn.

### 3.3 W1 (mô hình đóng, 50 VU, chủ yếu là ghi)

| Cấu hình | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | CPU app | CPU PostgreSQL | SQL/request |
|---|---|---|---|---|---|---|---|
| C0 | 832 (775-889) | 50,2 | 150,5 | 225,1 | 1,99 | 0,76 | 3,33 |
| C1 | **1.191** (1.095-1.286) | 36,5 | **99,0** | 142,0 | 1,78 | 0,82 | 2,17 |

Throughput tăng 43%, p95 giảm 34%. Số câu SQL mỗi request giảm đúng như bảng của `SqlPerRequestE2eTest`: sửa 3 → 2 câu, lưu phiên bản 4 → 2, khôi phục 6 → 4, tạo link 4 → 2 ([ADR-0002](../adr/0002-toi-uu-truy-cap-du-lieu.md)).

### 3.4 W3 (sơ đồ 0,5-1,5 MB), 20 req/s

| Cấu hình | p50 (ms) | p95 (ms) | p99 (ms) | CPU app | CPU PostgreSQL | Server trung bình (ms) | SQL/request | Khối CSDL/request | Khối TOAST/request |
|---|---|---|---|---|---|---|---|---|---|
| C0 | 110,1 | 156 / 21.450 (2 lần lặp) | 219 / 30.143 | 0,98 | 0,65 | 3.392 | 2,19 | 857 | 93,2 |
| C1 | **19,2** | **97,3** | 131,3 | 0,24 | 0,34 | 24,1 | 1,52 | **133** | 75,9 |

Một lần lặp của C0 bị quá tải ngay ở 20 req/s (chỉ đạt 17 req/s), lần còn lại có p95 156 ms. Lần lặp không quá tải đó vẫn chậm hơn C1 tới 60% ở p95.

### 3.5 Kế hoạch thực thi (EXPLAIN ANALYZE, BUFFERS)

| Truy vấn | C0 | C1 |
|---|---|---|
| Danh sách công khai (trang 10 và tổng) | 2 câu: đếm 19,8 ms (quét tuần tự, 6.144 khối) + trang 1,3 ms | **1 câu, 2,5 ms** (index-only `idx_diagrams_public_updated`, 251 khối) |
| Sơ đồ của tôi (trang và tổng) | 2 câu: 7,6 + 0,3 ms (3.131 khối) | **1 câu, 1,3 ms** (index-only `idx_diagrams_owner_updated`, 57 khối) |
| Tìm theo tên | 2 câu: 10,8 + 2,3 ms (3.380 khối) | 1 câu, 6,6 ms (bitmap qua index trigram, 706 khối) |
| Link của một sơ đồ | 2,5 ms (quét tuần tự) | 0,5 ms (index `diagram_shares(diagram_id)`) |
| Lịch sử (389 phiên bản) | 2,9 ms | 2,2 ms (không đọc `data`) |

Kế hoạch đầy đủ: [`explain-C0.txt`](../../bench/results/20261126-144513-b12/explain-C0.txt), [`explain-C1.txt`](../../bench/results/20261126-144513-b12/explain-C1.txt).

## 4. B2: C1 → C2, C3

### 4.1 W2, tốc độ đến cố định

| Cấu hình | Tốc độ | p50 (ms) | p95 (ms) | p99 (ms) | CPU app | CPU PostgreSQL | CPU Redis | SQL/request | Transaction CSDL/request | Trúng cache |
|---|---|---|---|---|---|---|---|---|---|---|
| C1 | 200 | 2,4 | 9,0 | 20,7 | 0,44 | 0,26 | | 1,49 | 1,40 | |
| C2 | 200 | 2,1 | 8,9 | 19,7 | 0,45 | 0,20 | | 0,89 | 0,80 | L1 80% |
| C3 | 200 | 2,4 | 10,0 | 19,8 | 0,51 | 0,20 | 0,02 | 0,90 | 0,82 | L1 78%, L2 1% |
| C1 | 400 | 2,6 | 12,8 | 31,3 | 0,70 | 0,59 | | 1,49 | 1,40 | |
| C2 | 400 | 2,2 | 13,7 | 40,3 | 0,78 | 0,48 | | 0,87 | 0,78 | L1 80% |
| C3 | 400 | 2,7 | 17,2 | 74,5 | 0,96 | 0,49 | 0,04 | 0,88 | 0,79 | L1 79%, L2 15% |

"L2 15%" là tỉ lệ trúng Redis trong số lần trượt L1.

### 4.2 Trạng thái gần ổn định

Warm-up 60 giây chưa đủ để JVM chạy ổn định (mục 6.2): CPU app ở phút đầu của pha đo cao hơn hẳn phút cuối. Bảng dưới so cả pha đo với một phần ba cuối, tính từ số liệu phía server (`procstat.csv`, histogram `http.server.requests`):

| Kịch bản | Tốc độ | Cấu hình | CPU app (cả pha / 1/3 cuối) | CPU PostgreSQL (cả pha / 1/3 cuối) | Server trung bình ms (cả pha / 1/3 cuối) |
|---|---|---|---|---|---|
| W2 | 400 | C1 | 0,70 / 0,56 | 0,59 / 0,61 | 3,47 / 3,37 |
| W2 | 400 | C2 | 0,78 / 0,59 | 0,48 / **0,50** | 3,20 / **3,17** |
| W2 | 400 | C3 | 0,96 / 0,68 | 0,49 / 0,50 | 3,95 / 3,52 |
| W3 | 20 | C1 | 0,24 / 0,23 | 0,34 / 0,34 | 24,1 / 24,1 |
| W3 | 20 | C2 | 0,21 / 0,18 | 0,17 / **0,16** | 15,0 / **13,6** |
| W3 | 20 | C3 | 0,24 / 0,22 | 0,17 / 0,17 | 16,5 / 16,2 |

Ở trạng thái gần ổn định, C2 so với C1: CPU PostgreSQL −18% ở W2, −53% ở W3; CPU app gần như không đổi (+5% ở W2, −22% ở W3); thời gian xử lý phía server −6% ở W2, −44% ở W3.

### 4.3 W3 và sức chứa

| Cấu hình | W3 20 req/s: p50 (ms) | p95 (ms) | Khối TOAST/request | Trúng cache | Phục vụ kịp tới, W3 (req/s) | Sức chứa W2 theo SLO | Phục vụ kịp tới, W2 | CPU k6 cao nhất (W2) |
|---|---|---|---|---|---|---|---|---|
| C1 | 19,2 | 97,3 | 75,9 | | 70, 70 | 800 | 800, 900 | 0,80 |
| C2 | **5,2** | 95,2 | 60,1 | L1 81% | **110, 130** | 800 | **1.000, 1.000** | 0,84-0,90 |
| C3 | 5,2 | 103,0 | 63,6 | L1 81%, L2 41% | 130, 90 | 800 | 800, 1.000 | 0,87-0,88 |

Ở bậc 1.000 req/s, C2 chỉ dùng khoảng 2,1 trong 3 nhân của hệ thống được đo (app 1,11, PostgreSQL 0,97), trong khi k6 đã dùng tới 0,9 nhân của nó. Nút thắt lúc này là máy tạo tải, nên số đo không cho biết sức chứa thật của C2. Kết luận an toàn: sức chứa theo SLO **ít nhất** 800 req/s, còn tốc độ phục vụ kịp tăng khoảng 10-25%. Phiên `b3` thêm mức 700 req/s, dưới ngưỡng k6 bão hòa, để so các cấu hình có cache ở tải cao mà vẫn đo tin được.

### 4.4 W1 và chi phí của Redis

| Cấu hình | Throughput W1 (req/s) | p95 (ms) | CPU app | CPU PostgreSQL | CPU Redis |
|---|---|---|---|---|---|
| C1 | 1.191 | 99,0 | 1,78 | 0,82 | |
| C2 | 1.156 | 108,4 | 1,81 | 0,74 | |
| C3 | 950 | 125,9 | 2,03 | 0,61 | 0,07 |

W1 gần như toàn là ghi, nên cache L1 không giúp được (chênh lệch giữa C1 và C2 nằm trong khoảng lặp). Ở C3, mỗi lần ghi còn chép cả sơ đồ lên Redis; bản `v2.2-b2` được đo tốn hai lượt tới Redis cho mỗi lần ghi (ghi rồi publish), bản sau rà soát ([ADR-0005](../adr/0005-ra-soat-gia-co-sau-b3.md)) gộp còn một. Khi app đã dùng gần hết CPU, phần việc thêm đó làm throughput giảm 18%.

### 4.5 Diễn giải

- **Cache giúp nhiều nhất khi đọc CSDL đắt.** Ở W3, mỗi lần đọc sơ đồ 1 MB buộc PostgreSQL giải nén TOAST và chuyển `jsonb` sang text. Trúng L1 bỏ được cả hai, nên p50 giảm từ 19,2 xuống 5,2 ms. Ở W2, B1 đã làm đường đọc rẻ (kiểm tra quyền 4 cột, index-only), nên phần CSDL tiết kiệm được nhỏ và không hiện ra ở p95.
- **p95 của W2 do phần cache không bỏ được việc của CSDL quyết định.** Ở C2, 400 req/s, các thao tác có p95 cao nhất là tìm theo tên 26,7 ms, sửa 23,7 ms, khôi phục 22,1 ms, lưu phiên bản 19,6 ms, danh sách công khai 17,2 ms: danh sách không được cache, còn ghi thì luôn phải ghi CSDL. Các thao tác mở sơ đồ chỉ còn 5-8 ms.
- **ETag/304 chưa được đo đúng.** Chỉ 0,3% request được trả 304, vì thao tác "mở lại" của bộ đo hầu như không gửi ETag hợp lệ (mục 6.3). Lợi ích này sẽ được đo ở phiên `b3`.
- **Hai tầng trên một instance là chi phí thuần.** Đây là phép đo có chủ đích của kế hoạch (C3 "để đo riêng chi phí của Redis"). L2 chỉ trả lại phần chi phí đó khi nhiều instance dùng chung nó (B4), hoặc khi một instance vừa khởi động lại với L1 rỗng.

## 5. Đánh giá theo thuộc tính chất lượng

| ID | Mục tiêu | Kết quả | Đánh giá |
|---|---|---|---|
| QA-P1 | Sức chứa W2 (p95 ≤ 100 ms) ≥ 2 lần C0 | C0 200 → C1 800 req/s; C2, C3 ≥ 800 (bị k6 chặn) | **Đạt** (gấp 4) |
| QA-P2 | W3: SQL mỗi request giảm ≥ 50%, p95 giảm | C1: SQL −31% (2,19 → 1,52); khối CSDL −84%; p95 156 → 97 ms (lần lặp C0 không quá tải). C2: SQL −58% so với C0 | **Đạt một phần với riêng B1** (số câu lệnh giảm 31%, lượng dữ liệu giảm 84%); B1 cộng B2 đạt |
| QA-P3 | Danh sách, tìm kiếm p95 ≤ 50 ms, không đọc `data` | W2 400 req/s, C1: 7,6 / 25,7 / 15,0 ms; kế hoạch là quét index, không chạm `data` | **Đạt** |
| QA-R1 | W5 (bão đăng nhập): p95 các endpoint khác tăng ≤ 20%; chặn sau 5 lần sai mỗi email | C5: đúng 5 lần sai được kiểm tra mỗi tài khoản; p95 16 → 31 ms (+106%), không lỗi. Không có B5: p95 15 ms → 10,5 s, 0,5% lỗi | **Đạt một phần**: chặn đúng 5 lần; p95 tăng gấp đôi thay vì sụp đổ, chưa tới mức 20% (mục 9.2) |
| QA-P4 | W6 (30 yêu cầu xuất PNG sơ đồ lớn trong 10 giây): p95 các endpoint khác tăng ≤ 20%, 100% job xong | `b6`: C6 p95 +64%, 30/30 file; `b6r`: C6 +94%, C6i (1 worker SCHED_IDLE) +29% (đạt 1/2 lượt), C6w2i +84%; cả ba 30/30 file mỗi lượt. C6s đồng bộ: +2.040%, 20/30 file, app hết heap | **Đạt một phần**: mọi job hàng đợi xong, nhưng không cấu hình nào đạt ổn định ngưỡng p95 20% trên CPU dùng chung (mục 10.5, 10.7) |
| QA-ST1 | 1.000 sơ đồ × 50 phiên bản (mỗi lần sửa ~2%) kèm khôi phục, mục tiêu giảm dung lượng ≥ 50% | Kaggle WH: C6 550,7 MB → C7 468,0 MB (−15,0%), C7z 548,3 MB (−0,4%). C7 và C7z dùng lại nội dung cho 9.000 bản sao lưu. | **Không đạt.** Bản trùng chiếm 15,3% số phiên bản. Khử trùng lặp nguyên khối chỉ gộp các bản trùng hệt. [Mục 11.2](#112-dung-lượng-qa-st1) |
| QA-C1 | W4 (mỗi người sửa một phần tử khác nhau): 409 gần bằng 0, lan truyền p95 ≤ 200 ms | Phiên cuối `v2.8.1`, 3 instance: 20 người, 0% 409, lan truyền p95 47 ms; 50 người, 0% 409, p95 232 ms và tải k6 chạm 0,87 CPU. Không thấy hụt/sai thứ tự ở client; server held 14, missed/late 0. | **Đạt tại tải mục tiêu 20 người; không đạt ngưỡng độ trễ ở tải stress 50 người.** Xem mục 13.4. |
| QA-M1 | Domain không import thư viện mới; `ArchitectureTest` xanh | Xanh ở mọi commit | **Đạt** |

Số câu lệnh của W3 chỉ giảm 31% ở B1 vì mỗi lần mở sơ đồ vẫn cần một câu đọc nội dung. B1 bỏ các lần đọc thừa và lượng dữ liệu đi kèm, không bỏ được chính lần đọc đó; việc đó thuộc về B2 (cache), và cộng cả hai thì số câu lệnh giảm 58%.

## 6. Sự cố phát hiện trong phiên đo và cách đã sửa

### 6.1 Cache trả bản cũ, PUT nhận 409 sai (lỗi của B2, chỉ thấy ở C3)

Ở W2, mỗi VU chỉ sửa sơ đồ của mình và tự đếm version, nên không thể có 409. Vậy mà C3 có 6 lần 409 (4 ở lần lặp 1, 2 ở lần chạy lấy flame graph). Diễn biến, theo `app.log` và `procstat.csv`:

1. Trong 25-40 giây đầu, cả 3 CPU của hệ thống được đo bận 95-100% (JIT biên dịch, cache còn rỗng; app dùng 2,4-2,8 nhân). Các lệnh Redis chở sơ đồ tới 1,5 MB qua một kết nối dùng chung, nên vượt thời gian chờ 250 ms (tới 364 lệnh lỗi trong một lần chạy, đều trong lúc warm-up; W1 chỉ có sơ đồ nhỏ nên không có lỗi nào dù CPU cũng bão hòa).
2. Mỗi lần lỗi, cache ngừng dùng Redis **và bỏ toàn bộ L1**, dồn mọi lần đọc xuống CSDL.
3. Khi bộ theo dõi thấy Redis trả lời lại, cache dùng lại L2, nhưng chỉ 2-50 ms sau lại ngừng. Nguyên nhân: một lệnh gửi *trước* lần hồi phục báo lỗi muộn, khi luồng của nó chờ xong khóa của lần hồi phục. Chuỗi này lặp 5 lần trong 25 giây.
4. Một request đọc CSDL thấy version N, rồi một lần ghi tạo N+1, rồi L1 bị bỏ toàn bộ. Khi request đọc kia ghi vào cache, phép so "chỉ nhận bản mới hơn" không còn gì để so, nên bản N quay lại cache.
5. Lần PUT tiếp theo của VU gửi đúng version N+1. Bước kiểm tra trong `DiagramService` so với version N lấy từ cache và trả 409. Đọc lại cũng thấy N, nên lần PUT sau thua ở câu UPDATE có điều kiện: mỗi bản cũ sinh ra hai lần 409.

Dữ liệu không bao giờ sai, vì câu UPDATE có điều kiện vẫn là chốt chặn cuối. Nhưng người dùng thấy bản cũ và bị từ chối sai, tức là vi phạm cam kết "người vừa ghi luôn đọc được bản mới" của ADR-0003. Bản sửa (commit `3ea68b5`, chi tiết ở [ADR-0003](../adr/0003-cache-hai-tang-etag.md) mục 8):

- **Sàn version thay cho xóa.** Mọi chỗ trước đây bỏ một mục giờ để lại "các version dưới N đã cũ". Đó là các trường hợp: vừa ghi, instance khác báo đổi, UPDATE không khớp. Trên Redis, mục bị thay bằng một dấu chỉ có version. Mỗi lần ghi vào L1 kiểm tra sàn ngay trong `compute` của khóa. Bỏ toàn bộ L1 thì tăng một epoch, nên mục đang được ghi dở cũng vô hiệu.
- **Lỗi lệnh Redis chỉ tắt L2.** L1 chỉ bị bỏ khi mất pub/sub (heartbeat không về). Lỗi của một lệnh gửi trước lần đổi trạng thái gần nhất bị bỏ qua.
- **PUT chỉ từ chối ngay khi version gửi lên nhỏ hơn version đọc được.** Version đọc được có thể chậm hơn CSDL nhưng không bao giờ đi trước. Mọi trường hợp khác do câu UPDATE có điều kiện quyết định. Câu UPDATE không ghi `is_public` khi người sửa không phải chủ, nên một cờ công khai cũ trong cache không thể bị ghi ngược lại.
- **UPDATE không khớp đọc version hiện tại từ CSDL** (4 cột, chỉ khi có cache) và dựng sàn ở đó, cho cả cache, Redis và các instance khác.

Kiểm chứng: 22 test mới. Bốn test của `DiagramCacheTest` tái hiện đúng lỗi (đỏ trên mã cũ, xanh sau khi sửa). `TwoLevelCacheStateTest` có 9 test với Redis giả: lỗi lệnh không bỏ L1, lỗi muộn không làm hỏng lần hồi phục, mất pub/sub thì L1 làm lại từ rỗng, thay đổi trong lúc mất Redis được dựng sàn khi Redis trở lại. Đã thử gây lỗi lại (mutation) ba chỗ chính, lần nào cũng có test đỏ. Toàn bộ 611 test xanh.

### 6.2 Warm-up 60 giây chưa đủ

Ở tốc độ đến cố định, CPU app phải gần như không đổi trong pha đo. Thực tế nó giảm dần, vì JIT còn biên dịch suốt phút đầu: C1 ở 400 req/s dùng 0,93 nhân ở phút đầu của pha đo, 0,64 ở phút thứ hai, 0,56 ở phút thứ ba. Ở W2, CPU app của phần ba đầu pha đo cao hơn phần ba cuối 27-137% (C1 tới C3, cả hai mức tải).

- Ảnh hưởng: CPU và p99 trung bình cả pha đo bị đẩy lên. So sánh giữa các cấu hình trong cùng phiên vẫn công bằng ở mức thô, vì cấu hình nào cũng chịu. Riêng C3 chịu nặng hơn, vì L1 của nó bị bỏ nhiều lần trong warm-up (mục 6.1). Mục 4.2 đưa thêm số của phần ba cuối.
- Sửa (commit `7117f32`): `report.py` báo độ chênh này và cảnh báo khi vượt 25%; ma trận `b3` và `tune` warm-up 180 giây. `m0`, `b12` giữ 60 giây để lần chạy lại so được với phiên đã có. Báo cáo của phiên này được sinh lại với các kiểm tra mới (commit `a422425`, mọi con số cũ giữ nguyên).

### 6.3 Thao tác "mở lại" hầu như không gửi ETag hợp lệ

Kế hoạch định nghĩa 10% request của W2 là client mở lại sơ đồ đã có, kèm `If-None-Match`. Bộ đo lại chọn một sơ đồ ngẫu nhiên mới cho mỗi lần mở lại, và chỉ gửi ETag nếu tình cờ trùng sơ đồ VU đã mở trước đó. Kết quả chỉ 0,3% request được 304. Sửa (commit `27987bc`): mỗi VU nhớ 256 sơ đồ vừa mở cùng ETag và mở lại một trong số đó. Cấu hình không trả ETag (C0, C1) nhận đúng chuỗi request như cũ.

### 6.4 k6 là nút thắt từ khoảng 850 req/s

Với 1 vCPU, k6 dùng quá 80% CPU từ khoảng 850 req/s. Trên một máy Kaggle 4 vCPU không thể cấp thêm CPU cho k6 mà không lấy của hệ thống được đo. Vì vậy sức chứa của cấu hình có cache chỉ được báo là "ít nhất", và phiên `b3` thêm một mức tốc độ cố định 700 req/s.

## 7. B3 và đo lại C2, C3 (phiên `b3`)

### 7.1 Phiên đo

- Phiên [`20261127-152353-b3`](../../bench/results/20261127-152353-b3/report.md), 27/11/2026, 15:23 tới khoảng 19:05 UTC. Máy cùng loại với phiên `b12` (Kaggle CPU, Xeon 2,20 GHz, 4 vCPU); bố trí CPU, heap, dữ liệu như mục 2.
- Một jar (`v2.3.2`, commit `50683e5`, có bản sửa ở mục 6.1), bật tắt cache token bằng cờ:

| Cấu hình | Tham số | Ý nghĩa |
|---|---|---|
| C2 | `--diagramio.cache.mode=local --diagramio.cache.share-tokens=false` | B2, cache sơ đồ trong JVM, không cache token |
| C2b3 | `--diagramio.cache.mode=local` | C2 cộng cache token trong JVM (B3) |
| C3 | `--diagramio.cache.mode=two-level --diagramio.cache.share-tokens=false` | B2 hai tầng, không cache token |
| C3b3 | `--diagramio.cache.mode=two-level` | C3 cộng cache token trên Redis (B3) |

- W2 ở 400 và 700 req/s, sức chứa, 2 lần lặp, cộng một lần chạy lấy flame graph ở 400 req/s cho mỗi cấu hình. Warm-up 180 giây, đo 180 giây. 28 lần chạy.
- Báo cáo được sinh lại bằng `report.py` của B4 (commit B4 cùng nhánh). Mọi con số giữ nguyên. Hai thay đổi: dòng bố trí CPU (trước in "?"), và bảng p95 theo thao tác lấy mức cao nhất mà mọi cấu hình còn giữ SLO (400) thay vì mức giữa (700, nơi mọi cấu hình đều quá tải, mục 7.4).

### 7.2 Đo lại C2, C3 sau bản sửa cache

| Chỉ số (W2, 400 req/s) | C2 ở `b12` | C2 ở `b3` | C3 ở `b12` | C3 ở `b3` |
|---|---|---|---|---|
| p95 / p99 (ms) | 13,7 / 40,3 | 12,9 / 55,8 | 17,2 / 74,5 | 14,0 / 41,6 |
| CPU app (cả pha đo; `b12`: 1/3 cuối) | 0,78 (0,59) | 0,58 | 0,96 (0,68) | 0,68 |
| Server trung bình (ms) | 3,20 | 2,93 | 3,95 | 3,33 |
| Trúng cache | L1 80% | L1 84% | L1 79%, L2 15% | L1 83%, L2 35% |
| 304 | 0,3% | 2,6% | 0,3% | 2,9% |
| Lần 409 | 0 | 0 | 6 (sai) | 0 |

Hai phiên chạy trên hai máy ảo khác nhau, nên cột `b12` chỉ để đối chiếu, không để tính phần trăm cải thiện. Ba điều so được:

- **Không còn 409 sai.** Hoàn cảnh gây lỗi ở `b12` vẫn xảy ra: lúc warm-up, cả 3 CPU bão hòa và các lệnh Redis chở sơ đồ lớn hết thời gian chờ (71-268 lệnh mỗi lần chạy, ở cả 10 lần chạy tốc độ cố định có Redis; 0 lệnh trong pha đo). Với bản sửa, cache không còn trả bản cũ: không lần chạy nào có 409, và L1 vẫn trúng 83%.
- **Warm-up 180 giây đủ ở 400 req/s.** CPU app ở phần ba đầu và phần ba cuối pha đo chênh nhau dưới 25% ở mọi lần chạy 400 req/s, trừ một lần (`C2b3_w2_fixed400_r2`, 34%, trùng lúc máy ảo bị chiếm CPU, mục 7.3). CPU app cả pha đo bằng mức của phần ba cuối ở `b12`.
- **Hai tầng trên một instance vẫn là chi phí thuần, đúng như `b12`.** C3 so với C2 trong cùng phiên: CPU app +17% (0,68 so với 0,58), thời gian phía server +14%. L2 trúng 35% số lần trượt L1 nhưng chỉ bớt được 0,02 câu SQL mỗi request (0,82 so với 0,84): trên một instance, Redis chỉ có ích với những sơ đồ L1 đã bỏ ra (hết chỗ, hoặc quá 10 phút thời gian sống của L1).

Mở lại sơ đồ kèm ETag (mục 6.3) giờ được đo thật: 2,5-3,0% số request nhận 304, tức khoảng một phần tư số lần mở lại.

### 7.3 Cache token (B3): C2 → C2b3, C3 → C3b3

W2, 400 req/s, trung vị (min-max) của 2 lần lặp:

| Cấu hình | p50 (ms) | p95 (ms) | p99 (ms) | CPU app | CPU PostgreSQL | CPU k6 | Server trung bình (ms) | SQL/request | Transaction/request | Trúng cache |
|---|---|---|---|---|---|---|---|---|---|---|
| C2 | 2,1 | 12,9 (12,4-13,4) | 55,8 | 0,58 | 0,45 | 0,41 | 2,93 | 0,84 | 0,75 | L1 84% |
| C2b3 | 2,7 | 45,6 (19,1-72,1) | 470 (148-792) | 0,71 | 0,49 | 0,47 | 3,87 | **0,68** | **0,59** | L1 84%, token 80% |
| C3 | 2,3 | 14,0 | 41,6 | 0,68 | 0,46 | 0,42 | 3,33 | 0,82 | 0,73 | L1 83%, L2 35% |
| C3b3 | 2,5 | 16,5 | 64,8 | 0,71 | 0,45 | 0,44 | 3,49 | **0,66** | **0,57** | L1 83%, L2 34%, token 80% |

**Phần đo được chắc chắn: việc của CSDL.** Mỗi request qua link (22% số request của W2) trước đây tốn một câu tra `diagram_shares`. Với cache token, số câu SQL mỗi request giảm 19% (C2 → C2b3) và 20% (C3 → C3b3), số transaction giảm 21% và 22%. Kết quả giống nhau ở mọi lần lặp và mọi mức tải. Tỉ lệ trúng 80% (tính cả cache âm): mỗi token được nạp một lần rồi dùng lại tới khi hết 5 phút. Khi trúng cache, đường đọc qua link không chạy câu SQL nào (`ShareTokenCacheE2eTest`), đúng chỉ tiêu "từ 2 câu xuống 0" của kế hoạch.

**Đường qua link nhanh hơn ở một instance, không đổi ở hai tầng.** p50 của `share_open` và `share_header` (mở link, đọc kèm `X-Share-Token`):

| | C2 | C2b3 | C3 | C3b3 |
|---|---|---|---|---|
| Lần lặp 1 | 2,0 / 2,0 | **1,1 / 1,2** | 2,1 / 2,1 | 2,1 / 2,2 |
| Lần lặp 2 | 2,0 / 2,1 | 2,1 / 2,1 | 2,2 / 2,3 | 2,1 / 2,1 |

Ở lần lặp không bị nhiễu, cache trong JVM giảm p50 gần một nửa. Ở chế độ hai tầng, mỗi lần tra token là một lượt Redis (một script Lua) thay cho một câu SQL, tốn gần như bằng nhau. Đây là đánh đổi đã chọn ở [ADR-0004](../adr/0004-cache-token-chia-se.md): ở nhiều instance, token chỉ nằm trên Redis để thu hồi có hiệu lực ngay ở mọi instance. Lợi ích là bớt việc cho PostgreSQL (nút thắt chung khi thêm instance), không phải độ trễ.

**Phần không kết luận được: CPU app và p95.** Theo bảng, C2b3 và C3b3 có p95, p99 và CPU app cao hơn, ở mọi thao tác, kể cả các thao tác không dùng token. Phân tích kỹ cho thấy chênh lệch này chủ yếu đến từ máy ảo, không phải từ cache token:

1. **Máy chậm đi đúng lúc chạy C2b3.** k6 làm cùng một việc ở mọi lần chạy (cùng tốc độ, cùng script), vậy mà CPU của k6 cho mỗi request tăng 9%, 24% và 9% ở ba lần chạy C2b3 (hai lần lặp và lần lấy flame graph) so với lần chạy C2 ngay trước. CPU PostgreSQL cũng tăng dù C2b3 gửi ít câu SQL hơn. Hai trong ba lần đó có steal (máy ảo bị chiếm CPU) tới 10,6% và 4,6% trong những khoảng 15 giây, trong khi ở mọi lần chạy khác không quá 1,9%. Ở `C2b3_w2_fixed400_r2` (p99 792 ms), phía server không có request nào quá 0,5 giây trong cả pha đo, nên đuôi đó nằm ngoài thời gian app xử lý: trong hàng đợi kết nối, hoặc ở chính k6 khi CPU của nó bị chiếm.
2. **Chỉ xét các khoảng 10 giây "yên"** (steal dưới 1%, CPU k6 không vọt lên). Thời gian xử lý phía server gần như bằng nhau: C2 2,95 ms, C2b3 3,01 ms, C3 3,28 ms, C3b3 3,42 ms. CPU app vẫn cao hơn 7% (C2b3) và 9% (C3b3). Lần lặp 2 của C2b3 không có khoảng yên nào.
3. **Ở các lần đo sức chứa**, nơi CPU k6 cho mỗi request bằng nhau giữa các cấu hình, C2b3 lại dùng *ít* CPU app cho mỗi request hơn C2 7% (1,72 so với 1,86 ms). C3b3 bằng C3.
4. **Mã và flame graph không chỉ ra chi phí nào.** Khóa của `LocalShareTokenStore` chỉ bao bước ghi, không bao lần đọc CSDL. Trên flame graph, phần xác thực link rẻ đi: `ShareService` từ 7,6% xuống 3,7% số mẫu, adapter `diagram_shares` từ 7,3% xuống 2,9%. Phần mẫu tăng thêm rải đều trên Tomcat, Spring, Jackson và kernel, đúng kiểu "cùng việc nhưng CPU chậm hơn". Ở C3b3 có thêm phần của Lettuce (+2,4 điểm) cho lượt Redis.

Kết luận: cache token bớt được 20% số câu lệnh của CSDL. Trên máy này, nó không làm giảm, cũng không làm tăng CPU app một cách đo được: chênh lệch nằm trong khoảng −7% đến +9% tùy lát cắt, cùng cỡ với nhiễu của máy ảo. Cờ `diagramio.cache.share-tokens` giữ bật mặc định. Phiên `b4` chạy mọi cấu hình với cache token bật.

**Sức chứa** (p95 ≤ 100 ms): C2 700, C2b3 700, C3 700, C3b3 750 req/s (700 và 800 ở hai lần lặp). Chênh lệch không quá một bậc 100 req/s. Ở các bậc 700-800 req/s, k6 dùng 0,81-0,88 nhân, sát giới hạn 0,8 của nó (mục 6.4). Sức chứa của C2 thấp hơn 800 của phiên `b12`. Hai phiên chạy trên hai máy ảo khác nhau, và script W2 mới (vòng 256 sơ đồ mở lại) tốn CPU k6 hơn một chút (0,41 so với 0,39 nhân ở 400 req/s). Vì vậy chỉ so các cấu hình trong cùng phiên.

QA-SEC1 (thu hồi ở instance A, request đầu tiên ở instance B bị từ chối, 100%) được kiểm bằng test E2E hai instance thật (`TwoInstanceCacheE2eTest`), không cần phép đo tải: **đạt**.

### 7.4 Mức 700 req/s không đo được: JVM nguội nhận ngay toàn bộ tải

Cả 8 lần chạy 700 req/s đều có p95 trên 1 giây. Nguyên nhân là cách bơm tải, không phải sức chứa: tốc độ cố định bắt đầu ngay ở 700 req/s khi JVM còn nguội (JIT chưa biên dịch, cache rỗng). App dùng hết 3 CPU, request xếp hàng, và hàng đợi cần nhiều phút mới tan:

- C2, C2b3 hết quá tải sau 200-270 giây kể từ lúc bắt đầu, tức 20-90 giây vào pha đo. Ở phút cuối, cả bốn lần chạy phục vụ đủ 700 req/s với 5,0-6,5 ms phía server và 0,9-1,06 nhân app.
- C3, C3b3 cần 330-340 giây, một lần không hết quá tải trong cả lần chạy. Ở hai tầng, một request tốn nhiều CPU hơn, nên khi máy đã bão hòa thì hàng đợi tan chậm hơn.

Các lần đo sức chứa tăng tải từ 100 req/s theo bậc. Ở đó, cả bốn cấu hình đều giữ SLO ở bậc 700 req/s. Như vậy hệ thống đã ấm chịu được 700 req/s, chỉ JVM nguội là không. Ở 400 req/s, khởi động nguội cũng để lại dấu vết: 731-2.133 iteration bị k6 bỏ trong phút đầu (thiếu VU vì độ trễ vọt lên).

Sửa bộ đo: chế độ tốc độ cố định có thêm `WARMUP_RAMP`, tăng tuyến tính từ 50 req/s lên mức yêu cầu trong những giây đầu warm-up rồi giữ nguyên tới hết pha đo ([ADR-0001](../adr/0001-phuong-phap-do.md)). Ma trận `b4` dùng 90 giây tăng dần trong 180 giây warm-up. `m0`, `b12`, `b3` giữ cách cũ (`WARMUP_RAMP=0`) để chạy lại vẫn so được.

## 8. B4: nhiều instance sau Nginx (phiên `b4`)

### 8.1 Phiên đo

- Phiên [`20261128-050730-b4`](../../bench/results/20261128-050730-b4/report.md), 28/11/2026, 05:07 tới 08:49 UTC (3,7 giờ). Máy như mục 2; Nginx 1.30.8 (nginx.org) chạy trên 3 CPU của hệ thống được đo, cùng app, PostgreSQL và Redis.
- Một jar (`v2.4-b4`, commit `3cc4ee2`), mọi cấu hình là `two-level` và có cache token. Tổng số kết nối CSDL giữ 12 và tổng heap giữ 2 GB, chia đều cho các instance:

| Cấu hình | Instance | Heap mỗi instance | Pool mỗi instance |
|---|---|---|---|
| C3 | 1, nghe thẳng cổng API | 2 GB | 12 |
| C4x1 | 1, sau Nginx | 2 GB | 12 |
| C4x2 | 2, sau Nginx | 1 GB | 6 |
| C4x3 | 3, sau Nginx | 682 MB | 4 |

- W2 ở 400 và 700 req/s (tốc độ tăng dần trong 90 giây đầu warm-up, mục 7.4), sức chứa; W7 và W7r ở C4x3. Mỗi phép đo 2 lần, 28 lần chạy.
- Báo cáo được sinh lại bằng `report.py` mới. Mọi con số giữ nguyên; phần sự cố đổi cách tính hồi phục (mục 8.3), thêm thời gian khởi động từng instance và biểu đồ CPU từng instance.

### 8.2 Mở rộng trên một máy (QA-S1)

| Cấu hình | Sức chứa (req/s, 2 lần lặp) | p95 / p99 ở 400 req/s (ms) | CPU app / Nginx / PostgreSQL ở 400 req/s | GC (ms/giây) | Trúng L1 / L2 | Heap dùng tối đa |
|---|---|---|---|---|---|---|
| C3 | 800, 800 | 11,9 / 41,2 | 0,58 / – / 0,39 | 2,3 | 86% / 26% | 1,7 / 2 GB |
| C4x1 | 800, 700 | 15,7 / 53,9 | 0,58 / 0,10 / 0,40 | 2,6 | 85% / 27% | 1,8 / 2 GB |
| C4x2 | 700, 300 | 15,9 / 53,6 | 0,80 / 0,10 / 0,37 | 5,7 | 77% / 55% | 1,0 / 1,0 GB (đầy) |
| C4x3 | 600, 700 | 22,4 / 79,5 | 0,98 / 0,11 / 0,38 | 12,9 | 70% / 65% | 0,68 / 0,68 GB (đầy) |

- **Nginx** (C3 → C4x1) tốn 0,10 nhân ở 400 req/s, bằng 17% CPU của app. Phía app, mọi endpoint giữ nguyên thời gian xử lý, trừ PUT: 9,1 → 16,1 ms, vì app đứng chờ body (mục 8.4). Chính lỗi này đẩy p99 lên 54 ms.
- **Thêm instance trên cùng 3 CPU làm mọi thứ đắt hơn.** Cùng 400 req/s, CPU app tăng 38% (2 instance) và 69% (3 instance). Mỗi JVM có JIT, GC, luồng riêng. Mỗi L1 chỉ còn một phần heap mà vẫn phải giữ cùng tập sơ đồ nóng, nên trúng ít hơn (86% → 70%). L2 bù một phần (trúng 26% → 65% số lần trượt L1), nên số câu SQL mỗi request không đổi (0,64-0,65).
- **Heap chia nhỏ là phần tệ nhất.** Ở 1 GB và 682 MB, heap đầy, GC tăng 2,4-5,5 lần, G1 thất bại khi chép đối tượng và phải Full GC. Một lần đo sức chứa C4x2 hỏng ngay bậc 400 req/s: pause 0,2-0,65 giây làm lệnh Redis hết thời gian chờ, và Nginx không kết nối được tới instance trong 1 giây nên tạm bỏ nó (cảnh báo "upstream timed out while connecting").
- **700 req/s đo được nhờ warm-up tăng dần** (phiên `b3` sụp cả 8 lần): C3 p95 117 ms, C4x1 137 ms, C4x2 271 ms. C4x3 quá tải (605 req/s, p95 5 giây, GC 365 ms mỗi giây, 600/600 luồng Tomcat bận).
- **Đánh giá QA-S1** ("throughput không giảm; giải thích được trần CPU"): **không đạt trên một máy, và giải thích được.** Trần là 3 CPU của máy. Kế hoạch đã nói trước điều này: thêm instance không tạo thêm CPU, chỉ thêm chi phí. Tầng dùng chung còn rất xa giới hạn: ở 400 req/s, PostgreSQL dùng 0,37-0,42 nhân, Redis 0,04-0,05. Khi mỗi instance chạy trên máy riêng, giới hạn chuyển sang PostgreSQL. Phép đo này không chứng minh được con số đó, vì không có máy thứ hai.

### 8.3 Sẵn sàng (QA-A1): W7 và W7r

C4x3, 400 req/s, số liệu phía Nginx từng giây. Giây xấu: có lỗi 5xx, hoặc p99 của giây đó vượt cả 100 ms lẫn 2 lần p99 trước sự cố. Ổn định lại: tới đầu đoạn 10 giây liền không có giây xấu nào.

| Lần chạy | Request lỗi | Gửi lại | Ổn định lại | Khởi động dưới tải (s) | p99 lớn nhất |
|---|---|---|---|---|---|
| W7, lần 1 | 1 (POST đang chạy khi bị kill) | 33 | sau 1 giây | 35 | 817 ms (lúc bật lại) |
| W7, lần 2 | 1 (POST) | 30 | sau 1 giây | 31 | 392 ms (lúc nhận lại traffic) |
| W7r, lần 1 | 0; 18 request k6 hết 60 giây chờ | 0 | chưa, trong pha đo | 31, 69, 125 | 12,6 giây |
| W7r, lần 2 | 0 | 0 | chưa, trong pha đo | 37, 60, 87 | 1,4 giây |

- **W7 đạt QA-A1** (lỗi < 1%, hồi phục < 10 giây). Instance chết thì Nginx chuyển các request kế tiếp sang hai instance còn lại (lỗi kết nối, gửi lại). Chỉ request POST đang chạy trên instance đó bị mất. Hai instance còn lại gánh 200 req/s mỗi instance mà không vượt ngưỡng, trừ vài giây lẻ do GC; những giây lẻ như vậy cũng có ở C4x3 khi không có sự cố. Báo cáo gốc của phiên tính "hồi phục 46 giây" (tới giây xấu cuối cùng trước khi bật lại) chính vì những giây lẻ đó, nên `report.py` đổi sang cách tính trên.
- **Bật lại instance cũng có giá.** JVM khởi động dưới tải mất 31-35 giây và lấy CPU của hai instance đang phục vụ (p99 817 ms ở lần 1). Khi nó nhận lại traffic, p99 lên 392-521 ms trong 1-2 giây, vì JIT còn nguội.
- **W7r không mất request nào, nhưng độ trễ hỏng nặng.** Biểu đồ CPU từng instance cho thấy nguyên nhân. JVM vừa khởi động dùng 1-1,5 nhân trong 1-2 phút (lúc ổn định khoảng 0,35 nhân). Bộ đo chỉ chờ 5 giây rồi tắt instance kế tiếp, nên ba lần làm ấm chồng lên nhau: 3 CPU bận 100% suốt 210 giây. Instance thứ ba chỉ được 0,15-0,35 nhân, khởi động mất 125 giây, và request xếp hàng tới 12,6 giây.

![W7, lần 1](../../bench/results/20261128-050730-b4/charts/incident_C4x3_w7_fixed400_r1.png)
![W7r, lần 1](../../bench/results/20261128-050730-b4/charts/incident_C4x3_w7r_fixed400_r1.png)

### 8.4 Ba chỗ phải sửa và cách đã sửa

1. **PUT qua Nginx chậm thêm 40 ms** (lỗi cấu hình của B4).
   - Bằng chứng: phân bố thời gian của PUT qua Nginx có hai đỉnh. Phần lớn dưới 10 ms, còn 17-20% rơi đúng vào 40-59 ms. Nginx ghi cảnh báo "a client request body is buffered to a temporary file" 1.926 lần trong một lần chạy C4x1: đó là các PUT có body trên 16 KB (sơ đồ 50 KB chiếm 18% bộ dữ liệu).
   - Cơ chế: body ra file tạm thì tới app bằng một lần ghi thứ hai, sau header. Nginx chỉ bật `TCP_NODELAY` cho kết nối tới app khi không đệm body, nên lần ghi đó chờ app ACK phần đầu (Nagle). App lại hoãn ACK tới 40 ms vì còn chờ body (delayed ACK).
   - Sửa: `client_body_buffer_size 4m` trong `deploy/nginx/server.conf` (dùng chung cho compose, Kaggle, test). Mọi body app nhận được nằm trong bộ nhớ và đi cùng header trong một lần ghi.
   - Kiểm chứng: thử A/B trong container Ubuntu 24.04 (Nginx 1.30.8, 150 req/s, cùng dữ liệu, chạy nối tiếp). Với bộ đệm 16 KB: 220 cảnh báo file tạm, 19% số PUT từ 40 ms trở lên, p95 của PUT 87,8 ms, p99 chung 69,5 ms. Với 4 MB: không cảnh báo nào, p95 của PUT 11,0 ms, p99 chung 12,4 ms, ngang app nghe thẳng ở cùng lượt thử (24,2 và 20,8 ms). Số trên máy dev chỉ để kiểm chứng; số trên Kaggle ở mục 9.5 (phiên `b5`). `NginxFailoverE2eTest` kiểm tra một PUT 1 MB không bị ghi ra file tạm (bỏ dòng cấu hình thì test đỏ).
2. **Khởi động lại cuốn chiếu phải chờ JVM ấm.** `deploy/rolling-restart.sh` chờ `SETTLE_SECONDS` (mặc định 60) sau khi một bản sao sẵn sàng rồi mới tắt bản sao kế tiếp; W7r trong bộ đo chờ `ROLL_SETTLE` (60) như vậy. Với 3 instance, một lượt mất khoảng 4-5 phút thay vì 2,5 phút. Đổi lại, mỗi lúc chỉ có một JVM làm ấm.
3. **Mỗi instance cần heap riêng đủ lớn.** `docker-compose.scale.yml` đặt mặc định 2 GB RAM mỗi bản sao (heap 1,5 GB), thay cho 1 GB. Bộ đo có `HEAP_<cấu hình>`: `split` chia đều như `b4`, hoặc một kích thước cho mỗi instance. Cache trong JVM có thể chiếm tới 35% một heap nhỏ (25% cho sơ đồ, 10% cho phiên bản), còn sơ đồ 0,5-1,5 MB là đối tượng "humongous" của G1, nên heap dưới 1 GB không đủ khi có tải.

Báo cáo của bộ đo cũng được sửa. "Ổn định lại" thay cho "hồi phục tới giây xấu cuối cùng"; có thêm thời gian khởi động từng instance và hàng CPU từng instance trong biểu đồ sự cố.

### 8.5 Kiểm lại ba chỗ sửa

Ma trận `b4r` (tag `v2.4.1`) dựng sẵn để đo lại cả ba chỗ sửa nhưng không chạy riêng:
- Chỗ sửa 1 (body trong bộ nhớ Nginx) được kiểm lại ở phiên `b5`, vì cấu hình C4x1 của phiên đó trùng với C4x1 của `b4` (mục 9.5): không còn cảnh báo file tạm nào, p99 từ 54 xuống 35-44 ms.
- Chỗ sửa 2 (chờ JVM ấm) và 3 (heap riêng) được kiểm tra ở W7r cuối trên 3 instance, mỗi heap 2 GiB và thời gian settle 60 giây. Không mất request, nhưng phép đo không đạt tiêu chí ổn định lại trước khi hết cửa sổ; xem mục 13.3. GC không ghi nhận Full GC/evacuation failure. Do k6 và Redis đều có cảnh báo trong pha đo, dữ liệu chưa đủ để khẳng định cấu hình restart đạt SLO.

## 9. B5: bảo vệ phần đăng nhập (phiên `b5`)

### 9.1 Phiên đo

Phiên [`20261201-131556-b5`](../../bench/results/20261201-131556-b5/report.md), Kaggle CPU, 01/12/2026, cùng loại máy với các phiên trước (Intel Xeon 2,20 GHz, 4 vCPU, steal dưới 0,3%). Tag `v2.5-b5` (commit `be7ad0d`), 10 lần chạy trong khoảng 1,3 giờ. Ba cấu hình, đều là một instance sau Nginx, cache `two-level`, heap 2 GB (bulkhead là của một JVM: nhiều instance trên cùng máy thì trần nhân lên, [ADR-0007](../adr/0007-bao-ve-dang-nhap.md)):
- C4x1: cờ B5 tắt (`diagramio.rate-limit.enabled=false`, `diagramio.auth.hashing.bulkhead=false`), tức là hành vi trước B5;
- C5: giới hạn tần suất thật, bulkhead mặc định (một nửa số CPU: 1 phép băm cùng lúc trên 3 CPU của hệ thống được đo);
- C5n2: như C5, bulkhead 2 (số CPU − 1, công thức của kế hoạch).

W5 là W2 400 req/s cộng một cơn bão 100 lần đăng nhập mỗi giây từ giây 60 tới giây 120 của pha đo. Bão gồm 40% dò mật khẩu từ 4 địa chỉ (stuffing), 30% dò mật khẩu của 20 tài khoản, mỗi lần một địa chỉ khác (spray), 30% người dùng thật cùng đăng nhập. Mỗi phép đo 2 lần.

Kiểm tra tính hợp lệ cảnh báo mấy điều, không điều nào là lỗi của bộ đo:
- C4x1 ở W5: 122-152 lệnh Redis hết thời gian chờ và k6 dùng tới 0,86 CPU ở một lần lặp. Đây là hệ quả của sụp đổ: CPU hệ thống được đo bận 97%, k6 dùng hết 1.400 VU cho phép và gần như tất cả đang chờ response.
- C5 r1 (cả W2 lẫn W5): một đợt chậm ngắn lúc chưa có bão (mục 9.4).

### 9.2 W5: các endpoint khác trong lúc bão (QA-R1)

p95 của W2 (không tính các lần đăng nhập của bão), trung vị hai lần lặp. "Trước" và "trong" là trung vị p95 của các ô 10 giây trong cửa sổ 60 giây: một đỉnh ngắn không liên quan (C5 r1, mục 9.4) đẩy p95 của cả cửa sổ trước bão lên 41 ms và làm phép so lệch. p95 của cả cửa sổ có trong [báo cáo](../../bench/results/20261201-131556-b5/report.md).

| Cấu hình | p95 trước bão | p95 trong bão | p95 sau bão | Lỗi W2 trong bão | Request W2 không gửi được | CPU bận trước → trong bão |
|---|---|---|---|---|---|---|
| C4x1 (không B5) | 14,6 ms | **10.478 ms** | 3.822 ms | 0,51% | 20.386 | 46% → 97% |
| C5 (bulkhead 1) | 15,7 ms | **31,3 ms** (30,4-32,3) | 12,2 ms | 0 | 128 | 49% → 82% |
| C5n2 (bulkhead 2) | 14,2 ms | **45,4 ms** (29,4-61,5) | 19,8 ms | 0 | 636 | 46% → 96% |

![W5: p95 của W2 theo từng 10 giây](../../bench/results/20261201-131556-b5/charts/storm_w5.png)

- **Không có B5, hệ thống sụp.** App dành 2,7 nhân cho BCrypt: trung bình 147 phép băm chạy cùng lúc (tối đa 172), gần hết 200 luồng Tomcat. Request của W2 xếp hàng sau chúng nên PostgreSQL gần như ngồi không (0,42 → 0,11 nhân), còn Redis bị đói CPU nên lệnh hết thời gian chờ. p95 của W2 lên 7,8-11,7 giây suốt cơn bão, còn 9,7 giây ở 10 giây đầu sau bão và 2,3-2,8 giây ở 10 giây kế tiếp, rồi mới về 10-25 ms. Đăng nhập mất 17,8 giây (p95). Máy tạo tải chỉ gửi được khoảng 1.830 trong 6.000 lần đăng nhập của bão: khoảng 24 lần đăng nhập mỗi giây đã đủ chiếm hết 3 CPU.
- **Có B5, không sụp.** p95 của W2 trong bão khoảng 31 ms (ô xấu nhất 67 ms, ngay 10 giây đầu bão khi hàng chờ của bulkhead mới đầy), không lỗi, và về bình thường ngay ô đầu tiên sau bão. CPU hệ thống được đo bận 82%: đúng một nhân cho BCrypt, khoảng 8,4 phép băm mỗi giây (khoảng 119 ms một lần trên máy này).
- **Mức "tăng không quá 20%" chưa đạt:** p95 tăng khoảng gấp đôi (+106%, hai lần lặp +71% và +142%). Nguyên nhân là một trong ba CPU của hệ thống được đo dành cho băm mật khẩu, độ bận tăng từ 49% lên 82%, và ở mức bận đó thời gian chờ CPU kéo dài đuôi phân bố. Bulkhead theo số phép băm cùng lúc không xuống dưới 1 được. Muốn giữ +20% trên máy này, phần băm phải nhỏ hơn hẳn một nhân (cỡ 0,3 nhân, tức 2-3 lần đăng nhập mỗi giây mỗi instance). Hướng làm được ghi ở [ADR-0007](../adr/0007-bao-ve-dang-nhap.md): giới hạn tốc độ băm thay vì số phép băm cùng lúc, hoặc tách năng lực đăng nhập ra instance riêng. Khi mỗi instance có máy riêng và PostgreSQL ở máy khác, một nhân là phần nhỏ hơn nhiều so với ở đây.
- **Bulkhead 2 nghiêng về đăng nhập.** Đăng nhập thật qua được 35% thay vì 21% (12,9 thay vì 8,4 phép băm mỗi giây), nhưng CPU bận 96% và p95 của W2 lên 45 ms (có ô 138 ms). Mặc định một nửa số CPU (1 trên 3 CPU) giữ các endpoint khác tốt hơn; công thức số CPU − 1 của kế hoạch nhường quá nhiều cho đăng nhập trên máy nhỏ.

### 9.3 Các lần đăng nhập của cơn bão

Tổng mỗi lần chạy (trung vị). 401 là mật khẩu đã được kiểm tra (tốn một phép băm), 429 bị giới hạn tần suất chặn trước khi băm, 503 là bulkhead đầy (chờ quá 1 giây, kèm `Retry-After: 1`).

| Cấu hình | Loại | Số lần | 200 | 401 | 429 | 503 |
|---|---|---|---|---|---|---|
| C4x1 | dò từ 4 địa chỉ | 734 | 0 | 732 | 0 | 0 |
| C4x1 | dò 20 tài khoản | 536 | 0 | 536 | 0 | 0 |
| C4x1 | đăng nhập thật | 560 | 559 | 0 | 0 | 0 |
| C5 | dò từ 4 địa chỉ | 2.396 | 0 | 22 | 2.240 | 134 |
| C5 | dò 20 tài khoản | 1.804 | 0 | 100 | 1.076 | 628 |
| C5 | đăng nhập thật | 1.791 | 384 | 0 | 0 | 1.406 |
| C5n2 | dò từ 4 địa chỉ | 2.381 | 0 | 40 | 2.225 | 116 |
| C5n2 | dò 20 tài khoản | 1.818 | 0 | 100 | 1.394 | 324 |
| C5n2 | đăng nhập thật | 1.798 | 634 | 0 | 0 | 1.165 |

- **Giới hạn theo email chặn đúng sau 5 lần** (QA-R1): 100 lần sai được kiểm tra cho 20 tài khoản, ở cả hai lần lặp của C5 lẫn C5n2. Không có B5, mỗi tài khoản bị thử 26,8 lần trong một phút, và chỉ ít vậy vì máy chủ trả lời chậm.
- **Giới hạn theo địa chỉ chặn 94% lượt dò từ ít địa chỉ** trước khi băm. Số lần được qua (22 lần kiểm tra cộng 134 lần 503, khoảng 156) khớp với 4 địa chỉ × (20 lần ban đầu + 20 lần nạp lại trong 60 giây).
- **Đăng nhập thật trả giá**: 21% thành công trong bão (p95 1,19 giây), 79% nhận 503 sau khi chờ 1 giây. Thiết kế chủ ý như vậy: năng lực băm của một instance có trần (khoảng 8 lần mỗi giây trên máy này), client gặp 503 thì thử lại theo `Retry-After`. Các lần 503 không bị tính là đăng nhập sai.
- Các trường hợp 429 trả về ngay, không tốn phép băm hay truy vấn nào. p95 của nhóm dò nằm quanh 1 giây là do vài phần trăm lượt qua được giới hạn rồi phải chờ bulkhead.

### 9.4 Chi phí khi không có bão (W2 400 req/s)

| Cấu hình | p95 | p99 | CPU app | SQL/request |
|---|---|---|---|---|
| C4x1 | 13,5 ms (12,6-14,5) | 39,4 ms | 0,66 nhân | 0,65 |
| C5, lần lặp 2 | 13,0 ms | 39,3 ms | 0,67 nhân | 0,65 |
| C5, lần lặp 1 | 32,9 ms | 259,8 ms | 0,75 nhân | 0,65 |

B5 không tốn gì đo được khi không có bão: lần lặp 2 của C5 trùng C4x1. Hai cấu hình chạy cùng một jar. Trong pha đo của W2 không có lần đăng nhập nào, và filter giới hạn chỉ xét ba đường dẫn đăng nhập, đăng ký, refresh.

Lần lặp 1 của C5 có một đợt chậm trong khoảng 10 giây đầu pha đo: CPU app (1,2-1,4 nhân) và PostgreSQL (0,7-0,9 nhân) cùng gấp đôi bình thường, p50 lên tới 136 ms, 1.025 request không gửi được, rồi tự hết. Lần W5 r1 của C5 cũng có một đợt như vậy ở giây 16-20, trước bão. Không có lần đăng nhập nào lúc đó, nên đây không phải chi phí của B5. Nguyên nhân chưa xác định được: GC dừng lâu nhất 68 ms, steal dưới 0,3%, không có checkpoint; autovacuum của bảng `diagrams` chạy một lần trong mọi lần chạy nhưng không ghi lại thời điểm.

### 9.5 Kiểm lại chỗ sửa Nginx của B4

C4x1 của phiên này trùng cấu hình C4x1 của `b4` (một instance sau Nginx, cache hai tầng, pool 12, heap 2 GB), chỉ khác bản sửa `client_body_buffer_size 4m` (mục 8.4) và mã B5 đang tắt.

| | Cảnh báo "client request body is buffered" mỗi lần chạy | W2 400 req/s: p95 | p99 |
|---|---|---|---|
| `b4`, C4x1 | 1.926-3.385 | 15,5-15,8 ms | 53,9-54,0 ms |
| `b5`, C4x1 | **0** (cả 10 lần chạy của phiên) | 12,6-14,5 ms | **34,6-44,3 ms** |
| `b4`, C3 (app nghe thẳng, để so) | – | 10,8-13,0 ms | 34,5-47,9 ms |

Bậc 40 ms của PUT qua Nginx đã biến mất; p99 sau Nginx về ngang app nghe thẳng. Hai phiên khác ngày nhưng cùng loại máy, nên so mức độ là hợp lý; con số chính xác chỉ so trong một phiên.

## 10. B6: xuất sơ đồ qua hàng đợi (phiên `b6`)

### 10.1 Phiên đo

Phiên [`20261205-132054-b6`](../../bench/results/20261205-132054-b6/report.md), Kaggle CPU, 05/12/2026, cùng loại máy với các phiên trước (Intel Xeon 2,20 GHz, 4 vCPU, steal dưới 0,05%). Tag `v2.6-b6` (commit `dd84ae8`), 8 lần chạy trong khoảng 1,1 giờ. Ba cấu hình, đều là một instance sau Nginx, cache `two-level`, heap 2 GB:
- C6s: xuất đồng bộ, vẽ ngay trong request (`diagramio.export.mode=sync`), tức là cách làm khi chưa có hàng đợi;
- C6: hàng đợi, 1 worker;
- C6w2: hàng đợi, 2 worker (competing consumers).

Worker là tiến trình riêng (cùng jar, profile `worker`, heap 1 GB, 1 luồng vẽ), chạy trên cùng 3 CPU của hệ thống được đo với `nice 10`. W6 là W2 400 req/s cộng 30 yêu cầu xuất PNG sơ đồ cỡ L (trung vị 1,07 MB JSON, file PNG trung vị 1,3 MB) rải trong 10 giây từ giây 60 của pha đo; mỗi yêu cầu là một sơ đồ khác nhau do chính chủ xuất. W6k (chỉ ở C6w2) giết worker 1 bằng `kill -9` 5 giây sau khi đợt xuất bắt đầu. Cửa sổ "trong" kéo 60 giây để gồm cả lúc worker còn vẽ. Mỗi phép đo 2 lần.

Kiểm tra tính hợp lệ của bản báo cáo sinh trên Kaggle cảnh báo "1 yêu cầu xuất không gửi được (thiếu VU)" ở cả hai lần chạy của C6s. Đây là cảnh báo sai: cả 30 yêu cầu đều đã gửi; lần lặp bị bỏ là lần thứ 31 mà k6 bắt đầu ở đúng cuối 10 giây (lần đó không gửi gì) trong lúc cả 30 VU còn chờ vẽ. Báo cáo đã sinh lại sau khi sửa `report.py` (so số yêu cầu đã gửi với số dự định) và `exports.js` (kịch bản dừng trước lần lặp thừa); các con số khác không đổi.

### 10.2 Các endpoint khác trong đợt xuất (QA-P4)

p95 của W2 (không tính request của đợt xuất), trung vị hai lần lặp, khoảng min-max trong ngoặc. "Theo ô" là trung vị p95 của các ô 10 giây, ít nhạy với một đỉnh ngắn.

| Cấu hình | p95 trước | p95 trong đợt xuất | p95 sau | Tăng (theo ô) | Request W2 không gửi được | Có file | CPU bận trước → trong |
|---|---|---|---|---|---|---|---|
| C6s (đồng bộ) | 11,4 ms | **238,3 ms** (131,9-344,7) | 10,8 ms | +2.040% (+1.054%) | 174 (73-274) | **20/30** (17-24) | 38% → 80% |
| C6 (1 worker) | 11,0 ms | **17,9 ms** (17,3-18,5) | 10,8 ms | +64% (+69%) | 0 | **30/30** | 38% → 64% |
| C6w2 (2 worker) | 12,2 ms | **24,5 ms** (20,4-28,6) | 9,9 ms | +100% (+107%) | 162 (76-248) | **30/30** | 39% → 74% |
| C6w2, W6k | 12,0 ms | 19,2 ms (17,6-20,7) | 12,8 ms | +63% (+55%) | 0 | **30/30** | 40% → 67% |

![W6: p95 của W2 theo từng 10 giây](../../bench/results/20261205-132054-b6/charts/exports_w6.png)

- **Hàng đợi giữ được API.** p95 trong đợt xuất 17,9 ms thay vì 238 ms (nhỏ hơn 13 lần), không lỗi, không request nào của W2 phải bỏ, luồng Tomcat bận tối đa 4 thay vì 58, và mọi yêu cầu xuất đều có file. Hết đợt xuất thì p95 về ngay mức cũ.
- **Mức "tăng không quá 20%" chưa đạt**: +64% với 1 worker, +100% với 2 worker. Nguyên nhân ở mục 10.5: worker vẽ trên chính các CPU mà API dùng.
- **Thêm worker làm API chậm hơn mà không xuất nhanh hơn** (mục 10.4).

### 10.3 Bản đồng bộ: 30 lần vẽ cùng lúc trong app

Mỗi yêu cầu xuất giữ một luồng Tomcat suốt lúc vẽ, nên cả 30 lần vẽ chạy cùng lúc trong app (luồng Tomcat bận tối đa 46-71). Mỗi lần vẽ cần tới khoảng 85 MB heap (ảnh 16,7 Mpx cộng bộ đệm PNG), 30 lần là hơn 2 GB heap của app:
- **App hết heap**: `OutOfMemoryError: Java heap space` ở 1 và 4 lần vẽ (trả 500 nếu Nginx còn chờ), G1 phải dọn khẩn cấp (evacuation failure ở cả hai lần lặp, một lần Full GC 230 ms). Lần lặp 1 còn có 6 lệnh Redis hết thời gian chờ, nên app tắt L2 của cache sơ đồ.
- **Nginx bỏ cuộc sau 30 giây** (`proxy_read_timeout`): 5 và 9 yêu cầu nhận 504. App vẫn vẽ tiếp những ảnh đó, vẽ xong mới thấy kết nối đã đóng (`Broken pipe`): toàn bộ công vẽ bị bỏ.
- **Người được file cũng chờ lâu hơn bản hàng đợi**: 27,6 giây (p50) so với 18,7 giây, vì 30 lần vẽ chia nhau CPU và cùng chịu GC.
- **Cả hệ thống chậm theo**: CPU app từ 0,53 lên 1,85 nhân, CPU bận 80%, tối đa 29 request chờ kết nối CSDL, p95 của W2 238 ms và k6 bỏ 73-274 request vì hết VU.

Bộ đo chạy app không có `-XX:+ExitOnOutOfMemoryError`. Image Docker của dự án có cờ đó, nên khi chạy thật thì lần hết heap đầu tiên sẽ làm instance thoát hẳn, mọi request đang chạy trên nó đều lỗi.

### 10.4 Yêu cầu xuất: thời gian tới khi có file, hàng đợi, worker

| Cấu hình | Tới khi có file p50 / p95 | Chờ hàng đợi p50 / max | Vẽ p50 / max | Job mỗi phút | CPU worker tb / max | Lần hỏi trạng thái mỗi yêu cầu |
|---|---|---|---|---|---|---|
| C6 (1 worker) | 18,7 / 28,0 s | 16,5 / 27,4 s | 1,05 / 2,96 s | 48 | 0,65 / 1,23 nhân | 17,4 |
| C6w2 (2 worker) | 19,6 / 27,0 s | 16,0 / 25,5 s | 2,03 / 5,94 s | 49 | 0,89 / 1,61 nhân | 18,1 |
| C6w2, W6k | 20,5 / 29,5 s (max 62,0) | 18,6 / 60,5 s | 1,10 / 5,12 s | 29 | 0,67 / 1,21 nhân | 20,2 |

- **Hàng đợi san tải đúng thiết kế.** Yêu cầu đến với tốc độ 180 job mỗi phút trong 10 giây, worker vẽ được khoảng 48 job mỗi phút, nên hàng đợi dài ra rồi rút hết khoảng 27-29 giây sau yêu cầu cuối cùng. Request tạo job trả 202 sau 45 ms (p95).
- **Worker thứ hai không thêm năng lực trên máy này**: 49 so với 48 job mỗi phút, còn mỗi lần vẽ lâu gấp đôi (2,03 so với 1,05 giây). Hai worker tranh nhau cùng phần CPU mà API để lại, và tranh luôn với API: p95 của W2 tăng 100% thay vì 64%, k6 phải bỏ 76-248 request. Competing consumers chỉ có ích khi mỗi worker có CPU riêng; ở đây một worker là đủ.
- Hỏi trạng thái theo `Retry-After: 1` nên mỗi yêu cầu hỏi khoảng 17-20 lần: khoảng 500 lần hỏi trong khoảng 35 giây, thêm chừng 14 request mỗi giây (3-4% so với 400 req/s của W2), mỗi lần 2 câu `SELECT`.

### 10.5 Vì sao bản hàng đợi vẫn làm p95 tăng 64%

- **p95 tăng đúng trong lúc worker vẽ.** Xem từng giây trong log Nginx (lần lặp 1 của C6w2): p95 của mỗi giây là 6-10 ms trước đợt xuất, 14-17 ms ở gần như mọi giây từ giây 63 tới giây 97 (thêm một đỉnh 122 ms ở giây 93), rồi về 6-10 ms ngay giây sau khi job cuối cùng xong (giây 97,6). Không có hàng chờ dồn lại hay đuôi kéo dài sau đợt xuất, chỉ có một mức nền cao hơn trong lúc vẽ.
- **Không phải GC của app, không phải kết nối CSDL.** Tổng thời gian GC dừng app trong 60 giây của đợt xuất không cao hơn 60 giây trước đó một cách nhất quán (C6: 490 so với 133 ms ở lần lặp 1, 157 so với 357 ms ở lần lặp 2). Không request nào phải chờ kết nối CSDL.
- **Là tranh CPU.** Worker dùng trung bình 0,65 nhân, lúc vẽ tới 1,23 nhân (luồng vẽ cộng các luồng GC). CPU bận tăng từ 38% lên 64% (1 worker) và 74% (2 worker). Ba CPU của hệ thống được đo thực ra là hai luồng hyper-thread của nhân 0 cộng một luồng của nhân 1 (luồng còn lại của nhân 1 chạy k6). Vì vậy:
  - Worker vẽ trên một luồng hyper-thread thì luồng kia của cùng nhân chạy chậm đi, dù ở đó là request của API.
  - `nice 10` chỉ làm worker nhận phần nhỏ hơn khi cùng chờ một CPU. Một request của API vừa thức dậy vẫn có thể phải chờ worker chạy hết lượt hiện tại trên CPU đó.
  - Cache L3 và băng thông bộ nhớ là của chung: một ảnh 16,7 Mpx là 64 MB điểm ảnh.
- **Tách tiến trình giới hạn được bộ nhớ và lỗi, chưa giới hạn được CPU.** Worker có heap riêng nên không còn lần hết heap nào; worker chết thì job được làm lại, API không biết gì. Nhưng khi worker và API chung CPU, `nice` không đủ để API không bị ảnh hưởng. Kế hoạch dự kiến "CPU hoặc độ ưu tiên riêng (`taskset`, `nice`)"; số đo cho thấy chỉ độ ưu tiên thì không đủ. Máy đo có 4 vCPU, nên muốn cho worker CPU riêng thì phải bớt CPU của API, và phép so với bản đồng bộ không còn công bằng. Khi chạy thật, worker nên ở máy riêng, hoặc ít nhất ở các CPU mà API không dùng (cpuset của container).

### 10.6 Worker chết giữa đợt xuất (W6k)

Ở cả hai lần lặp, worker 1 bị `kill -9` ở giây 64,5 và 65,0 của pha đo, đúng lúc đang vẽ. Job của nó ở lại trạng thái `running` tới hết hạn giữ việc (60 giây), rồi worker 2 lấy lại và vẽ xong ở lần thử thứ 2. **30/30 job xong, không job nào mất hay bị vẽ trùng.** Yêu cầu bị ảnh hưởng chờ 62 giây, đúng bằng hạn giữ việc cộng một lần vẽ. Các job còn lại do worker 2 vẽ một mình, nên phần sau của đợt xuất giống C6 (p95 +63% so với +64%).

### 10.7 Đo lại với SCHED_IDLE (ma trận `b6r`, tùy chọn)

SCHED_IDLE là lớp lập lịch của Linux cho việc chỉ chạy khi CPU rảnh. Khác `nice`, tiến trình thường thức dậy thì giành CPU ngay khỏi tiến trình SCHED_IDLE, và một CPU chỉ đang chạy tiến trình SCHED_IDLE được tính là CPU rảnh khi kernel chọn chỗ cho tiến trình thường. Nó không chữa được phần hyper-thread và cache của mục 10.5, nhưng bỏ được phần "request phải chờ worker chạy hết lượt". Bộ đo đã có lựa chọn này (`WORKER_SCHED=idle`, `chrt --idle 0`, kiểm tra lại trên tiến trình thật sau khi khởi động). Ma trận `b6r` đo C6 (1 worker `nice 10`, làm mốc trong cùng phiên), C6i (1 worker SCHED_IDLE) và C6w2i (2 worker SCHED_IDLE) với cùng W6, mỗi phép đo 2 lần, khoảng 1 giờ.

Phiên Kaggle [`20261214-124227-b6r`](../../bench/results/20261214-124227-b6r/report.md) đã chạy đủ sáu lượt (C6, C6i, C6w2i; mỗi cấu hình hai lần) trên cùng máy, dữ liệu và W6. Cả sáu lượt có trạng thái `ok`, mã thoát k6 bằng 0; báo cáo kiểm tra không thấy k6 bão hòa CPU, steal đáng kể, thiếu tốc độ đến, 409 ngoài dự kiến hay checkpoint giữa lượt. Mỗi lượt xuất đủ 30/30 file. C6i dùng một worker `SCHED_IDLE`; C6w2i dùng hai worker `SCHED_IDLE`, được xác nhận trong `meta.json`. Các lượt có iteration W2 bị bỏ trong khi có đợt xuất (C6i: 0/1.652; C6w2i: 173/144); đây là tác động tải được ghi nhận riêng trong QA-P4, không phải lượt bị loại theo kiểm tra hợp lệ của W6.

| Cấu hình | Worker | p95 W2 trước → trong đợt xuất | Tăng p95 | Tăng theo ô 10 giây | Iteration W2 bỏ (r1/r2) | File | QA-P4 |
|---|---|---:|---:|---:|---:|---:|---|
| C6 | 1 `nice 10` | 13,7 → 26,5 ms | +94% | +78% | 0/0 | 30/30 mỗi lượt | Không đạt |
| C6i | 1 `SCHED_IDLE` | 18,4 → 23,2 ms | +29% | +26% | 0/1.652 | 30/30 mỗi lượt | Đạt 1/2 lượt |
| C6w2i | 2 `SCHED_IDLE` | 16,7 → 30,3 ms | +84% | +94% | 173/144 | 30/30 mỗi lượt | Không đạt |

**Kết luận:** trong phép đo này, một worker `SCHED_IDLE` giảm mức tăng p95 so với C6 `nice 10`, nhưng vẫn vượt ngưỡng QA-P4 20% theo trung vị và chỉ đạt ngưỡng ở một trong hai lượt. Hai worker không cải thiện kết quả: p95 tăng mạnh hơn và độ trễ phía server cao hơn. Vì vậy `SCHED_IDLE` là phép đo đã hoàn thành, không phải giải pháp đủ để tuyên bố QA-P4 đạt. Cần cấp CPU riêng cho worker (máy hoặc cpuset khác với API) nếu muốn kiểm chứng mục tiêu ≤20%. Số C6 trong bảng này là đối chứng cùng phiên; không so trực tiếp mức +94% với +64% ở phiên `b6`, vì nền p95 và môi trường của các phiên khác nhau.

## 11. B7: lưu phiên bản theo nội dung

### 11.1 Thay đổi và cách đo

Phiên Kaggle [`20261207-201055-b7`](../../bench/results/20261207-201055-b7/report.md) chạy trên Intel Xeon 2,20 GHz, 4 vCPU, RAM 31 GiB; CPU 0–2 cho app, PostgreSQL, Redis và Nginx, CPU 3 cho k6 và bộ thu số liệu. Mỗi cấu hình dùng một instance sau Nginx, cache `two-level`, heap 2 GiB và pool 12 kết nối.

| Cấu hình | Mã | Lưu trữ phiên bản |
|---|---|---|
| C6 | `v2.6.1` (`e2f722f`) | Một bản sao đầy đủ mỗi phiên bản, pglz |
| C7 | `v2.7-b7` (`0a5cf47`) | Khử trùng lặp theo `(diagram_id, SHA-256)`, pglz |
| C7z | `v2.7-b7` (`0a5cf47`) | Như C7, PostgreSQL nén giá trị mới bằng LZ4 |

Ứng dụng tính hash khi ghi sơ đồ. Snapshot giữ một câu SQL chép nội dung trong CSDL và thêm dòng phiên bản trỏ tới hash. [ADR-0009](../adr/0009-luu-phien-ban-theo-noi-dung.md)

WH tạo 1.000 sơ đồ mới (80% S, 18% M, 2% L), mỗi sơ đồ đi 50 vòng sửa khoảng 2% số node qua PUT rồi lưu phiên bản. Sau các vòng 5, 10, …, 45, kịch bản khôi phục một phiên bản cũ, sinh thêm một bản sao lưu trạng thái hiện tại. Cả ba cấu hình nhận cùng nội dung (seed 20261207) và chạy 16 VU tới khi hết việc. W3 chạy 20 req/s trên cả ba cấu hình, còn W2 chạy 400 req/s trên C6 và C7. W2 và W3 làm ấm 180 giây rồi đo 180 giây. WH bỏ 60 giây đầu khi tính độ trễ và tính dung lượng cho cả lượt.

**Tính hợp lệ.** Cả 16 lượt hoàn tất, với 0 lỗi HTTP được ghi trong pha đo. Cả 6 lượt WH đạt 0,98–0,99 CPU k6, cao hơn ngưỡng cảnh báo 0,8. Mỗi lượt vẫn hoàn thành đủ 1.000 sơ đồ, 50.000 lần lưu và 9.000 bản sao lưu, nên so được dung lượng. Số độ trễ WH dùng để tham khảo theo cỡ sơ đồ. W3 không có cảnh báo. Lượt `C7_w2_fixed400_r2` bị bỏ 1.891 iteration trong toàn lượt và có 30 lỗi Redis L2 (0 trong pha đo). Phần so độ trễ W2 dùng cặp lượt 1. [Báo cáo và bảng kiểm tra](../../bench/results/20261207-201055-b7/report.md#kiểm-tra-tính-hợp-lệ-của-phép-đo) · [CSV gốc](../../bench/results/20261207-201055-b7/summary.csv)

### 11.2 Dung lượng (QA-ST1)

Dung lượng là phần tăng của `diagram_versions` và `diagram_contents`, gồm TOAST và index, từ trước khi chạy k6 đến sau khi app dừng. Số trong bảng là trung vị hai lượt WH, theo đơn vị nhị phân của bộ đo.

| Cấu hình | Dòng nội dung thêm | Tăng `diagram_versions` (MB) | Tăng `diagram_contents` (MB) | Tổng tăng (MB) | KB/phiên bản | So với C6 |
|---|---|---|---|---|---|---|
| C6 | – | 550,7 | – | 550,7 | 9,6 | – |
| C7 | 50.000 | 2,2 | 465,8 | **468,0** | 8,1 | **−15,0%** |
| C7z | 50.000 | 2,2 | 546,1 | 548,3 | 9,5 | −0,4% |

![Dung lượng bảng phiên bản và bảng nội dung tăng thêm trong WH](../../bench/results/20261207-201055-b7/charts/storage_wh.png)

- **QA-ST1 không đạt.** C7 giảm 15,0%, gần với tỉ lệ trùng 9.000/59.000 (15,3%). Cả 9.000 bản sao lưu dùng lại nội dung đã lưu, còn 50.000 snapshot có nội dung riêng vì mỗi vòng đều có sửa.
- **LZ4 tốn thêm 17% dung lượng so với pglz trong WH.** C7z gộp được cùng số bản trùng nhưng phần tiết kiệm so với C6 chỉ còn 0,4%, nên giữ pglz mặc định.
- W3 chạy theo thời gian và có nhiều lần lưu lại nội dung cũ, nên dùng KB/phiên bản để so. C7 giảm 34% (250,2 → 164,7 KB), C7z giảm 27% (183,6 KB). Với W2, riêng cặp lượt 1 không có cảnh báo, C7 giảm 33% (7,84 → 5,22 KB/phiên bản). WH là kịch bản dùng để chấm QA-ST1. [CSV gốc](../../bench/results/20261207-201055-b7/summary.csv)

### 11.3 Độ trễ trên W3, WH và W2

W3 ở 20 req/s, p95 tính bằng ms, trung vị hai lượt (min–max):

| Thao tác | C6 | C7 | C7z |
|---|---:|---:|---:|
| Toàn bộ request | 109,2 (105,0–113,3) | 117,5 (116,5–118,5) | 94,1 (89,5–98,7) |
| Lưu phiên bản | 47,0 (46,8–47,1) | **60,2 (59,7–60,7)** | 56,7 (53,7–59,8) |
| Khôi phục | 73,0 (67,8–78,1) | 71,9 (70,8–73,0) | 77,2 (74,7–79,6) |
| Xem phiên bản | 39,4 (38,3–40,4) | 38,7 (37,2–40,1) | 40,9 (40,0–41,7) |
| Sửa sơ đồ (PUT) | 164,9 (163,6–166,3) | 181,2 (173,7–188,8) | 163,9 (163,3–164,4) |

![W3: p95 từng thao tác ở 20 req/s](../../bench/results/20261207-201055-b7/charts/ops_w3_20.png)

- **Lưu phiên bản ở C7 chậm hơn 28%**, vượt độ dao động giữa hai lượt. Câu SQL snapshot tăng từ 1,8–2,1 ms lên 6,9–8,1 ms trung bình mỗi lần gọi (C7z: 6,9–9,2 ms). Nguyên nhân không phải bước chèn nội dung mà là sơ đồ của dữ liệu chuẩn được ghi trước B7: `content_hash` của chúng NULL tới lần sửa đầu tiên, nên mỗi lần snapshot CSDL phải giải nén, dựng lại text và băm cả `data` trong lúc giữ khóa dòng (12,7 ms mỗi MB đo trên máy dev, so với 0,02 ms khi đọc hash có sẵn). WH, nơi mọi sơ đồ do app tạo nên đã có hash, không chậm đi (bảng WH dưới đây). Đã sửa bằng migration V8: điền hash cho mọi sơ đồ một lần (khoảng 15,7 ms mỗi MB trên máy dev) và đặt cột `NOT NULL`, snapshot không còn nhánh băm trong CSDL ([ADR-0009](../adr/0009-luu-phien-ban-theo-noi-dung.md) mục 7). Bộ đo nạp sơ đồ của dữ liệu chuẩn kèm hash, nên lượt đo cuối đo lại W3 trên CSDL như đã nâng cấp. p95 khôi phục và xem phiên bản ở C7 nằm trong khoảng của C6. [SQL C6](../../bench/results/20261207-201055-b7/C6_w3_fixed20_r1/pg_stat_statements.csv) · [SQL C7](../../bench/results/20261207-201055-b7/C7_w3_fixed20_r1/pg_stat_statements.csv)
- **LZ4 hạ p95 chung của W3 từ 117,5 xuống 94,1 ms** và CPU PostgreSQL từ 0,18 xuống 0,13 nhân so với C7. p95 lưu phiên bản vẫn là 56,7 ms, cao hơn C6. Lợi ích về độ trễ đi cùng mức tăng dung lượng trong WH ở mục 11.2. [Báo cáo W3](../../bench/results/20261207-201055-b7/report.md#w3)
- **W2 ở 400 req/s.** Cặp lượt 1 cùng đạt 400 req/s, p95 là 17,9 ms ở C6 và 17,1 ms ở C7, p99 là 51,6 và 50,2 ms. Cặp này chưa cho thấy độ trễ chung tăng. Sau khi loại lượt C7 có cảnh báo, mỗi cấu hình chỉ còn một lượt để so theo cặp. [CSV gốc](../../bench/results/20261207-201055-b7/summary.csv)

WH, p95 theo cỡ sơ đồ (ms, trung vị hai lượt). Dùng các số này để đối chiếu xu hướng theo cỡ vì k6 gần hết một vCPU.

| Thao tác | Cỡ | C6 | C7 | C7z |
|---|---|---:|---:|---:|
| Lưu phiên bản | S | 73,9 | 72,9 | 77,6 |
| Lưu phiên bản | M | 97,3 | 97,9 | 101,4 |
| Lưu phiên bản | L | 154,9 | 154,1 | 160,1 |
| Khôi phục | S | 76,4 | 75,5 | 79,9 |
| Khôi phục | M | 101,6 | 102,6 | 108,5 |
| Khôi phục | L | 182,2 | 177,4 | 180,3 |

### 11.4 Migration V7

Flyway chuyển 148.345 phiên bản trong **46,888 giây**. App sẵn sàng sau **66,1 giây**, tính cả migration. Sau `VACUUM`, tổng dung lượng hai bảng phiên bản và nội dung tăng từ **604,7 lên 650,3 MB** (+7,5%), cả CSDL tăng từ **1.086,5 lên 1.132,1 MB**. Phép đo này là trên lịch sử có sẵn của CSDL mẫu; bảng trên đo phần tăng thêm khi sinh lịch sử mới qua API. V7 bỏ `diagram_versions.data` và giữ khóa độc quyền trên bảng trong lúc migrate, nên cần dừng các instance cũ khi nâng cấp. [Số đo mẫu C7](../../bench/results/20261207-201055-b7/template-C7.txt) · [ADR-0009](../adr/0009-luu-phien-ban-theo-noi-dung.md)

### 11.5 Đối chiếu với lần chạy thử và hướng tiếp

Mẫu 200 sơ đồ trên máy dev cho mức giảm 13% với pglz và tăng 2% với LZ4 so với C6. Phiên Kaggle giữ cùng xu hướng: dung lượng giảm theo tỉ lệ bản trùng, còn LZ4 gần bằng C6. Với mục tiêu giảm 50% trên lịch sử mỗi lần đều có sửa, hướng tiếp là lưu phần chênh lệch giữa các phiên bản và định kỳ lưu một bản đầy đủ. Khi đó cần đo lại chi phí tạo, đọc và khôi phục phiên bản. [ADR-0009](../adr/0009-luu-phien-ban-theo-noi-dung.md#hướng-tiếp)

## 12. B8: cộng tác theo thao tác


### 12.1 Thay đổi và cách đo

- **Thay đổi.**
  - Sửa sơ đồ bằng một lô thao tác trên từng phần tử qua `PATCH /diagrams/{id}/content`. Server khóa dòng sơ đồ, áp lô lên bản mới nhất, ghi nội dung (version + 1) và ghi lô vào nhật ký `diagram_ops`, tất cả trong một transaction.
  - Sau commit, sự kiện tới mọi người đang theo dõi sơ đồ qua WebSocket STOMP. Sự kiện đi giữa các instance qua Redis pub/sub.
  - Client hụt sự kiện thì bắt kịp bằng `GET /diagrams/{id}/ops?since=`; nhận 410 thì tải lại sơ đồ.
  - Hai người sửa hai phần tử khác nhau không còn 409. [ADR-0010](../adr/0010-cong-tac-theo-thao-tac.md)
- **W4** (`bench/k6/collab.js`):
  - N người cùng sửa một sơ đồ cỡ M (khoảng 50 KB, 123 node), mỗi người một node, trung bình 1 lần mỗi giây. Lịch sửa ngẫu nhiên ±50% nhưng có seed, nên như nhau ở mọi cấu hình.
  - **put** (C7, `v2.7.1`): đọc sơ đồ mới nhất, PUT cả sơ đồ, 409 thì đọc lại và thử lại.
  - **patch** (C8, C8x3): một thao tác qua PATCH, thay đổi của người khác tới qua STOMP.
  - Đo: số lần sửa xong mỗi giây, tỉ lệ 409 trên số lần ghi, byte gửi và nhận mỗi lần sửa, thời gian tới khi server xác nhận, độ trễ lan truyền tới người sửa khác. Lan truyền tính mỗi cặp (lần sửa, người nhận) một mẫu.
  - Kiểm tra toàn vẹn: version tăng đúng bằng số lần sửa xong; dòng sự kiện của mỗi phiên không hụt version, không sai thứ tự.
- **Ma trận `b8`**: W4 với 20 và 50 người sửa ở C7 (put), C8 (patch, 1 instance) và C8x3 (patch, 3 instance sau Nginx); W2 400 req/s ở C7, C8.
- **QA-C1**: 409 gần bằng 0 khi mỗi người sửa một phần tử khác nhau, và lan truyền p95 ≤ 200 ms.

### 12.2 Chạy thử trên máy dev

Docker Desktop trên Windows, một instance, 20 người sửa, pha đo 30-45 giây. Máy tạo tải, app và CSDL dùng chung CPU, nên số này chỉ cho thấy kịch bản đúng và độ lớn của chênh lệch, không thay cho phiên Kaggle.

| Cách sửa | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi lần sửa | Xác nhận p50 / p95 | Lan truyền p50 / p95 / p99 |
|---|---|---|---|---|---|
| put | 19,8 | 39,4% | 79,7 KB / 128,4 KB | 29 / 130 ms | 437 / 1.032 / 1.228 ms |
| patch | 19,8 | 0% | 116 B / 7,3 KB | 20 / 37 ms | 20 / 37 / 50 ms |
| patch qua Nginx | 19,8 | 0% | 116 B / 7,4 KB | 18 / 39 ms | 18 / 40 / 56 ms |

- Cả hai cách theo kịp nhịp sửa, nhưng ở cách cũ cứ 10 lần PUT thì 4 lần bị 409 dù không ai sửa phần tử của người khác. Mỗi lần sửa phải gửi trung bình 1,7 lần cả sơ đồ.
- Lan truyền của cách cũ là chu kỳ đọc lại. Với PATCH, lan truyền gần bằng thời gian một lần PATCH.
- Mọi lần chạy đạt kiểm tra toàn vẹn.

### 12.3 Số câu SQL mỗi request

Đo bằng `SqlPerRequestE2eTest` (cache tắt), không phụ thuộc phần cứng:

| Request | SELECT | INSERT | UPDATE | Transaction | Lần mượn kết nối | Lần `data` đi qua app |
|---|---|---|---|---|---|---|
| PATCH của chủ sơ đồ, 1 thao tác, data 50 KB | 2 | 1 | 1 | 1 | 1 | 2 |
| PATCH qua link quyền sửa | 3 | 1 | 1 | 1 | 2 | 2 |
| PATCH không thao tác nào áp được | 2 | 0 | 0 | 1 | 1 | 1 |
| `GET /ops?since=` (2 lô) | 2 | 0 | 0 | 0 | 2 | 0 |

PATCH vẫn đưa `data` qua app hai lần như PUT: đọc để áp, ghi kết quả. Chỗ khác là nội dung này không còn đi qua mạng giữa client và server.

### 12.4 Phiên Kaggle `b8`

Phiên [`20261213-044756-b8`](../../bench/results/20261213-044756-b8/report.md) chạy trên cùng loại máy như các phiên trước (mục 2), dữ liệu chuẩn scale 1,0. Cache `two-level`, heap 2 GB mỗi instance.

| Cấu hình | Mã | Cách sửa | Instance |
|---|---|---|---|
| C7 | `v2.7.1` (`f26bb58`) | put: đọc sơ đồ, PUT cả sơ đồ, 409 thì thử lại (tối đa 10 lần) | 1, pool 12 |
| C8 | `v2.8-b8` (`b4ba29d`) | patch: PATCH một thao tác, nhận thay đổi qua STOMP | 1, pool 12 |
| C8x3 | `v2.8-b8` (`b4ba29d`) | patch | 3 sau Nginx, pool 4 mỗi instance, sự kiện giữa các instance qua Redis |

W4, trung vị (min–max) hai lần lặp:

| Người sửa | Cấu hình | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi lần sửa | Xác nhận p50 / p95 (ms) | Lan truyền p50 / p95 / p99 (ms) | QA-C1 |
|---|---|---|---|---|---|---|---|
| 20 | C7 | 7,2 (7,1–7,3) | 88,3% | 417 KB / 470 KB | 889 / 2.402 | 1.114 / 2.685 / 3.652 | không đạt |
| 20 | C8 | 19,9 | 0% | 117 B / 7,4 KB | 31 / 71 (53–88) | 30 / **68** (52–85) / 103 | **đạt** |
| 20 | C8x3 | 19,9 | 0% | 117 B / 7,4 KB | 32 / 64 (57–70) | 30 / **62** (56–69) / 92 | **đạt** |
| 50 | C7 | 2,7 (2,6–2,7) | 95,3% | 1.047 KB / 1.101 KB | 4.026 / 8.699 | 4.393 / 9.216 / 10.276 | không đạt |
| 50 | C8 | 47,9 (46,0–49,8) | 0% | 118 B / 18,5 KB | 186 / 667 (337–996) | 140 / 538 (279–796) / 1.003 | không đạt |
| 50 | C8x3 | 48,9 (48,6–49,3) | 0% | 118 B / 18,5 KB | 194 / 609 (540–678) | 158 / 579 (518–640) / 878 | không đạt |

![W4: sửa xong mỗi giây, 409 và lan truyền](../../bench/results/20261213-044756-b8/charts/collab_w4.png)

**Tính hợp lệ.** Cả 16 lượt chạy hết. Version của sơ đồ tăng đúng bằng số lần sửa xong ở cả 12 lượt W4. Cảnh báo của bộ đo ([bảng kiểm tra](../../bench/results/20261213-044756-b8/report.md#kiểm-tra-tính-hợp-lệ-của-phép-đo)):
- Mọi lượt C7 và mọi lượt 50 người sửa dùng 0,93–1,0 CPU k6 (ngưỡng 0,8). Với C7 đó là giới hạn của cách cũ (dưới đây); với patch ở 50 người sửa, k6 gần bão hòa cùng lúc với server.
- Ba lượt C8x3 có sự kiện sai thứ tự (mục 12.5).
- Hai lượt W2 gặp Kaggle khựng lại (lệnh Redis hết thời gian chờ, iteration bị bỏ): `C7_w2_fixed400_r1` trong pha đo, `C8_w2_fixed400_r2` trong warm-up.

**Kết quả.**
- **QA-C1 đạt ở 20 người sửa**, mức kế hoạch đặt ra, ở cả 1 và 3 instance. Không có 409; lan truyền p95 62–68 ms, gần bằng thời gian một lần PATCH; mỗi lần sửa gửi 117 byte, mỗi người theo dõi nhận một tin khoảng 380 byte. 3 instance không chậm hơn 1 instance dù sự kiện phải đi qua Redis.
- **Cách cũ không theo kịp nhịp sửa.** Ở 20 người sửa, 88% lần PUT bị 409 và chỉ 7,2 trong 20 lần sửa mỗi giây xong. 26% lần sửa hỏng sau 10 lần thử lại (0,88¹⁰ ≈ 28%), số còn lại bị bỏ lượt vì lần trước của cùng người chưa xong. Ở 50 người là 95% và 2,7 lần mỗi giây. Nút thắt là k6, phải gửi và đọc 0,4–1 MB cho mỗi lần sửa (0,99–1,0 CPU), không phải server: CPU app 0,34–0,39 nhân, p95 phía server 6–15 ms. Một client thật cũng phải đọc và gửi lại cả sơ đồ nhiều lần như vậy, nên số này là cận trên của cách cũ chứ không phải cận dưới.
- **50 người sửa một sơ đồ vượt trần của PATCH**, dù vẫn không có 409 và mọi lần sửa đều xong. Các lần sửa cùng một sơ đồ chạy nối tiếp trên khóa dòng, và `pg_stat_statements` cho thấy chúng xếp hàng ở đó:

| Lượt | `SELECT … FOR UPDATE` (chờ khóa, ms trung bình) | `UPDATE` cả nội dung (ms) | Đọc `data` (ms) | Ghi nhật ký `diagram_ops` (ms) |
|---|---|---|---|---|
| C8, 20 người, r1 / r2 | 3,9 / 6,9 | 4,3 / 4,8 | 1,4 / 1,6 | 0,3 / 0,4 |
| C8x3, 20 người, r1 / r2 | 15,8 / 19,3 | 4,8 / 5,1 | 1,5 / 1,7 | 0,3 / 0,3 |
| C8, 50 người, r1 / r2 | 61,6 / 120,9 | 5,0 / 5,7 | 1,9 / 2,4 | 0,4 / 0,5 |
| C8x3, 50 người, r1 / r2 | 189,9 / 159,6 | 6,2 / 5,9 | 2,3 / 2,2 | 0,4 / 0,4 |

  Phần việc trong khóa gần như không đổi theo số người: `UPDATE` ghi lại cả nội dung (khoảng 14 KB WAL mỗi lần), đọc `data`, ghi một dòng nhật ký, cộng phần áp thao tác, tính hash và các vòng đi về giữa app và CSDL. Cộng lại mỗi lần sửa giữ khóa khoảng 20 ms, nên một sơ đồ 50 KB nhận được khoảng 50 lần sửa mỗi giây. 48–49 lần mỗi giây là đã sát trần; hai lần lặp chênh nhau nhiều (lan truyền p95 279 và 796 ms ở C8), đúng kiểu hàng đợi gần bão hòa. 3 instance không nâng được trần vì mọi lần sửa vẫn chờ cùng một dòng. Mỗi lần sửa đang chờ khóa còn giữ một kết nối CSDL, nên với pool 4 mỗi instance có lúc 22 request chờ kết nối. [SQL C8, 50 người](../../bench/results/20261213-044756-b8/C8_w4_closed50_r1/pg_stat_statements.csv)
- **W2 400 req/s không chậm đi vì hạ tầng cộng tác.** p95 97,4 (90,2–104,7) ms ở C7 và 48,9 (20,0–77,8) ms ở C8, cả hai 0% lỗi, SQL mỗi request 0,65 như nhau. Ở cả hai cặp lần lặp chạy kề nhau, C8 không chậm hơn C7 (r1: 104,7 và 77,8 ms; r2: 90,2 và 20,0 ms). Máy ở phiên này nhiễu hơn phiên `b7` (W2 400 req/s p95 17–18 ms): ba trong bốn lượt có p95 trên 75 ms và cả bốn có iteration bị bỏ, hai lượt kèm lệnh Redis hết thời gian chờ. Vì vậy W2 ở đây chỉ cho thấy B8 không làm chậm, không dùng để so với các phiên khác. Dung lượng phiên bản W2 lệch −3% (−7% tới +1%), trong khoảng nhiễu. Migration V9 (bảng `diagram_ops`) chạy 0,063 giây trên CSDL mẫu.

### 12.5 Sự kiện sai thứ tự ở 3 instance và bản sửa `v2.8.1`

Ở C8x3, k6 thấy 13, 83 và 100 version "hụt" ở ba trong bốn lượt (khoảng 0,01% số lần giao sự kiện). Không có gì bị mất:
- mỗi version hụt đều tới ngay sau đó (số lần sai thứ tự bằng đúng số version hụt);
- server không bỏ sự kiện nào và không lần publish lên Redis nào lỗi (`diagramio.collab.events`, [bảng dòng sự kiện](../../bench/results/20261213-044756-b8/report.md#cộng-tác-w4-b8));
- version tăng đúng bằng số lần sửa xong.

Nguyên nhân: mỗi instance giao thẳng sự kiện của chính nó cho các phiên của nó, còn sự kiện của instance khác đi vòng qua Redis. Khi `v` được ghi ở instance A và `v + 1` ngay sau đó ở instance B, phiên nối vào B có thể nhận `v + 1` trước khi `v` qua Redis tới nơi. Dữ liệu vẫn đúng vì client thấy hụt thì gọi `ops?since`, nhưng mỗi lần như vậy là một request thừa và một lúc trạng thái nhảy cóc. Nó cũng cho phép một `ops` tới phiên trước `replaced` của lần thôi công khai đứng trước nó.

Bản sửa (`v2.8.1`, [ADR-0010](../adr/0010-cong-tac-theo-thao-tac.md) mục 4): mỗi instance giao các sự kiện có version của một sơ đồ theo đúng thứ tự version. Sự kiện tới sớm chờ version trước nó tối đa `diagramio.collab.reorder-wait` (100 ms); quá hạn thì giao tiếp và client bắt kịp như trước. Khi không có gì sai thứ tự thì không thêm độ trễ nào. Bộ đếm mới `held`, `missed`, `late` của `diagramio.collab.events` có trong báo cáo W4, nên lượt đo sau thấy được bao nhiêu sự kiện phải chờ.

Kiểm chứng trên máy dev: `CollaborationOrderingE2eTest` chạy hai instance thật, kết nối Redis của một instance đi qua proxy chậm 20 ms. Khi tắt bước sắp thứ tự (`-Ddiagramio.test.reorder-wait=0ms`), test thất bại ở cả hai lần thử, với phiên nhận version 4 trước 3. Khi bật, test qua ở ba lần chạy liên tiếp: mọi phiên trên hai instance nhận đủ 80 version đúng thứ tự, không version nào bị bỏ qua. Bản sửa cũng đã được đo trên Kaggle ở W4 của phiên cuối (mục 13.4).

## 13. Lượt đo tổng cuối C0 → C-final

Phiên Kaggle [`20261213-135759-final`](../../bench/results/20261213-135759-final/report.md) so C0 (`v2.0-m0`, `15f2356`) với C-final (`v2.8.1`, `62115a8`) cùng máy, dữ liệu và phiên chạy. C-final một instance (`Cf`) dùng cache `two-level`, heap 2 GiB, pool 12; Cf3h dùng 3 instance sau Nginx, mỗi heap 2 GiB, pool 4. Máy có 4 vCPU; CPU 0–2 dành cho hệ thống đo, CPU 3 cho k6. Ma trận có W1–W3, W3 sau migration V8, W4 ở 3 instance, W7 sự cố và W7r khởi động cuốn chiếu. Bản đầy đủ gồm manifest, cấu hình, CSV, flame graph và biểu đồ nằm trong thư mục phiên.

### 13.1 So sánh C0 → C-final

| Kịch bản / chỉ số | C0 | C-final | Đọc kết quả |
|---|---:|---:|---|
| W1, 50 VU: throughput | 909 req/s | 929 req/s | +2%; p95 127,7 → 119,5 ms |
| W2, sức chứa SLO (p95 ≤100 ms, lỗi <1%) | 200 req/s | 400 req/s (lặp 200–600) | Trung vị tăng 2×; hai lần lặp phân tán và k6 gần giới hạn ở lượt sức chứa |
| W2, tải cố định 400: throughput | 264 req/s | 400 req/s | C0 quá tải ở cả hai lần (271/400 và 256/400), nên p95 5.644,5 ms so với 25,4 ms không phải so sánh cùng mức phục vụ |
| W2, SQL/request ở tải cố định 400 | 2,14–2,15 | 0,64–0,65 | Giảm khoảng 70%; C-final cache L1 86%, L2 27%, token 80% |
| W3, 20 req/s: p95 toàn request | 171,5 ms | 117,9 ms | Giảm 31%; vẫn cao hơn ngưỡng 100 ms |
| W3, p95 lưu phiên bản | 161,7 ms | 50,9 ms | Đo trên C-final sau migration V8; SQL/request 2,17 → 0,65 |
| W3, SLO p95 ≤100 ms | Không đạt ở 10 req/s | Đạt 10 req/s | C-final không đạt ở 30 req/s (p95 118,1 ms) |

Không suy rộng kết quả theo phần trăm ngoài các cấu hình và tải trên. Phiên C0 W2 cố định 400 đã quá tải; phép so p95 vì vậy thể hiện chênh lệch khi C0 xếp hàng, không phải chênh lệch độ trễ ở một điểm tải cả hai đều xử lý đủ.

### 13.2 B7 sau migration V8

W3 cuối chạy trên schema đã áp dụng migrations V4–V9; p95 snapshot là 50,9 ms, thấp hơn 60,2 ms ở C7 trong phiên b7. Đây là các phiên/môi trường riêng, vì vậy chỉ là kiểm tra xu hướng sau sửa, không cô lập tác động của V8. Trong phiên cuối, tổng migration V4–V9 mất 81,1 giây và app sẵn sàng sau 101,7 giây. Không thể quy thời gian hay mức tăng dung lượng migration cho riêng V8: template chuyển 604,7 → 650,3 MB ở `diagram_versions + diagram_contents`, tổng CSDL 1.074 → 1.183,2 MB qua cả chuỗi migration.

### 13.3 B4: khởi động cuốn chiếu và heap riêng

W7 trên Cf3h ở 400 req/s có 1 và 2 lỗi POST 5xx trong hai lần chạy (1/71.803 và 2/71.560 request theo bảng timeline; đều dưới 0,01%). Trong cửa sổ sự cố, tương ứng là 1/48.205 và 2/47.947 request (báo cáo làm tròn thành 0,00%); hệ thống ổn định lại sau 1 và 4 giây, nên QA-A1 đạt ngưỡng lỗi <1% và hồi phục <10 giây. Lệnh Redis lỗi chỉ xuất hiện trước pha đo. W7r không có lỗi request hay 409 trong hai lần chạy, nhưng **không trở lại trạng thái ổn định trong cửa sổ đo**: 123 và 153 giây không đạt tiêu chí ổn định. p95 trung vị là 657,8 ms (183,7–1.131,8), p99 2.292 ms (773–3.811), p99 tệ nhất quan sát được 12,994 s. k6 đạt 0,81/0,89 CPU và Redis L2 có 37/79 lỗi trong pha đo, nên không thể quy toàn bộ đuôi trễ cho riêng restart. Log GC không ghi nhận Full GC hay evacuation failure; ba JVM có heap riêng 2 GiB theo cấu hình.

Kết quả này chứng minh không rơi request trong lần chạy, nhưng không chứng minh được khởi động cuốn chiếu đáp ứng mục tiêu phục hồi ổn định trong thời gian đo. Đây là giới hạn còn lại của kiểm chứng B4 trên máy Kaggle này; không diễn giải nó thành QA-S1 đạt. QA-S1 về sức chứa nhiều instance vẫn không đạt trên một máy dùng chung 3 CPU, như kết quả B4 trước đó.

### 13.4 W4: kiểm tra lại thứ tự sự kiện trên 3 instance

Trên Cf3h, bản `v2.8.1`, 20 người đạt 19,9 lần sửa/giây, 0% 409, ACK p95 48 ms và lan truyền p95 47 ms; QA-C1 đạt. 50 người đạt 49,6 lần sửa/giây, 0% 409 nhưng ACK p95 270 ms và lan truyền p95 232 ms; QA-C1 không đạt ngưỡng 200 ms ở tải stress. Lượt 50 người bỏ 6 và 86 nhịp sửa do người dùng trước đó chưa xong; k6 đạt 0,92–0,94 CPU theo kiểm tra từng lượt (giá trị tổng hợp 0,87), nên tải generator có thể góp phần giới hạn thông lượng.

Không thấy client gap/order error ở cả hai mức. Với 50 người, EventSequencer ghi nhận held 14 (12–17), missed 0, late 0, queue full 0; lỗi publish Redis bằng 0. Điều này xác nhận bản sửa đã giữ sự kiện đến đúng thứ tự trong ma trận cuối, đồng thời không xóa kết quả QA-C1 không đạt ở mức 50.

### 13.5 Bảng QA sau lượt cuối

| QA | Kết luận sau số đo cuối |
|---|---|
| QA-P1 | Đạt: sức chứa W2 tăng từ 200 lên 400 req/s theo trung vị; độ phân tán và tải k6 gần ngưỡng cần được nêu kèm. |
| QA-P2 | Đạt một phần: W3 p95 giảm 31%, snapshot sau V8 giảm so với lần b7, nhưng W3 toàn request vẫn 117,9 ms ở 20 req/s và chỉ đạt SLO tới 10 req/s. |
| QA-P3 | Đạt theo phép đo B1 hiện có; không được đo lại thành mục tiêu riêng trong ma trận cuối. |
| QA-S1 | Không đạt trên một máy; nhiều instance chia sẻ 3 CPU không tăng sức chứa. |
| QA-A1 | Đạt cho kill -9 trong W7: 1–2 lỗi POST 5xx trong mỗi lượt (dưới 0,01%; tỷ lệ cửa sổ sự cố làm tròn 0,00%), hồi phục 1–4 giây. W7r không lỗi request nhưng không ổn định lại trong thời gian đo. |
| QA-R1 | Đạt một phần: giới hạn đăng nhập chặn đúng, nhưng p95 khi bão tăng hơn mục tiêu +20% theo phép đo B5. |
| QA-P4 | Đạt một phần: hàng đợi hoàn tất job, p95 vẫn tăng 64% khi worker chung CPU với API. |
| QA-ST1 | Không đạt: WH chỉ giảm 15%, dưới mục tiêu 50%; chưa có phép đo WH mới trong ma trận cuối. |
| QA-C1 | Đạt ở 20 người (47 ms lan truyền); không đạt ở 50 người (232 ms). Kiểm tra thứ tự sự kiện v2.8.1 không ghi nhận gap/missed/late. |
| QA-SEC1, QA-M1 | Đạt theo kiểm thử và các phép đo trước; không phải chỉ tiêu tải được chạy lại trong ma trận cuối. |

### 13.6 Giới hạn phép đo cuối

- C0 W2 fixed400 không xử lý đủ tải nên không dùng p95 để so cùng tải; C-final capacity W2 chạm CPU k6 0,86–0,90 và có lỗi Redis ở một lượt.
- Cf3h W4 50 người chạm CPU k6 0,92–0,94, có nhịp sửa bị bỏ; Cf3h W7r có tải k6 cao và lỗi Redis trong pha đo. Các lượt này vẫn được báo cáo, nhưng hạn chế khả năng quy nguyên nhân.
- Một số phép đo rprof có cảnh báo warm-up/iteration bị bỏ; chỉ dùng cho profiling, không thay các lượt chính.
- So sánh V8 là trước/sau giữa hai phiên khác nhau; migration cuối áp dụng V4–V9 cùng nhau. Không có phép đo cô lập chi phí riêng của V8.

## 14. Giới hạn

- Hai lần lặp cho mỗi phép đo (khoảng min-max chỉ có hai điểm); chọn để vừa một phiên Kaggle 12 giờ.
- Số của C3, và một phần của C2, ở phiên `b12` chịu ảnh hưởng của lỗi ở mục 6.1 và warm-up ngắn ở mục 6.2. Mục 7.2 có số đo lại.
- Kết luận chỉ đúng trên một máy 4 vCPU, nơi app, PostgreSQL và Redis dùng chung 3 CPU. Ở đó Redis cạnh tranh CPU với chính app. Trên máy riêng cho Redis, chi phí của C3 sẽ khác.
- W5 chạy một instance: bulkhead giới hạn một JVM, nên trên một máy nhiều instance thì trần nhân lên. Cơn bão là tổng hợp (ba loại client với tỉ lệ cố định); tỉ lệ khác cho số khác, nhưng cơ chế (ai bị 429, ai bị 503, CPU dành cho băm) không đổi.
- W6 đặt worker trên cùng 3 CPU với API, là trường hợp xấu nhất cho QA-P4; máy đo không có CPU nào để dành riêng cho worker mà không bớt của API. Bộ đo chạy app không có `-XX:+ExitOnOutOfMemoryError` (image Docker có), nên ở bản đồng bộ app hết heap mà vẫn sống; khi chạy thật nó sẽ thoát.
- B7 dùng WH cho dung lượng vì cả sáu lượt hoàn tất cùng một lịch sử. k6 gần hết một vCPU, nên số độ trễ WH chỉ dùng để tham khảo. W3 là phép so độ trễ phiên bản chính; W2 chỉ có một cặp lượt phù hợp để đối chiếu (mục 11.1).
- SLO p95 ≤ 100 ms không hợp với W3 (PUT 1 MB đã gần 150 ms). Báo cáo dùng thêm "phục vụ kịp tới" cho W3.
- Máy ảo Kaggle có thể bị chiếm CPU giữa phiên (steal tới 10,6% trong phiên `b3`). Kiểm tra tính hợp lệ chỉ cảnh báo khi steal trung bình cả pha đo vượt 5%, nên những đợt ngắn vẫn lọt qua. Khi một chênh lệch nhỏ (dưới 10%) quan trọng, cần xem CPU k6 cho mỗi request như một tiến trình đối chứng (mục 7.3).
- W4 đo một sơ đồ cỡ M (50 KB). Trần khoảng 50 lần sửa mỗi giây là của cỡ đó; với sơ đồ lớn, mỗi PATCH giữ khóa dòng lâu hơn (đọc, áp, ghi lại cả nội dung), nên trần thấp hơn. Cách cũ (put) bị k6 chặn (gần 1 CPU), nên số của nó là của client bộ đo, không phải trần của server. Phiên `b8` đo bản trước sửa thứ tự sự kiện; bản `v2.8.1` đã được đo lại trên ba instance trong phiên cuối, xem mục 13.4.

## 15. Việc tiếp theo

- Điều tra thêm W7r nếu cần chứng minh mục tiêu phục hồi: lượt cuối đã chạy trên `v2.8.1` nhưng không ổn định trong cửa sổ đo, đồng thời có tải k6 cao và lỗi Redis; phép đo mới cần kiểm soát các yếu tố này.
- Tùy chọn B8: gộp các lần sửa cùng một sơ đồ nếu cần vượt khoảng 50 lần sửa/giây (mục 12.4; kế hoạch B8 mục 5).
- Tùy chọn B6: đo worker trên CPU/cpuset riêng với API nếu cần xác minh có thể đạt QA-P4 (mục 10.7); `b6r` đã hoàn tất nhưng SCHED_IDLE chưa đạt ổn định.
- Tùy chọn B5: nghiên cứu giới hạn tốc độ BCrypt nếu nhóm cần theo đuổi QA-R1; cần đo rõ đánh đổi giữa bảo vệ API và số đăng nhập hợp lệ được phục vụ.
- Tùy chọn B7: nghiên cứu lưu delta nếu cần đạt mục tiêu dung lượng QA-ST1; ước tính tiết kiệm hiện tại chưa được benchmark và cần ADR cùng đánh giá tác động tới snapshot/restore.
- Tùy chọn: ma trận `tune`; số liệu `b3` cho thấy pool không phải nút thắt, còn virtual threads chưa được đánh giá riêng.
