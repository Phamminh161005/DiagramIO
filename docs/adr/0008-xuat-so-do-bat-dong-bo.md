# ADR-0008: Xuất sơ đồ qua hàng đợi trên PostgreSQL và worker là tiến trình riêng (B6)

- Trạng thái: Đã triển khai và đo (phiên `b6`, mục Đo): hàng đợi giữ được API và mọi job xong, kể cả khi worker chết; mức "p95 tăng không quá 20%" chưa đạt khi worker chạy chung CPU với API
- Mốc: B6 trong [kế hoạch pha 2](../ke-hoach-pha-2.md)
- Phạm vi: AGENTS.md của pha 1 để export PNG, SVG, PDF, JSON sang pha 2; B6 đưa export vào pha 2 đúng như kế hoạch, kèm bản đồng bộ chỉ để đo so sánh
- Liên quan: [ADR-0002](0002-toi-uu-truy-cap-du-lieu.md) (chép `data` ngay trong CSDL), [ADR-0006](0006-mo-rong-ngang-san-sang.md) (nhiều instance, thứ tự tắt), [ADR-0007](0007-bao-ve-dang-nhap.md) (bulkhead, `Retry-After`), [ADR-0001](0001-phuong-phap-do.md) (phương pháp đo)

## Bối cảnh

- **Vẽ một sơ đồ lớn tốn CPU và bộ nhớ.** Sơ đồ cỡ L của bộ dữ liệu đo (0,5–1,5 MB, 1.200–3.700 node) vẽ thành PNG mất 0,6–0,9 giây CPU và tới 85 MB heap trên máy dev (PDF tương tự, SVG 20–75 ms, JSON vài ms). Trên máy đo chậm hơn thì 1–2 giây.
- **Vẽ trong luồng HTTP** giữ luồng Tomcat suốt lúc vẽ và tranh CPU với mọi request khác: một đợt 30 yêu cầu xuất trong 10 giây là khoảng 30–60 giây CPU dồn vào 3 CPU của hệ thống được đo, đúng lúc API cần chúng. Client chờ cả lúc vẽ, dễ hết thời gian chờ.
- Bài toán xuất phát từ đặc tả (không từ số liệu M0 như B1–B5): pha 1 chưa có export.

## Quyết định

### 1. API: yêu cầu, hỏi trạng thái, tải file (asynchronous request-reply)

| Endpoint | Kết quả |
|---|---|
| `POST /api/v1/diagrams/{id}/exports` `{"format": "svg\|png\|pdf\|json"}` | **202**, `Location: /api/v1/exports/{jobId}`, `Retry-After: 1`, thân là trạng thái job |
| `GET /api/v1/exports/{jobId}` | 200 `{status: queued\|running\|done\|failed, renderedVersion, downloadUrl khi xong, error khi lỗi}`, `Cache-Control: no-store`, `Retry-After: 1` khi chưa xong |
| `GET /api/v1/exports/{jobId}/file` | 200 file với `Content-Type` của định dạng, `Content-Disposition: attachment; filename="<tên>-v<version>.<đuôi>"` (UTF-8); **409** khi chưa xong hoặc đã lỗi |
| `GET /api/v1/diagrams/{id}/export?format=png` | Bản đồng bộ: vẽ ngay trong request, trả file |

- **Quyền** `Permission.EXPORT` qua `DiagramAccess`: xem được sơ đồ **và** có danh tính với nó (tài khoản, hoặc link chia sẻ của chính sơ đồ đó). Người không đăng nhập xem sơ đồ công khai được nhưng xuất thì nhận 401: mỗi job chép cả nội dung sơ đồ (tới 2 MB) vào CSDL, không để người vô danh tạo việc nặng. Quyền được kiểm lại ở **mỗi lần** đọc job (trạng thái, file): link bị thu hồi hay sơ đồ thôi công khai thì job cũ cũng không đọc được nữa. `jobId` là UUID ngẫu nhiên.
- **Chế độ** `diagramio.export.mode=async|sync` (mặc định `async`) chọn một trong hai cách trên cùng một file jar; endpoint của cách kia trả 404 kèm lời chỉ sang endpoint đúng. Bản đồng bộ là cách làm "trước B6" để W6 so sánh, không dùng khi chạy thật.
- **Chống làm đầy hàng đợi**: mỗi người yêu cầu có tối đa `max-pending-per-requester` job chưa xong (mặc định 5; người chỉ cầm link: tính theo sơ đồ), quá thì **429** kèm `Retry-After: 5`.

