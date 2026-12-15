# Bộ đo hiệu năng (pha 2)

Thư mục này dựng lại phép đo hiệu năng cho pha 2: cùng một máy (Kaggle Notebook CPU), cùng dữ liệu, cùng kịch bản, chạy lại được từ một notebook trắng. Lý do cho từng lựa chọn nằm trong [ADR-0001](../docs/adr/0001-phuong-phap-do.md); kết quả đánh giá hiện trạng nằm trong [danh-gia-hien-trang.md](../docs/pha-2/danh-gia-hien-trang.md).

```
bench/
├── kaggle/
│   ├── diagramio-bench.ipynb  notebook để tải lên Kaggle, gọi các script dưới đây
│   ├── setup.sh               cài PostgreSQL 16, Redis 7.4, Nginx, JDK 21, k6, async-profiler; cấu hình PostgreSQL
│   ├── env.sh                 phiên bản cố định, thư mục, bố trí CPU, hàm dùng chung (kể cả nhiều instance, Nginx)
│   ├── env_report.sh          ghi cấu hình máy và phần mềm của phiên đo (env.txt)
│   ├── build.sh               build jar của một ref git (tag, commit)
│   ├── prepare_data.sh        tạo CSDL mẫu: schema bằng Flyway của app, dữ liệu sinh xác định
│   ├── migrate_template.sh    CSDL mẫu thứ hai cho jar có migration mới hơn: chép, chạy migration một lần, ghi thời gian
│   ├── run_one.sh             một lần đo: reset CSDL và Redis, chạy app (hoặc N instance sau Nginx) và worker xuất
│   │                          sơ đồ, thu số liệu, chạy k6, gây sự cố của W7, W6k
│   ├── app-bench.yml          cấu hình thêm cho app khi đo (B5: địa chỉ client giả lập, giới hạn theo địa chỉ cao;
│   │                          B6: giới hạn số job xuất đang chờ cao)
│   ├── explain.sh             EXPLAIN (ANALYZE, BUFFERS) các truy vấn danh sách, tìm kiếm, link, lịch sử
│   └── run_matrix.sh          chạy cả một ma trận đo (b12, b3, b4, b4r, b5, b6, b6r, b7, b8, final, tune, m0, quick) rồi tổng hợp
│                              báo cáo
├── seed/gen.py                sinh dữ liệu xác định theo seed (CSV cho COPY, fixture cho k6)
├── k6/                        kịch bản tải: w1.js (chuỗi của pha 1), w2.js (hỗn hợp đọc/ghi; W3 = W2 sơ đồ lớn;
│                              W5 = W2 cộng bão đăng nhập của lib/storm.js; W6 = W2 cộng đợt xuất của lib/exports.js),
│                              history.js (WH: sinh lịch sử phiên bản cho B7), collab.js (W4: nhiều người cùng sửa
│                              một sơ đồ, PUT cả sơ đồ hoặc PATCH thao tác cộng WebSocket STOMP, cho B8)
├── collect/                   thu số liệu phía server: CPU theo tiến trình, Prometheus của app, thống kê PostgreSQL
├── analysis/                  report.py: gộp một phiên thành report.md, summary.csv, biểu đồ; nginx_timeline.py:
│                              dòng thời gian từng giây từ log truy cập của Nginx (W7)
└── results/                   kết quả các phiên đo (chỉ commit bản tóm tắt, xem cuối file)
```

Số câu SQL mỗi request không phụ thuộc phần cứng nên được đo bằng test, không cần Kaggle:

```bash
./mvnw test -Dtest=SqlPerRequestE2eTest     # cần Docker; bảng ghi ra target/bench/sql-per-request.md
```

## 1. Chạy trên Kaggle

1. Tạo notebook mới trên Kaggle, chọn **File → Import Notebook** và tải lên [kaggle/diagramio-bench.ipynb](kaggle/diagramio-bench.ipynb).
2. Trong **Settings**: Accelerator là **None** (CPU), bật **Internet** (cần để cài gói và clone repo).
3. Ở ô đầu tiên, đặt `REPO_URL`, `REF` (commit hoặc tag có thư mục `bench/`), `MATRIX` và `REPS`.
4. Chạy ở chế độ nền để không phụ thuộc trình duyệt: **Save Version → Save & Run All (Commit)**. Thời gian (giới hạn của Kaggle là 12 giờ):
   - `b12`: C0 (`v2.0-m0`), C1 (B1, `v2.1-b1`), C2 (B2, cache `local`), C3 (B2, cache `two-level`) xen kẽ: khoảng 6,5-7 giờ với `REPS=3`, 4,7 giờ với `REPS=2` (phiên `20261126-144513-b12`);
   - `b3`: phần đóng góp của B3 (cache token chia sẻ) trên nền B2, cùng một jar bật/tắt bằng `diagramio.cache.share-tokens`: C2, C3 (không cache token) so với C2b3, C3b3; W2 400 và 700 req/s, sức chứa, warm-up 180 giây; khoảng 3,5 giờ với `REPS=2`;
   - `b4`: mở rộng ngang (B4): C3 (một app nghe thẳng) so với C4x1, C4x2, C4x3 (1, 2, 3 instance sau Nginx), cùng tổng heap và tổng số kết nối CSDL; W2 400, 700 req/s (warm-up tăng dần) và sức chứa; W7 và W7r ở C4x3; 3,7 giờ với `REPS=2` (phiên `20261128-050730-b4`);
   - `b4r`: đo lại B4 sau ba sửa đổi phiên `b4` cho thấy cần (Nginx giữ body trong bộ nhớ, khởi động lại cuốn chiếu chờ JVM ấm, heap riêng cho mỗi instance): C3, C4x1, C4x3 (heap chia đều như `b4`), C4x3h (mỗi instance 2 GB); W2 400 req/s và sức chứa; W7 ở C4x3h; W7r ở C4x3 và C4x3h; khoảng 3,5-4 giờ với `REPS=2`;
   - `b5`: bảo vệ phần đăng nhập (B5): một instance sau Nginx, C4x1 (cờ B5 tắt) so với C5 (giới hạn tần suất thật, bulkhead mặc định: 1 phép băm cùng lúc trên 3 CPU) và C5n2 (bulkhead 2); W5 (W2 400 req/s cộng bão đăng nhập 100 lần/giây trong 60 giây giữa pha đo) ở cả ba, W2 400 req/s ở C4x1 và C5; khoảng 1,5 giờ với `REPS=2`;
   - `b6`: xuất sơ đồ (B6): một instance sau Nginx, C6s (vẽ ngay trong request) so với C6 (hàng đợi, 1 worker) và C6w2 (2 worker); W6 (W2 400 req/s cộng 30 yêu cầu xuất PNG sơ đồ lớn rải trong 10 giây từ giây 60 của pha đo) ở cả ba, W6k (giết worker 1 giữa đợt xuất) ở C6w2; khoảng 1,5 giờ với `REPS=2`;
   - `b6r`: đo lại B6 với worker hạ ưu tiên bằng SCHED_IDLE thay vì `nice 10` (phiên `b6`: p95 của API trong đợt xuất vẫn tăng 64% với 1 worker): C6 (1 worker `nice 10`, mốc trong cùng phiên), C6i (1 worker SCHED_IDLE), C6w2i (2 worker SCHED_IDLE); W6 như `b6`; khoảng 1 giờ với `REPS=2`;
   - `b7`: lưu phiên bản theo nội dung (B7): C6 (`v2.6.1`, mỗi phiên bản một bản sao `data`) so với C7 (khử trùng lặp theo hash, nén pglz như trước) và C7z (như C7, CSDL nén giá trị mới bằng LZ4); WH (1.000 sơ đồ × 50 vòng sửa 2% rồi lưu, khôi phục sau mỗi 5 vòng: dung lượng của QA-ST1) và W3 20 req/s ở cả ba, W2 400 req/s ở C6, C7; CSDL mẫu của C7, C7z chạy migration V7 một lần (`template-C7.txt`); khoảng 2,5 giờ với `REPS=2`;
   - `b8`: cộng tác theo thao tác (B8): W4 với 20 và 50 người cùng sửa một sơ đồ cỡ M; C7 (`v2.7.1`, cách trước B8: đọc rồi PUT cả sơ đồ, 409 thì thử lại) so với C8 (PATCH một thao tác, thay đổi của người khác qua WebSocket STOMP) và C8x3 (như C8 qua 3 instance sau Nginx, sự kiện đi qua Redis pub/sub); W2 400 req/s ở C7, C8; CSDL mẫu của C8 chạy migration V9 (`diagram_ops`) một lần; khoảng 2 giờ với `REPS=2`;
   - `final`: lượt tổng kết C0 (`v2.0-m0`) so với Cf (`v2.8.1`, một instance sau Nginx, cache hai tầng), đồng thời đo Cf3h (`v2.8.1`, 3 instance heap 2 GB mỗi instance) cho W7, W7r và W4. W1–W3 chạy trên C0 và Cf; W4 kiểm tra thứ tự sự kiện sau bản sửa ở `v2.8.1`; W7r kiểm tra khởi động cuốn chiếu sau khi JVM đã ấm. C0 và Cf dùng cùng 12 kết nối CSDL tổng thể; CSDL mẫu của Cf chạy migration V2–V9 một lần. Mỗi phép đo 2 lần, dự kiến 4–5 giờ;
   - `tune`: tinh chỉnh runtime của B1 (pool Hikari 20, virtual threads), khoảng 1,5 giờ;
   - `m0`: chỉ C0, khoảng 3,5 giờ.
5. Khi xong, tải `results.tgz` trong tab **Output**, giải nén vào `bench/results/` của repo, rồi commit các file tóm tắt (mục 5).