### 2. Hàng đợi trên PostgreSQL (queue-based load leveling)

Bảng `export_jobs` (migration V6): job chép **tên, loại, version và `data` của sơ đồ ngay trong CSDL** lúc tạo (`INSERT ... SELECT`), nên file đúng nội dung tại lúc yêu cầu dù sơ đồ bị sửa ngay sau đó, và `data` không đi qua app (như B1). Khóa ngoại `ON DELETE CASCADE`: xóa sơ đồ xóa luôn job và file của nó.

Worker lấy việc bằng một câu lệnh tự commit:

```sql
UPDATE export_jobs
SET status = 'running', attempts = attempts + 1, started_at = now(),
    locked_until = now() + make_interval(secs => :lease)
WHERE id = (SELECT id FROM export_jobs
            WHERE status = 'queued' OR (status = 'running' AND locked_until < now())
            ORDER BY created_at
            FOR UPDATE SKIP LOCKED
            LIMIT 1)
RETURNING id, attempts, format, diagram_id, diagram_version, title, diagram_type, source_data
```

- **Competing consumers**: `SKIP LOCKED` cho nhiều luồng, nhiều tiến trình cùng lấy việc mà không chờ nhau và không bao giờ lấy trùng một job. Thời gian lấy từ đồng hồ của CSDL, đồng hồ lệch giữa các worker không ảnh hưởng.
- **Hạn giữ việc** (`lease`, mặc định 60 giây): worker chết giữa lúc vẽ thì job ở lại `running` tới `locked_until`, rồi worker khác lấy lại. **Không job nào mất.**
- **`attempts` là fencing token**: lưu kết quả (`complete`) và báo lỗi (`fail`) chỉ có tác dụng khi `attempts` và `status = 'running'` còn đúng như lúc lấy việc. Worker chậm tới mức job đã bị lấy lại thì kết quả của nó bị bỏ, không ghi đè lần thử mới.
- **Thử lại, rồi dead-letter**: vẽ lỗi thì trả job về hàng đợi tới `max-attempts` lần (mặc định 3), rồi `failed` kèm lỗi. Job được lấy lại mà đã quá số lần thử thì thất bại luôn, không vẽ nữa: nếu chính sơ đồ đó làm worker hết bộ nhớ, nó không được giết worker mãi.
- **Không có transaction nào bao quanh việc vẽ**: lấy việc, lưu kết quả, báo lỗi đều là một câu lệnh; lúc vẽ không giữ kết nối hay khóa nào.
- **Đánh thức**: trigger gửi `pg_notify('export_jobs', id)` khi có job ở trạng thái `queued` (tạo mới hoặc trả về hàng đợi), chỉ khi transaction commit. Worker giữ một kết nối `LISTEN`, vẫn hỏi lại sau mỗi `poll-interval` (1 giây): mất kết nối LISTEN hay lỡ thông báo chỉ làm chậm, không mất việc.
- **Dọn**: job cũ hơn `retention` (mặc định 24 giờ) bị xóa cùng file, do luồng đầu tiên của worker làm sau mỗi `cleanup-interval`.

### 3. Worker là tiến trình riêng (bulkhead ở mức tiến trình)

Cùng file jar, profile `worker` (`application-worker.yml`): `spring.main.web-application-type=none`, cache `none` (nội dung đã nằm trong job), pool 4 kết nối, `diagramio.export.worker.enabled=true`, `threads` luồng (mặc định 1). Các cấu hình chỉ của web (`SecurityConfig`, `WebConfig`, `ShutdownConfig`, `OpenApiConfig`) có `@ConditionalOnWebApplication`.

```bash
java -jar app.jar --spring.profiles.active=worker            # docker compose: dịch vụ worker
```