Nên chạy `quick` trước (khoảng 30 phút: cây làm việc ở ba chế độ cache `none`, `local`, `two-level`, hai instance sau Nginx với cả hai kiểu sự cố của W7, một instance với giới hạn thật của B5 cho W5, xuất sơ đồ của B6 qua hàng đợi với 2 worker (W6, W6k) và trong request (W6), một lịch sử phiên bản nhỏ của B7 (WH), W4 của B8 ở cả hai cách (PUT ở C3, PATCH qua hai instance ở C4x2), kèm EXPLAIN) để chắc môi trường ổn, rồi mới chạy ma trận thật. Mỗi phiên tự ghi `env.txt` (CPU, cgroup, phiên bản phần mềm) vì máy Kaggle có thể khác nhau giữa các phiên; so sánh hai cấu hình thì chạy chúng trong **cùng một phiên** (run_matrix.sh tự xen kẽ).

## 2. Chạy thử trên máy (Docker)

Kaggle không chạy được Docker, nên các script cài trực tiếp lên máy. Để thử trên máy dev mà không cài gì vào máy, chạy chúng trong một container Ubuntu (giống Kaggle: root, không có systemd):

```bash
docker run -d --name diagramio-bench --shm-size=1g -v "$(pwd):/repo:ro" ubuntu:24.04 sleep infinity
docker exec diagramio-bench git config --global --add safe.directory '*'
docker exec -e PG_SHARED_BUFFERS=1GB -e PG_EFFECTIVE_CACHE=2GB diagramio-bench bash /repo/bench/kaggle/setup.sh
docker exec -e RESULTS_DIR=/tmp/results -e JVM_HEAP=1g -e PG_SHARED_BUFFERS=1GB \
  diagramio-bench bash /repo/bench/kaggle/run_matrix.sh quick
docker cp diagramio-bench:/tmp/results ./bench-results-local    # xem report.md trong thư mục phiên
```

- `quick` build từ cây làm việc hiện tại (`WORKTREE`), kể cả thay đổi chưa commit; trên Kaggle các ma trận thật luôn dùng tag hoặc commit.
- Container không phân giải được tên miền (ví dụ `Could not resolve host`) thì thêm `--dns 1.1.1.1` vào `docker run`.
- Trên Windows (Git Bash) đặt `export MSYS_NO_PATHCONV=1` trước các lệnh `docker exec`, nếu không đường dẫn `/repo/...` bị đổi thành đường dẫn Windows.
- Máy ít RAM thì giảm `PG_SHARED_BUFFERS` và `JVM_HEAP` như trên. Số liệu đo trên máy dev chỉ để thử bộ đo, không đưa vào báo cáo: pha 2 chỉ so sánh trên Kaggle.

## 3. Phép đo

| Kịch bản | Mô tả | Mô hình tải |
|---|---|---|
| W1 | Chuỗi 6 request của pha 1: tạo sơ đồ, sửa, lưu phiên bản, khôi phục, tạo link, mở link | Đóng: 10, 50, 100 VU không nghỉ, như pha 1 |
| W2 | Hỗn hợp 85% đọc / 15% ghi trên dữ liệu 50.000 sơ đồ, sơ đồ "nóng" theo phân bố Zipf | Mở: tốc độ đến cố định 200, 500, 800 req/s; và tăng dần từng bậc để tìm sức chứa |
| W3 | W2 chỉ trên sơ đồ 500 KB - 1,5 MB | Mở: 20, 50 req/s; và tìm sức chứa |
| W4 | `level` người cùng sửa một sơ đồ cỡ `COLLAB_SIZE` (M, khoảng 50 KB, 123 node), mỗi người một node, trung bình `COLLAB_INTERVAL` ms một lần (1000, ±`COLLAB_JITTER` = 50%, lịch có seed `COLLAB_SEED`), chung một link quyền sửa. `COLLAB_MODE=put`: đọc sơ đồ mới nhất, PUT cả sơ đồ, 409 thì đọc lại và thử lại; `patch`: một thao tác qua `PATCH /diagrams/{id}/content`, thay đổi của người khác tới qua WebSocket STOMP. Mỗi người tối đa một lần sửa đang chạy (tới lượt mà lần trước chưa xong thì bỏ lượt) | Đóng: 20, 50 người sửa (mỗi người một VU suốt lần chạy) |
| W5 | W2 cộng một cơn bão đăng nhập `STORM_RATE` lần/giây (mặc định 100) trong `STORM_DURATION` giây (60) từ giây `STORM_AT` (60) của pha đo; ba loại client (dưới bảng) | Mở: W2 400 req/s, bão 100 lần/giây |
| W6 | W2 cộng `EXPORT_COUNT` yêu cầu xuất (mặc định 30) `EXPORT_FORMAT` (PNG) các sơ đồ cỡ `EXPORT_SIZE` (L: 0,5-1,5 MB) rải đều trong `EXPORT_SPREAD` giây (10) từ giây `EXPORT_AT` (60) của pha đo; W6k: như W6, giết worker 1 bằng `kill -9` 5 giây sau khi đợt xuất bắt đầu | Mở: W2 400 req/s |
| W7 | W2 qua 3 instance sau Nginx; `kill -9` instance 1 ở giây 60 của pha đo, bật lại ở giây 120 | Mở: 400 req/s |
| WH | Sinh lịch sử phiên bản qua API (B7, QA-ST1): `HISTORY_DIAGRAMS` sơ đồ mới (1.000; 80% S, 18% M, 2% L), mỗi sơ đồ `HISTORY_ROUNDS` vòng (50) sửa khoảng `HISTORY_EDIT` số node (2%) bằng PUT rồi lưu phiên bản, khôi phục một phiên bản cũ hơn sau mỗi `HISTORY_RESTORE_EVERY` vòng (5) rồi sửa tiếp từ đó. Nội dung lấy từ bộ sinh có seed (`HISTORY_SEED`) theo số thứ tự sơ đồ: mọi cấu hình làm đúng cùng một việc | Đóng: 16 VU, chạy tới khi xong việc (không theo `MEASURE`); `WARMUP` giây đầu không tính vào độ trễ |
| W7r | W2 qua 3 instance; từ 1/6 pha đo, lần lượt từng instance: Nginx thôi gửi, tắt êm, khởi động lại, nhận lại traffic, rồi chờ `ROLL_SETTLE` giây trước instance kế tiếp | Mở: 400 req/s; `b4`: pha đo 300 giây, chờ 5 giây; `b4r`: 420 giây, chờ 60 giây |

Mức tải theo ma trận: `m0` dùng đúng bảng trên. `b12` dùng W1 50 VU; W2 200, 400 req/s và sức chứa (bậc 100); W3 20 req/s và sức chứa (bắt đầu 10, bậc 20 req/s, để các cấu hình có cache vẫn vừa thời gian của phiên). `b3` dùng W2 400, 700 req/s và sức chứa. `b4` dùng W2 400, 700 req/s và sức chứa ở cả bốn cấu hình, W7 và W7r chỉ ở C4x3 (dòng `ONLY=` của ma trận). `b4r` bỏ mức 700 (sức chứa đã cho thấy vùng quá tải) để có thời gian cho W7r dài hơn.

Cơn bão của W5 (`k6/lib/storm.js`, [ADR-0007](../docs/adr/0007-bao-ve-dang-nhap.md)): mọi tài khoản đều có thật, mật khẩu sai vẫn tốn một phép băm khi không bị chặn. Địa chỉ client giả lập bằng header `X-Bench-Client-Ip`, app chỉ đọc nó khi được cấu hình (`kaggle/app-bench.yml`, chỉ ở bộ đo).

| Loại | Tỉ lệ (biến) | Ai, từ đâu | Cơ chế của B5 phải xử lý |
|---|---|---|---|
| `stuffing` | 40% (`STORM_STUFFING`) | dò mật khẩu bằng danh sách email lộ ra từ nơi khác (các user mà W2 không dùng, fixture `idle_users`), từ `STORM_BOTS` (4) địa chỉ | giới hạn theo địa chỉ (20 lần mỗi phút) |
| `spray` | 30% (`STORM_SPRAY`) | dò mật khẩu của `STORM_VICTIMS` (20) tài khoản, mỗi lần từ một địa chỉ khác trong `STORM_ADDRESSES` (3.000) | giới hạn số lần sai theo email (5 lần) |
| `rush` | 30% | người dùng thật (các user của W2) cùng đăng nhập lại một lúc, đúng mật khẩu, mỗi người một địa chỉ | không giới hạn nào chặn; bulkhead của BCrypt giữ CPU lại cho các endpoint khác (503 khi chờ quá 1 giây) |

Request của W2 trong W5 được gắn cửa sổ `before`, `during`, `after` cơn bão và ô 10 giây, để báo cáo so p95 trước và trong bão (QA-R1: tăng không quá 20%) và vẽ p95 theo thời gian. Request của cơn bão có pha riêng (`storm`), không lẫn vào số liệu của W2. Số liệu phía server: `diagramio_rate_limit_total`, `diagramio_password_hashing_active`, `_rejected_total`. Các kịch bản khác đăng nhập trước khi đo, mỗi user một địa chỉ giả lập, và chờ `Retry-After` rồi thử lại khi gặp 429 hay 503.

Đợt xuất của W6 (`k6/lib/exports.js`, [ADR-0008](../docs/adr/0008-xuat-so-do-bat-dong-bo.md)): mỗi yêu cầu một sơ đồ khác nhau, do chính chủ sơ đồ xuất. App chạy bản bất đồng bộ (mặc định) thì k6 gửi `POST /diagrams/{id}/exports`, hỏi trạng thái theo `Retry-After` tới khi xong rồi tải file; app chạy `diagramio.export.mode=sync` (cấu hình C6s) thì k6 gọi `GET /diagrams/{id}/export`, vẽ ngay trong request. `export_duration` là thời gian từ lúc gửi yêu cầu tới lúc tải xong file, đúng thứ người dùng chờ; quá `EXPORT_TIMEOUT` giây (150) thì tính là quá giờ. Request của W2 được gắn cửa sổ `before`, `during`, `after` (cửa sổ "trong" kéo `EXPORT_WINDOW` giây, mặc định 60, để gồm cả lúc worker còn vẽ) và ô 10 giây như W5; request của đợt xuất có pha riêng (`export`) theo loại (`request`, `poll`, `download`).