- `ExportWorker` (`SmartLifecycle`): mỗi luồng vẽ một job một lúc; tắt êm thì thôi lấy việc và chờ job đang vẽ xong (tối đa 30 giây), quá thì job được lấy lại khi hết hạn giữ việc.
- Worker nên có CPU riêng: máy riêng, hoặc các CPU mà API không dùng (cpuset của container). Chạy chung CPU với API và chỉ hạ độ ưu tiên (`nice`) thì chưa đủ: ở phiên `b6`, p95 của API vẫn tăng 64% trong đợt xuất (mục Đo). Thêm worker là thêm tiến trình (hay luồng), không đụng tới API.
- Domain: cổng `ExportJobRepository` và `DiagramRenderer`, `ExportService` (phía API) và `ExportProcessor` (phía worker) là Java thuần. Infrastructure: `JdbcExportJobRepository` (SQL viết tay, bảng không có entity JPA), `FormatRenderer`. `ArchitectureTest` cấm domain dùng `java.awt`, `javax.imageio`, PDFBox và driver PostgreSQL.

### 4. Vẽ

`DiagramLayout` dựng hộp cho từng node (`x, y, width, height` nếu có, thiếu tọa độ thì xếp lưới, thiếu kích thước thì tính theo số dòng; tên, loại, thuộc tính và phương thức của ERD/UML) và đường nối cắt ở viền hộp. Cả ba định dạng hình vẽ cùng một bố cục:

- **SVG** tự dựng, không thư viện: thay ký tự đặc biệt của XML, bỏ ký tự điều khiển và nửa cặp surrogate lẻ (không hợp lệ trong XML), cắt chữ dài.
- **PNG** bằng Java2D và ImageIO. Ảnh có trần: phóng tới 2 lần cho sơ đồ nhỏ, thu nhỏ cho vừa `max-image-side` (4096) mỗi chiều và `max-image-pixels` (16.777.216) tổng cộng, nên một lần vẽ không quá vài chục MB; chữ nhỏ hơn 4 điểm ảnh sau khi thu nhỏ thì không vẽ.
- **PDF** bằng PDFBox: một trang chứa ảnh PNG, nén không mất dữ liệu. Không vẽ vector để khỏi nhúng font (font chuẩn của PDF không có chữ tiếng Việt).
- **JSON**: `{title, diagramType, version, data}`, `data` đúng như đã lưu.
- Ảnh Docker cài `fontconfig` và `ttf-dejavu`: image Alpine không có font nào, Java2D không vẽ được chữ.

## Các phương án đã cân nhắc

| Vấn đề | Phương án | Chọn và lý do |
|---|---|---|
| Hàng đợi | Redis Streams; RabbitMQ; bảng PostgreSQL | **PostgreSQL**: tạo job nằm trong CSDL cùng dữ liệu nên không có lỗi ghi kép (job tạo xong mà dữ liệu chưa, hoặc ngược lại), chép `data` không đi qua app, không thêm tiến trình nào trên máy 4 vCPU. Đủ cho vài chục job mỗi giây. Redis Streams (đã có Redis) hay RabbitMQ là bước tiếp khi cần thông lượng cao hơn hoặc nhiều loại việc |
| Lưu file kết quả | Cột `bytea`; ổ đĩa chung; object storage (S3) | **`bytea`**: file PNG/PDF cỡ 1–2 MB, sống 24 giờ; không cần thêm hệ thống lưu trữ hay dọn file mồ côi. Object storage khi file lớn hơn nhiều hoặc cần giữ lâu |
| Worker | Thread pool trong API; tiến trình riêng | **Tiến trình riêng**: thread pool trong API vẫn chung heap (một lần vẽ tới 85 MB), chung GC và chung CPU không ưu tiên với request. Tiến trình riêng có heap riêng, `nice` riêng, chết không kéo API theo, thêm bớt độc lập |
| Lấy việc | `SELECT ... FOR UPDATE` trong transaction kéo dài suốt lúc vẽ; lease | **Lease** (`locked_until`): giữ transaction suốt lúc vẽ là giữ một kết nối và một khóa hàng giây, mất kết nối thì mất cả kết quả. Lease cộng fencing token cho cùng bảo đảm mà không giữ gì |
| Đánh thức worker | Chỉ hỏi định kỳ; chỉ `LISTEN/NOTIFY`; cả hai | **Cả hai**: NOTIFY cho độ trễ thấp, hỏi định kỳ (1 giây) để mất thông báo không làm treo job |
| Vẽ PNG | Apache Batik từ SVG; Java2D | **Java2D**: có sẵn trong JDK, nhẹ; Batik kéo theo vài MB thư viện chỉ để rasterize SVG mà chính dự án dựng |
| PDF | Vector với font nhúng; ảnh | **Ảnh** trong PDF: không cần nhúng font tiếng Việt, cùng hình với PNG. Cái giá: chữ trong PDF không chọn hay tìm được |