Worker (`run_one.sh --workers N`, `WORKERS_<cấu hình>`): cùng jar với app, profile `worker`, khởi động sau app (app đã chạy migration), chạy trên CPU của hệ thống được đo với độ ưu tiên thấp (`WORKER_SCHED`: `nice` là `nice -n WORKER_NICE`, mặc định 10; `idle` là SCHED_IDLE qua `chrt --idle 0`, kiểm tra lại trên tiến trình thật sau khi khởi động, `meta.json` ghi `worker_sched`), heap riêng (`WORKER_JVM_OPTS`, 1 GB), `WORKER_THREADS` luồng vẽ (1). Worker nhận các tham số `--diagramio.export.*` của cấu hình (`APP_ARGS`, ví dụ `--diagramio.export.lease=15s` của quick: hạn giữ việc do worker lấy job đặt), không nhận phần còn lại (cache, pool là của app). `procstat.csv` có nhóm `worker` riêng, không cộng vào app.

Tỉ lệ thao tác của W2 (đổi bằng biến `MIX`, JSON):

| Đọc (85%) | % | Ghi (15%) | % |
|---|---|---|---|
| Chủ mở sơ đồ | 25 | Sửa sơ đồ (PUT) | 8 |
| Chủ mở lại, gửi `If-None-Match` nếu có ETag | 10 | Lưu phiên bản | 3 |
| Mở link `GET /shares/{token}` | 12 | Khôi phục phiên bản | 2 |
| Đọc sơ đồ kèm `X-Share-Token` | 10 | Tạo link chia sẻ | 2 |
| Khách đọc sơ đồ công khai | 5 | | |
| Danh sách sơ đồ của tôi / tìm theo tên | 6 / 4 | | |
| Danh sách công khai | 5 | | |
| Lịch sử phiên bản / xem một phiên bản | 6 / 2 | | |

Quy ước chung (giải thích trong ADR-0001):

- Mỗi lần chạy: chép CSDL mẫu, nạp vào bộ đệm, checkpoint, khởi động JVM mới; warm-up không tính (180 giây từ ma trận `b3`; `m0`, `b12` giữ 60 giây như lúc đo), đo 180 giây; lặp 3 lần, báo cáo trung vị và min–max. Từ `b4`, tốc độ cố định tăng dần từ 50 req/s lên mức yêu cầu trong 90 giây đầu warm-up (`WARMUP_RAMP`): JVM nguội nhận ngay 700 req/s thì quá tải nhiều phút (phiên `b3`). Báo cáo cảnh báo khi CPU app ở phần ba đầu pha đo cao hơn phần ba cuối quá 25% (JVM chưa ấm hết) và khi có lệnh Redis lỗi.
- Mô hình tải mở: mỗi iteration của k6 là đúng một request, nên tốc độ đến chính là request/giây; thời gian chậm không làm giảm tải gửi tới (không bị coordinated omission).
- Sức chứa: tăng 100 req/s mỗi bậc 30 giây (bỏ 6 giây đầu mỗi bậc); kết quả là bậc cuối cùng còn đạt **p95 ≤ 100 ms, lỗi < 1%, đạt ≥ 95% tốc độ yêu cầu**. Một bậc vượt p95 1 giây hoặc lỗi 5% thì dừng sớm.
- 3 vCPU cho hệ thống được đo (app, PostgreSQL, Redis, Nginx), 1 vCPU cho k6 và bộ thu số liệu (`taskset`). Báo cáo cảnh báo khi k6 dùng quá 80% CPU của nó.
- Nhiều instance (`--instances N`, cấu hình C4x*): Nginx nghe ở cổng API như app khi chạy một mình, nên k6 không đổi gì; instance i nghe cổng API + i, cổng quản trị + i. Tổng số kết nối CSDL (`POOL_TOTAL`) chia đều cho các instance. Heap: `HEAP_<cấu hình>=split` (mặc định) chia đều `JVM_HEAP`, hoặc một kích thước (ví dụ `2g`) cho mỗi instance; phiên `b4` cho thấy 682 MB mỗi instance không đủ (G1 phải Full GC khi có tải). Cấu hình Nginx sinh từ đúng `deploy/nginx/http.conf` và `server.conf` của docker-compose ([ADR-0006](../docs/adr/0006-mo-rong-ngang-san-sang.md)).
- Xuất sơ đồ (B6): `kaggle/app-bench.yml` đặt giới hạn số job đang chờ mỗi người rất cao (đợt xuất của W6 có thể gồm nhiều sơ đồ của cùng một chủ); hạn giữ việc giữ mặc định 60 giây, nên ở W6k job của worker bị giết được lấy lại sau khoảng một phút. Ma trận `quick` hạ hạn giữ việc xuống 15 giây cho vừa pha đo ngắn.
- Giới hạn tần suất (B5): mọi request của bộ đo đến từ một máy, nên `kaggle/app-bench.yml` (nạp cho mọi cấu hình qua `BENCH_APP_ARGS`) đặt giới hạn theo địa chỉ rất cao và bật header địa chỉ giả lập; giới hạn số lần sai theo email giữ như thật. Chỉ cấu hình C5 của ma trận `b5` đặt lại giới hạn thật trên dòng lệnh (tham số dòng lệnh thắng file này). Bulkhead của BCrypt bật ở mọi cấu hình từ B5 (đăng nhập của các kịch bản khác chỉ xảy ra trước pha đo).
- W2, W3: mỗi VU chỉ ghi vào phân vùng sơ đồ của riêng nó và tự đếm version, nên 409 không phải do tranh chấp; tranh chấp thật để dành cho W4. Có 409 thì hoặc VU nhớ sai version, hoặc server so với một bản cũ trong cache (phiên `b12` ở C3, đã sửa: [kết quả](../docs/pha-2/ket-qua.md)).