## Hệ quả

- Endpoint mới, cập nhật `docs/openapi.yaml`; mã trạng thái 202, 409 (file chưa xong hay đã lỗi), 429 (quá số job đang chờ). Request tạo job: 2 câu `SELECT` (quyền, đếm job đang chờ) và 1 `INSERT ... SELECT`, `data` không đi qua app; hỏi trạng thái: 2 `SELECT` (`SqlPerRequestE2eTest`).
- **Cần thêm một tiến trình** khi chạy thật (`docker compose up` có dịch vụ `worker`). Không có worker thì job ở lại `queued`; client thấy trạng thái và có thể chờ.
- **Client phải hỏi trạng thái**: thêm 1–2 request mỗi lần xuất (theo `Retry-After`). Đổi lại request tạo job trả ngay, không phụ thuộc thời gian vẽ.
- **CSDL giữ file tới 24 giờ**: mỗi job chép `data` (tới 2 MB) và giữ file kết quả; giới hạn số job đang chờ mỗi người chặn việc làm đầy, dọn định kỳ giải phóng chỗ (autovacuum lấy lại).
- **Worker trên cùng máy vẫn làm API chậm đi**: hạ độ ưu tiên chỉ chia phần CPU, không tách được hai luồng hyper-thread của một nhân hay cache dùng chung (phiên `b6`: p95 +64% với 1 worker, +100% với 2). Thêm worker trên cùng máy không xuất nhanh hơn (48 so với 49 job mỗi phút) mà làm API chậm thêm. Job xong chậm hơn lúc tải cao là chủ ý (hàng đợi san tải); muốn cả API lẫn job nhanh thì cho worker CPU hay máy riêng.
- Job bị lấy lại sau khi worker chết xong muộn ít nhất bằng hạn giữ việc (60 giây). Hạn ngắn hơn thì lấy lại sớm hơn nhưng một lần vẽ quá hạn sẽ bị vẽ lại song song (kết quả vẫn đúng nhờ fencing token).
- Bộ đo: kịch bản W6 (`bench/k6/lib/exports.js`), worker trong `bench/kaggle/env.sh` (`--workers`), ma trận `b6`, cột W6 trong báo cáo; `export_jobs.csv` cho thời gian chờ và thời gian vẽ của từng job theo đồng hồ của CSDL.

## Kiểm chứng

- Đơn vị: `ExportServiceTest` (quyền của chủ, người cầm link, người đọc sơ đồ công khai có và không có tài khoản; mỗi lần đọc job kiểm lại quyền; chế độ tắt trả 404; giới hạn số job đang chờ; 409 khi chưa xong hay đã lỗi; bản đồng bộ; tên file), `ExportProcessorTest` (thử lại tới hết số lần rồi thất bại, job quá số lần thử không được vẽ, kết quả của lần thử đã mất việc bị bỏ, dọn job cũ), `FormatRendererTest` (SVG đúng XML, thoát ký tự, xếp lưới không chồng, PNG phóng to và thu nhỏ theo trần, PDF một trang, JSON giữ nguyên `data`).
- PostgreSQL thật (Testcontainers): `JdbcExportJobRepositoryTest` (chép nội dung lúc tạo, đếm job đang chờ, lấy job cũ nhất và giữ việc, 8 luồng không lấy trùng job, hết hạn thì bị lấy lại và kết quả của worker cũ bị bỏ, thử lại rồi thất bại hẳn, chỉ đọc được file khi xong, dọn job cũ và xóa theo sơ đồ, NOTIFY chỉ khi có job chờ).
- HTTP: `ExportE2eTest` (worker trong cùng tiến trình: tạo, hỏi, tải; mọi định dạng; file đúng nội dung lúc yêu cầu; người cầm link xuất được, người khác 403, không đăng nhập 401, kể cả khi đọc job; sơ đồ công khai cần tài khoản; thu hồi link chặn job cũ; 400 và 404; xóa sơ đồ xóa job), `ExportSyncE2eTest` (vẽ trong request, cùng luật quyền, endpoint hàng đợi tắt), `ExportWorkerProcessE2eTest` (profile `worker` chạy không có web server và vẽ job do API tạo), `SqlPerRequestE2eTest` (số câu SQL của ba endpoint).
- Docker: ảnh thật, dịch vụ `worker` của `docker-compose.yml` vẽ PNG, PDF, SVG có chữ tiếng Việt.