Biến môi trường hay dùng (đầy đủ trong `kaggle/env.sh`, `k6/lib/config.js`):

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `REF_<cấu hình>` | theo ma trận (b12: `C0=v2.0-m0`, `C1=v2.1-b1`, `C2=C3=HEAD`) | git ref build cấu hình đó; cùng ref chỉ build một lần |
| `ARGS_<cấu hình>` | theo ma trận (b12: `C2=--diagramio.cache.mode=local`, `C3=--diagramio.cache.mode=two-level`) | tham số thêm cho app của cấu hình đó |
| `INSTANCES_<cấu hình>` | theo ma trận (b4: `C4x1=1`, `C4x2=2`, `C4x3=3`, còn lại 0) | số instance sau Nginx; 0 = một app nghe thẳng cổng API |
| `WORKERS_<cấu hình>` | theo ma trận (b6: `C6=1`, `C6w2=2`, còn lại 0) | số tiến trình worker xuất sơ đồ |
| `WORKER_SCHED_<cấu hình>` | theo ma trận (b6r: `C6i`, `C6w2i` là `idle`), không có thì `WORKER_SCHED` | cách hạ ưu tiên của worker: `nice` hoặc `idle` |
| `DB_SETTINGS_<cấu hình>` | theo ma trận (b7: `C7z=default_toast_compression=lz4`) | cấu hình của CSDL cho lần chạy, các cặp `tên=giá_trị` cách nhau bằng dấu cách, áp bằng `ALTER DATABASE` trên bản chép trước khi app khởi động |
| `MIGRATE_TEMPLATES` | 0 (b7: 1) | 1: jar khác jar của cấu hình đầu tiên có CSDL mẫu riêng đã chạy migration của nó (`migrate_template.sh`, kết quả ở `template-<cấu hình>.txt`), thay vì để Flyway chạy migration ở đầu mỗi lần đo |
| `REPS`, `WARMUP`, `MEASURE` | theo ma trận (b3, b4: 2, 180, 180) | số lần lặp, giây warm-up, giây đo |
| `WARMUP_RAMP`, `RAMP_FROM` | 0 (b4: 90), 50 | tốc độ cố định: số giây đầu warm-up tăng dần từ `RAMP_FROM` req/s lên mức yêu cầu |
| `POOL_TOTAL` | 12 | tổng số kết nối CSDL, chia đều cho các instance |
| `HEAP_<cấu hình>` | theo ma trận (b4r: `C4x3h=2g`, còn lại `split`) | heap mỗi instance: `split` chia đều `JVM_HEAP`, hoặc một kích thước |
| `ROLL_SETTLE` | 60 (b4: 5) | W7r: số giây chờ sau khi instance vừa khởi động nhận lại traffic, trước instance kế tiếp |
| `STORM_RATE`, `STORM_AT`, `STORM_DURATION` | 100, 60, 60 | W5: lần đăng nhập mỗi giây của cơn bão, giây bắt đầu trong pha đo, độ dài |
| `STORM_STUFFING`, `STORM_SPRAY`, `STORM_VICTIMS`, `STORM_BOTS`, `STORM_ADDRESSES`, `STORM_MAX_VUS` | 0.4, 0.3, 20, 4, 3000, 400 | W5: thành phần của cơn bão (bảng ở trên), số VU tối đa của cơn bão |
| `EXPORT_COUNT`, `EXPORT_AT`, `EXPORT_SPREAD`, `EXPORT_WINDOW` | 30, 60, 10, 60 | W6: số yêu cầu xuất, giây bắt đầu trong pha đo, số giây rải các yêu cầu, độ dài cửa sổ "trong đợt xuất" |
| `EXPORT_FORMAT`, `EXPORT_SIZE`, `EXPORT_TIMEOUT` | `png`, `L`, 150 | W6: định dạng, cỡ sơ đồ được xuất, giây tối đa cho một yêu cầu xuất |
| `HISTORY_DIAGRAMS`, `HISTORY_ROUNDS`, `HISTORY_RESTORE_EVERY`, `HISTORY_EDIT`, `HISTORY_SEED`, `HISTORY_MAX_DURATION` | 1000, 50, 5, 0.02, 20261207, `3h` | WH: số sơ đồ, số vòng sửa rồi lưu mỗi sơ đồ, khôi phục sau mỗi bao nhiêu vòng (0: không), tỉ lệ node sửa mỗi vòng, seed, thời gian tối đa |
| `COLLAB_MODE`, `COLLAB_SIZE`, `COLLAB_INTERVAL`, `COLLAB_JITTER`, `COLLAB_SEED` | `patch`, `M`, 1000, 0.5, 20261212 | W4: cách sửa (`put` với cấu hình trước B8), cỡ sơ đồ, khoảng trung bình giữa hai lần sửa của một người (ms), độ lệch ngẫu nhiên của khoảng đó, seed của lịch sửa |
| `COLLAB_MAX_RETRIES`, `COLLAB_HEARTBEAT` | 10, 10000 | W4: số lần thử lại sau 409 (put), heartbeat STOMP client đề nghị (ms, patch) |
| `WORKER_SCHED`, `WORKER_NICE`, `WORKER_THREADS`, `WORKER_JVM_OPTS` | `nice`, 10, 1, `-Xms512m -Xmx1g -XX:+UseG1GC` | worker xuất sơ đồ: cách hạ ưu tiên (`nice` hoặc `idle`), mức nice, số luồng vẽ, cờ JVM |
| `SCALE` | 1.0 | quy mô dữ liệu (1.0 = 2.000 user, 50.000 sơ đồ, ~150.000 phiên bản) |
| `SUT_CPUS`, `LOADGEN_CPUS` | 3 CPU đầu, CPU thứ 4 | bố trí CPU |
| `JVM_HEAP` | `2g` | heap cố định (`-Xms` = `-Xmx`) |
| `PG_SHARED_BUFFERS` | `4GB` | bộ đệm PostgreSQL (CSDL mẫu ở scale 1 khoảng 1,1 GB) |
| `REDIS_PORT`, `REDIS_MAXMEMORY`, `REDIS_VERSION` | `6379`, `2gb`, `7.4` | Redis cho cache L2 (chạy trên CPU của hệ thống được đo, không ghi đĩa, xóa sạch trước mỗi lần đo) |

## 4. Số liệu thu được

Mỗi lần chạy có một thư mục `<cấu hình>_<kịch bản>_<mô hình><mức>_r<lần>/`:

| File | Nội dung |
|---|---|
| `meta.json` | commit, tham số của k6 và của app, thời điểm, mã thoát của k6 |
| `k6-summary.json` | độ trễ, throughput, lỗi theo pha đo, theo thao tác, theo bậc tải |
| `procstat.csv` | CPU và bộ nhớ theo nhóm tiến trình (app, PostgreSQL, Redis, Nginx, k6; với nhiều instance, app là tổng và có thêm `app_<cổng>` cho từng instance), steal, độ bận từng CPU, mỗi 5 giây |
| `prom.csv` | số liệu của app (`/actuator/prometheus` trên cổng quản trị 127.0.0.1:9090): thời gian xử lý theo endpoint, pool kết nối, luồng Tomcat, GC, trúng/trượt cache L1 và L2; với nhiều instance, mỗi dòng có nhãn `inst=<cổng quản trị>` |
| `pg_stat_*.csv` | câu SQL tốn thời gian nhất, số transaction, khối đọc (kể cả khối TOAST chứa cột `data`), checkpoint, số dòng thêm vào từng bảng |
| `pg_table_sizes_before.csv`, `pg_table_sizes.csv` | kích thước từng bảng (tổng, heap, TOAST) ngay trước k6 và sau khi app dừng: phần tăng của bảng phiên bản (B7) |
| `flame.html` | flame graph CPU (chỉ lần chạy có `--profile`; với nhiều instance là của instance 1) |
| `nginx.conf`, `timeline.csv` | chỉ khi có Nginx: cấu hình đã dùng; dòng thời gian từng giây từ log truy cập (request, lỗi, 409, p50/p99, request Nginx gửi lại sang instance khác, request mỗi instance) |
| `incidents.csv` | chỉ W7, W7r, W6k: thời điểm từng sự kiện (kill, bật lại, sẵn sàng; thôi gửi, tắt êm, nhận lại traffic; giết worker); báo cáo tính từ đó thời gian ổn định lại, thời gian khởi động của từng instance, và vẽ CPU từng instance |
| `export_jobs.csv` | chỉ W6, W6k bản bất đồng bộ: từng job xuất (định dạng, trạng thái, số lần thử, cỡ nội dung và file, thời gian chờ trong hàng đợi, thời gian vẽ, tổng) theo đồng hồ của CSDL |
| `worker-<i>.log`, `gc-worker-<i>.log` | chỉ khi có worker: log và GC của từng worker |