## Đo (phiên `b6`)

Phiên [`20261205-132054-b6`](../../bench/results/20261205-132054-b6/report.md) (ma trận `b6`), Kaggle 4 vCPU, một instance sau Nginx, W6 = W2 400 req/s cộng 30 yêu cầu xuất PNG sơ đồ cỡ L rải trong 10 giây từ giây 60 của pha đo; worker chạy với `nice 10` trên cùng 3 CPU của hệ thống được đo. Chi tiết: [ket-qua.md](../pha-2/ket-qua.md) mục 10.

| Cấu hình | p95 các endpoint khác trước → trong đợt xuất | Có file | Tới khi có file p50 / p95 | Job mỗi phút |
|---|---|---|---|---|
| C6s: đồng bộ, vẽ trong request | 11,4 → **238 ms** (+2.040%) | **20/30**: app hết heap (`OutOfMemoryError`), Nginx 504 sau 30 giây | 27,6 / 29,3 s (yêu cầu có file) | – |
| C6: hàng đợi, 1 worker | 11,0 → **17,9 ms** (+64%) | **30/30** | 18,7 / 28,0 s | 48 |
| C6w2: hàng đợi, 2 worker | 12,2 → 24,5 ms (+100%) | **30/30** | 19,6 / 27,0 s | 49 |
| C6w2, W6k: giết worker 1 giữa đợt | 12,0 → 19,2 ms (+63%) | **30/30**, job của worker chết được lấy lại sau hạn giữ việc | 20,5 / 29,5 s (max 62 s) | – |

- **Quyết định đúng ở những điểm chính**: vẽ trong request làm 30 lần vẽ chạy cùng lúc trong app, vượt 2 GB heap và kéo cả API xuống; hàng đợi giữ API ở mức chậm hơn chút, không lỗi, và mọi yêu cầu xuất có file. Lease cộng fencing token làm đúng việc khi worker bị `kill -9`.
- **QA-P4 đạt một phần**: 100% job xong, nhưng p95 tăng 64% thay vì tối đa 20%. Nguyên nhân là tranh CPU trên cùng máy: p95 cao hơn đúng trong lúc worker vẽ rồi về ngay khi hàng đợi rút hết; không phải GC của app hay kết nối CSDL.
- **Competing consumers cần CPU riêng**: worker thứ hai không thêm năng lực (49 so với 48 job mỗi phút, mỗi lần vẽ lâu gấp đôi) mà làm API chậm hơn.

### Đo lại với SCHED_IDLE (ma trận `b6r`)

Phiên Kaggle [`20261214-124227-b6r`](../../bench/results/20261214-124227-b6r/report.md) so C6 (1 worker `nice 10`), C6i (1 worker `SCHED_IDLE`) và C6w2i (2 worker `SCHED_IDLE`), cùng W6, hai lần mỗi cấu hình. Cả sáu lượt hợp lệ theo bộ kiểm tra, 30/30 yêu cầu xuất mỗi lượt có file. C6i giảm p95 trong đợt xuất so với C6 cùng phiên (23,2 so với 26,5 ms), nhưng tăng trung vị vẫn là 29% và chỉ một trong hai lượt đạt giới hạn 20%. C6w2i tăng 84%, không đạt. Kết quả không làm thay đổi khuyến nghị cấp CPU riêng cho worker; SCHED_IDLE không đủ để tuyên bố API không bị ảnh hưởng.

Hướng tiếp, theo thứ tự dễ làm:
1. **CPU riêng cho worker** (máy riêng, cpuset): cách tách thật; phép đo `b6r` cho thấy hạ ưu tiên SCHED_IDLE chưa đủ đạt QA-P4 ổn định, đổi lại phải có thêm CPU.
3. **Bớt việc mỗi lần vẽ**: trần ảnh nhỏ hơn (`max-image-pixels`), mức nén PNG thấp hơn.
4. **`Retry-After` theo vị trí trong hàng đợi** thay vì luôn 1 giây: bớt khoảng 14 lần hỏi mỗi giây của đợt xuất.
5. **File ở object storage**, tải bằng URL ký sẵn, khi file lớn hơn hay số lần tải nhiều: app không phải đọc 1-2 MB `bytea` cho mỗi lần tải.