Với W5, `k6-summary.json` có thêm p95 của W2 theo cửa sổ (trước, trong, sau bão) và theo ô 10 giây, số lần đăng nhập của cơn bão theo loại và kết quả (200, 401, 429, 503, lỗi). Với W6: p95 của W2 theo cửa sổ và ô 10 giây như W5, `export_duration` (p50, p95, max), số yêu cầu xuất theo kết quả (có file, lỗi, 429, quá giờ), độ trễ và số request của đợt xuất theo loại. Với WH: số sơ đồ xong và dừng giữa chừng, số phiên bản lưu và sao lưu khi khôi phục, byte data gửi lên, độ trễ theo thao tác và cỡ sơ đồ, lúc lần lặp cuối xong. Với W4: số lần sửa theo kết quả (xong, hỏng, bỏ lượt), tỉ lệ 409 trên số lần ghi, byte body gửi và nhận, `collab_edit_duration` (từ lúc sửa tới khi server xác nhận), `collab_propagation` (từ lúc sửa tới lúc một người khác thấy, mỗi cặp lần sửa và người nhận một mẫu), version bị hụt hay sai thứ tự trong dòng sự kiện, lỗi WebSocket, và số version sơ đồ tăng thêm (teardown) để so với số lần sửa xong.

Ở mức phiên, ma trận có `MIGRATE_TEMPLATES=1` ghi `template-<cấu hình>.txt`: dòng Flyway (migration nào, mất bao lâu), thời gian app khởi động gồm cả migration, kích thước từng bảng trước và sau.

Ở mức phiên còn có `explain-<cấu hình>.txt` (kế hoạch đầy đủ) và `explain-<cấu hình>.tsv` (tóm tắt) khi ma trận có EXPLAIN.

`report.py` gộp chúng thành `report.md` (bảng, biểu đồ, kiểm tra tính hợp lệ, tỉ lệ trúng cache, tỉ lệ 304, bảng EXPLAIN; với W7: lỗi trong cửa sổ sự cố, thời gian hồi phục, p99 trước, trong và sau sự cố, biểu đồ dòng thời gian; với W5: p95 của W2 trước, trong, sau bão và QA-R1, kết quả từng loại đăng nhập, số lần sai được kiểm tra mỗi tài khoản bị dò, phép băm chạy cùng lúc, biểu đồ p95 theo thời gian; với W6: p95 của W2 trước, trong, sau đợt xuất và QA-P4, thời gian tới khi có file, thời gian chờ hàng đợi và thời gian vẽ, job thử lại, số job mỗi phút, CPU worker, luồng Tomcat bận, biểu đồ p95 theo thời gian; với mọi lần chạy có lưu phiên bản: dung lượng tăng thêm của `diagram_versions` và `diagram_contents`, byte cho mỗi phiên bản so với cấu hình đầu và QA-ST1, và với WH độ trễ theo thao tác và cỡ sơ đồ, migration của CSDL mẫu; với W4: số lần sửa xong mỗi giây, tỉ lệ 409, byte gửi và nhận mỗi lần sửa, thời gian xác nhận, độ trễ lan truyền và QA-C1, CPU từng thành phần, kiểm tra toàn vẹn, biểu đồ) và `summary.csv` (một dòng mỗi lần chạy).

## 5. Lưu kết quả vào repo

Commit thư mục phiên trong `bench/results/` gồm `report.md`, `summary.csv`, `charts/`, `env.txt`, `manifest.json`, `configs.txt` và các file nhỏ của từng lần chạy. Log thô và `prom.csv` (lớn) bị `bench/results/.gitignore` loại ra; mọi con số trong báo cáo đã có trong `summary.csv`.

## 6. Thêm một cấu hình mới

1. Gắn tag cho bản cải tiến (ví dụ `v2.1-b1`). Cải tiến bật/tắt được bằng cờ thì không cần tag riêng: dùng cùng một ref với tham số khác (như C2, C3 của `b12`).
2. Trong `kaggle/run_matrix.sh`, thêm ma trận mới: `CONFIGS`, `DEFAULT_REF`, `DEFAULT_ARGS`, `DEFAULT_INSTANCES` (nếu chạy sau Nginx) và kịch bản cần so sánh (`ONLY=` để một dòng chỉ chạy ở vài cấu hình). Cấu hình đầu tiên (mốc cũ nhất) tạo schema của CSDL mẫu.
3. Các cấu hình chạy xen kẽ trong cùng phiên; cấu hình nào có migration mới thì Flyway tự chạy khi app khởi động trên bản chép của CSDL mẫu. Migration nặng (viết lại bảng lớn như V7) thì đặt `MIGRATE_TEMPLATES=1`: nó chạy một lần trên CSDL mẫu riêng của jar đó và thời gian được ghi lại, thay vì ở mỗi lần đo. Ghi đè từng cấu hình khi chạy bằng `REF_<cấu hình>`, `ARGS_<cấu hình>`, `DB_SETTINGS_<cấu hình>`.
4. Cải tiến nào đổi số câu SQL thì sửa con số trong `SqlPerRequestE2eTest` cùng PR.
