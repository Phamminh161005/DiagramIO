# Việc tiếp theo của pha 2 (tài liệu bàn giao)

Tài liệu này dành cho thành viên nhận làm tiếp pha 2 mà không theo dõi các phiên làm việc trước. Đọc xong phải biết: cái gì đã xong, cái gì còn thiếu, làm từng việc theo các bước nào, làm xong thì cần nộp lại những gì.

- Cập nhật: 07/12/2026, `main` ở commit merge của B7 (tag `v2.7-b7`).
- Repo làm việc: [vietsosad/DiagramIO_16](https://github.com/vietsosad/DiagramIO_16) (bản fork). Không mở PR vào repo gốc `Phamminh161005/DiagramIO`.
- Khi xong một việc trong danh sách, cập nhật lại tài liệu này: đánh dấu việc đã xong, ghi link tới kết quả.

## Mục lục

0. [Đọc gì trước](#0-đọc-gì-trước)
1. [Hiện trạng](#1-hiện-trạng)
2. [Chuẩn bị môi trường](#2-chuẩn-bị-môi-trường)
3. [Quy tắc làm việc](#3-quy-tắc-làm-việc)
4. [Danh sách việc](#4-danh-sách-việc)
5. [Chi tiết từng việc](#5-chi-tiết-từng-việc)
   - [Việc 1. Phiên Kaggle `b7`](#việc-1-phiên-kaggle-b7)
   - [Việc 2. Quy tắc pha 2 trong `AGENTS.md`, mở rộng `ArchitectureTest`](#việc-2-quy-tắc-pha-2-trong-agentsmd-mở-rộng-architecturetest)
   - [Việc 3. Lượt đo cuối C0 so với C-final](#việc-3-lượt-đo-cuối-c0-so-với-c-final)
   - [Việc 4. Tài liệu kết thúc pha 2](#việc-4-tài-liệu-kết-thúc-pha-2)
   - [Việc 5. Notebook Kaggle công khai](#việc-5-notebook-kaggle-công-khai)
   - [Việc 6. B8: cộng tác theo thao tác (tùy chọn)](#việc-6-b8-cộng-tác-theo-thao-tác-tùy-chọn)
   - [Việc 7. Các phép đo và cải tiến tùy chọn khác](#việc-7-các-phép-đo-và-cải-tiến-tùy-chọn-khác)
   - [Việc 8. Báo cáo cuối và slide](#việc-8-báo-cáo-cuối-và-slide)
6. [Checklist cho mỗi PR](#6-checklist-cho-mỗi-pr)
7. [Những chỗ dễ sai](#7-những-chỗ-dễ-sai)
8. [Muốn biết X thì đọc ở đâu](#8-muốn-biết-x-thì-đọc-ở-đâu)

## 0. Đọc gì trước

Theo thứ tự này, khoảng nửa ngày:

1. [README.md](../README.md): bài toán, kiến trúc, cách chạy, mục 7 (tiến độ pha 2).
2. [AGENTS.md](../AGENTS.md): **quy tắc bắt buộc** của code (tầng, transaction, cache, bảo mật, test). Mọi PR phải giữ đúng các quy tắc này. Phần lớn quy tắc ra đời từ một lỗi có thật hoặc một số đo; đừng bỏ quy tắc nào khi chưa đọc ADR tương ứng.
3. [docs/ke-hoach-pha-2.md](ke-hoach-pha-2.md): mục 3 (phương pháp đo, kịch bản W1-W7, thuộc tính chất lượng QA-*), mục 5 (các bài toán B1-B8), mục 9 (checklist).
4. [docs/pha-2/ket-qua.md](pha-2/ket-qua.md): mục 1 (tóm tắt), 5 (đánh giá theo QA), 12 (giới hạn), 13 (việc tiếp theo).
5. [docs/adr/0001-phuong-phap-do.md](adr/0001-phuong-phap-do.md): đo thế nào thì số liệu mới được dùng trong báo cáo.
6. [bench/README.md](../bench/README.md): cách chạy bộ đo trên Kaggle và trên máy.

Các ADR còn lại đọc khi làm tới phần liên quan (danh sách ở [mục 8](#8-muốn-biết-x-thì-đọc-ở-đâu)).

## 1. Hiện trạng

| Phần | Nội dung | Tag | ADR | Phiên đo Kaggle (`bench/results/`) | Kết quả chính |
|---|---|---|---|---|---|
| M0 | Dựng lại phép đo (k6, Actuator, Prometheus, flame graph, đếm SQL) | `v2.0-m0` (mốc C0) | 0001 | `20261124-061459-m0` | Số đo C0, [danh-gia-hien-trang.md](pha-2/danh-gia-hien-trang.md) |
| B1 | Bỏ SQL thừa, không chở `data` khi không cần | `v2.1-b1` | 0002 | `20261126-144513-b12` | Sức chứa W2 gấp 4 (QA-P1 đạt) |
| B2 | Cache hai tầng (Caffeine + Redis), ETag/304 | `v2.2-b2`, sửa ở `v2.3.2` | 0003 | `b12`, đo lại ở `20261127-152353-b3` | Không còn 409 sai sau bản sửa |
| B3 | Cache tra cứu token link chia sẻ, thu hồi có hiệu lực ngay | `v2.3-b3` | 0004 | `b3` | SQL mỗi request của W2 −20% |
| Rà soát | Giới hạn body 413, khởi động khi Redis chết, CI, image | `v2.3.1` | 0005 | | |
| B4 | Nhiều instance sau Nginx, tắt êm, khởi động lại cuốn chiếu | `v2.4-b4`, sửa ở `v2.4.1` | 0006 | `20261128-050730-b4` | Một instance chết chỉ mất 1 request (QA-A1 đạt); trên một máy, thêm instance làm giảm sức chứa (QA-S1 không đạt, có giải thích) |
| B5 | Giới hạn tần suất, bulkhead BCrypt, họ refresh token | `v2.5-b5` | 0007 | `20261201-131556-b5` | Bão đăng nhập không còn làm sụp hệ thống; mức +20% của QA-R1 chưa đạt |
| B6 | Xuất PNG/SVG/PDF/JSON qua hàng đợi PostgreSQL và worker riêng | `v2.6-b6`, `v2.6.1` | 0008 | `20261205-132054-b6` | 30/30 job xong kể cả khi giết worker; mức +20% của QA-P4 chưa đạt (worker chung CPU với API) |
| B7 | Lưu nội dung phiên bản một lần cho mỗi sơ đồ (khử trùng lặp theo SHA-256) | `v2.7-b7` | 0009 | **Chưa có**: chờ phiên `b7` ([việc 1](#việc-1-phiên-kaggle-b7)) | Máy dev: dung lượng phiên bản −13%; QA-ST1 (−50%) không đạt |
| B8 | Cộng tác thời gian thực theo thao tác | | | | Chưa làm, tùy chọn ([việc 6](#việc-6-b8-cộng-tác-theo-thao-tác-tùy-chọn)) |

Những gì còn thiếu so với [checklist của kế hoạch](ke-hoach-pha-2.md#9-checklist):

- [ ] Số đo Kaggle của B7 (ma trận `b7`).
- [x] `ArchitectureTest` mở rộng; `AGENTS.md` cập nhật quy tắc pha 2. Xem [quy tắc](../AGENTS.md#architecture) và [kiểm thử](../src/test/java/com/diagramio/ArchitectureTest.java).
- [ ] Lượt đo cuối C0 so với C-final trong cùng một phiên Kaggle.
- [ ] `docs/pha-2/kien-truc.md` (chưa có file), luồng mới trong `luong-nghiep-vu.md`, rà lại `openapi.yaml`, README mục Pha 2.
- [ ] Notebook Kaggle công khai, link trong README.
- [ ] Tùy chọn: B8, `b6r`, `tune`.

## 2. Chuẩn bị môi trường

Cần:

- **JDK 21.** JDK mới hơn (ví dụ 25) thì thêm `-DargLine="-Dnet.bytebuddy.experimental=true"` để Mockito chạy.
- **Docker** (Docker Desktop trên Windows). Test CSDL, Redis và E2E dùng Testcontainers; test E2E cố ý báo lỗi khi không có Docker.
- **Git.** Trên Windows dùng Git Bash cho các script `.sh`.
- **Python 3** với `pandas` và `matplotlib`, nếu muốn tự chạy `bench/analysis/report.py`.
- **Tài khoản Kaggle** đã xác minh số điện thoại (cần để bật Internet trong notebook).

Các lệnh:

```bash
git clone https://github.com/vietsosad/DiagramIO_16.git && cd DiagramIO_16
./mvnw verify                          # toàn bộ test như CI (cần Docker đang chạy)
cp .env.example .env                   # đổi mật khẩu, JWT_SECRET
docker compose up -d --build           # PostgreSQL, Redis, app (cổng 8080), worker xuất sơ đồ
```

Chi tiết cách chạy (từ IDE, nhiều instance sau Nginx, worker) ở [README mục 5](../README.md#5-cách-chạy). Chạy thử bộ đo trên máy (trong container Ubuntu, giống Kaggle) ở [bench/README mục 2](../bench/README.md#2-chạy-thử-trên-máy-docker). Lưu ý cho Windows:

- Đặt `export MSYS_NO_PATHCONV=1` trước các lệnh `docker exec ... /repo/...` trong Git Bash, nếu không đường dẫn bị đổi thành đường dẫn Windows.
- Container không phân giải được tên miền thì thêm `--dns 1.1.1.1` vào `docker run`.
- Lần đầu chạy `setup.sh`, việc tải JDK từ GitHub có thể mất tới 25 phút; đó không phải lỗi.
- `report.py` in tiếng Việt ra console; nếu Windows báo `UnicodeEncodeError` thì chạy với `PYTHONIOENCODING=utf-8`.

## 3. Quy tắc làm việc

**Quy trình:**

1. Mỗi việc một nhánh từ `main` mới nhất, đặt tên `pha2-<việc>` (ví dụ `pha2-kaggle-b7`, `pha2-final`, `pha2-b8`).
2. Commit nhỏ, mỗi commit một ý, message theo kiểu đang dùng: `feat(b7): ...`, `bench(b7): ...`, `docs(b7): ...`, `test: ...`, `fix: ...`. Không thêm dòng ghi công công cụ AI (`Co-Authored-By: ...`, `Generated with ...`) vào commit hay PR.
3. Trước khi mở PR: `./mvnw verify` xanh ở máy, và chạy các kiểm tra khác của CI nếu đã sửa tới phần đó (`shellcheck` cho script `bench/`, `deploy/`; `nginx -t` cho `deploy/nginx/`).
4. Mở PR vào `main` của DiagramIO_16, hoặc merge `--no-ff` nếu đã được giao quyền. CI (`.github/workflows/ci.yml`) phải xanh trước khi merge, và kiểm lại CI trên `main` sau khi merge.
5. Xong một mốc (một bài toán, một phiên đo) thì gắn tag có chú thích: `git tag -a v2.8-... -m "..."` rồi `git push origin <tag>`. Tag là thứ bộ đo dùng để build lại đúng phiên bản (cấu hình C0, C1, ... đều trỏ vào tag).

**Không được:**

- Commit secret (`.env`, mật khẩu, token). `.env.example` chỉ chứa giá trị mẫu.
- Commit `results.tgz` hay log thô của phiên đo. Chỉ commit các file tóm tắt theo [bench/README mục 5](../bench/README.md#5-lưu-kết-quả-vào-repo); `bench/results/.gitignore` đã loại log thô và `prom.csv`.
- Sửa một migration đã có trên `main` (`V1` tới `V7`). Flyway kiểm checksum nên app sẽ không khởi động được. Thay đổi CSDL mới là `V8__<mo_ta>.sql`, `V9__...`.
- Đưa số đo trên máy dev vào báo cáo như kết luận. Pha 2 chỉ so sánh số Kaggle, và hai cấu hình chỉ so với nhau khi đo trong **cùng một phiên** ([ADR-0001](adr/0001-phuong-phap-do.md)). Số máy dev chỉ dùng để thử bộ đo, hoặc cho các đại lượng không phụ thuộc phần cứng (dung lượng, số câu SQL).

**Các test giữ quy tắc, không được làm đỏ hay nới cho qua:**

- `ArchitectureTest`: tầng `domain` chỉ dùng Java thuần; `api` không gọi thẳng `infrastructure`.
- `SqlPerRequestE2eTest`: số câu SQL, commit, lần lấy kết nối và số lần chở `data` của từng endpoint. Thay đổi làm đổi các con số này thì sửa con số trong test **cùng PR**, và giải thích trong mô tả PR vì sao số đổi.
- `ManagementEndpointsE2eTest`, `NginxFailoverE2eTest`, `GracefulShutdownE2eTest`, `RateLimitE2eTest`: các quy tắc bảo mật và vận hành ghi trong `AGENTS.md`.

**Tài liệu:** viết bằng tiếng Việt như các file đang có. Mỗi quyết định kiến trúc mới có một ADR ([mẫu](ke-hoach-pha-2.md#phụ-lục-a-mẫu-adr)), số tiếp theo là **ADR-0010**. Endpoint hay hợp đồng API đổi thì xuất lại `docs/openapi.yaml` (lệnh ở README mục 5, "Việc thường làm khác").

## 4. Danh sách việc

| # | Việc | Bắt buộc | Thời gian ước | Phụ thuộc |
|---|---|---|---|---|
| 1 | Phiên Kaggle `b7`, điền kết quả B7 | Có | 2,5-3 giờ máy chạy + nửa ngày viết | Không |
| 2 | Quy tắc pha 2 trong `AGENTS.md`, mở rộng `ArchitectureTest` (đã xong) | Có | Nửa ngày | Không |
| 3 | Lượt đo cuối C0 so với C-final | Có | 1 ngày chuẩn bị + 4-5 giờ máy chạy + 1 ngày viết | Việc 1 (và việc 6 nếu làm B8) |
| 4 | Tài liệu kết thúc: `kien-truc.md`, luồng mới, OpenAPI, README | Có | 2-3 ngày | Việc 3 cho bảng kết quả tổng |
| 5 | Notebook Kaggle công khai | Có | 1 giờ | Việc 3 |
| 6 | B8: cộng tác theo thao tác | Không (điểm cộng) | 2-3 tuần một người | Nên xong việc 1, 2 trước |
| 7 | `b6r`, `tune`, cải tiến tùy chọn | Không | Mỗi ma trận 1-1,5 giờ máy chạy | |
| 8 | Báo cáo cuối và slide | Có | 2-3 ngày | Việc 3, 4 |

Việc 1 và 2 làm song song được. Nếu làm B8 thì làm trước việc 3, để C-final có cả B8 và lượt đo cuối chỉ chạy một lần.

## 5. Chi tiết từng việc

### Việc 1. Phiên Kaggle `b7`

**Mục tiêu.** Có số đo Kaggle của B7 để đóng phần này: dung lượng thật với 1.000 sơ đồ (QA-ST1), độ trễ lưu, khôi phục, xem phiên bản (B7 không được làm chúng chậm đi), thời gian migration V7 trên dữ liệu chuẩn.

**Vì sao.** Định nghĩa hoàn thành của kế hoạch yêu cầu số Kaggle trước và sau. Hiện B7 mới có số dung lượng đo trên máy dev (200 sơ đồ); độ trễ đo trên máy dev không dùng để kết luận.

**Các bước:**

1. Trên Kaggle: **File → Import Notebook**, tải lên [bench/kaggle/diagramio-bench.ipynb](../bench/kaggle/diagramio-bench.ipynb). **Settings**: Accelerator **None**, bật **Internet**.
2. Ô đầu tiên đã đặt sẵn `REF = "v2.7-b7"`, `MATRIX = "b7"`, `REPS = 2`; kiểm tra `REPO_URL` trỏ tới DiagramIO_16.
3. Không bắt buộc nhưng nên làm: chạy `MATRIX = "quick"` trước (khoảng 30 phút) để chắc môi trường ổn.
4. **Save Version → Save & Run All (Commit)** để chạy nền. Ma trận `b7` mất khoảng 2,5 giờ, cộng thời gian cài đặt.
5. Xong thì tải `results.tgz` ở tab **Output**. Giải nén vào một thư mục trống ngoài repo, rồi chép thư mục phiên (`<thời điểm>-b7`) vào `bench/results/`.
6. Đọc `report.md` của phiên. Xem theo thứ tự:
   - **Kiểm tra tính hợp lệ của phép đo** (ngay sau mục Môi trường): lỗi HTTP, k6 quá tải, CPU steal, WH xong trước khi hết warm-up. Lần chạy không hợp lệ thì không dùng.
   - **Dung lượng phiên bản (B7, QA-ST1)** (bảng và biểu đồ: C6, C7, C7z): dung lượng thêm vào sau WH, KB mỗi phiên bản, số dòng `diagram_contents` so với số phiên bản. Trên máy dev: C7 −13% so với C6, C7z +2%. Số Kaggle với 1.000 sơ đồ nên gần như vậy (dữ liệu sinh theo cùng quy luật); lệch nhiều thì phải tìm nguyên nhân trước khi viết.
   - **W3 20 req/s**: p95 của lưu phiên bản (thao tác `snapshot`), khôi phục (`restore`), xem phiên bản (`version_get`) ở C7 so với C6. Chậm hơn quá độ dao động giữa hai lần lặp là kết quả âm, phải ghi lại và giải thích (snapshot B7 thêm một câu `INSERT ... ON CONFLICT` trong cùng câu lệnh; đọc phiên bản thêm một phép join).
   - **WH**: độ trễ theo cỡ sơ đồ (thẻ `size`).
   - **W2 400 req/s** ở C6, C7: kịch bản chính không được chậm đi.
   - **Migration V7**: thời gian trong `template-C7.txt` (148.345 phiên bản của dữ liệu chuẩn), cùng dung lượng trước và sau migration.
7. Commit các file tóm tắt của phiên (`report.md`, `summary.csv`, `charts/`, `env.txt`, `manifest.json`, `configs.txt`, file nhỏ của từng lần chạy, `template-*.txt`). Xem `git status` trước khi commit để chắc không có log thô.
8. Cập nhật tài liệu:
   - [ket-qua.md](pha-2/ket-qua.md): thêm phiên vào mục 2; mục 11 thêm "Phiên Kaggle" với bảng dung lượng, độ trễ W3, WH, W2, thời gian migration; sửa mục 11.3 (hết "còn chờ"); hàng QA-ST1 ở mục 5 (thay số máy dev bằng số Kaggle, giữ số máy dev nếu cần đối chiếu); mục 1 (tóm tắt); bỏ việc này khỏi mục 13.
   - [ADR-0009](adr/0009-luu-phien-ban-theo-noi-dung.md): dòng "Trạng thái" và mục "Phiên Kaggle `b7`".
   - [ke-hoach-pha-2.md](ke-hoach-pha-2.md) mục 9: đánh dấu "Số đo trên Kaggle (ma trận `b7`)".
   - [README](../README.md) mục 7: hàng B7 (bỏ "Độ trễ chờ phiên Kaggle `b7`").
9. Nhánh `pha2-kaggle-b7`, PR, merge.

**Xong khi:** thư mục phiên có trong `bench/results/`; ket-qua mục 11, ADR-0009, kế hoạch, README không còn chỗ nào ghi "chờ phiên Kaggle `b7`"; mọi con số trong tài liệu khớp với `summary.csv`.

### Việc 2. Quy tắc pha 2 trong `AGENTS.md`, mở rộng `ArchitectureTest`

**Mục tiêu.** Đóng mục "`ArchitectureTest` mở rộng; `AGENTS.md` cập nhật quy tắc pha 2" của checklist.

**Các bước:**

1. [AGENTS.md](../AGENTS.md), mục Architecture: thay dòng "Phase 1 is a baseline: prefer the simplest approach that works..." bằng quy tắc pha 2 như kế hoạch đã nêu ([mục 6](ke-hoach-pha-2.md#6-lộ-trình-và-phân-công), "Cập nhật `AGENTS.md`"):
   - Vẫn ưu tiên cách đơn giản nhất chạy đúng. Một tối ưu chỉ được thêm khi có số đo cho thấy vấn đề và số đo sau khi sửa (`bench/`, ADR-0001), kèm một ADR.
   - Việc cắt ngang (cache, giới hạn tần suất, bulkhead) là decorator hoặc adapter quanh port của domain, không viết vào service.
   - Tác dụng phụ ra ngoài (cache, pub/sub, gửi sự kiện) chạy sau commit.
   - Phạm vi: export đã có (B6); WebSocket chỉ cho B8.
   - File này viết bằng tiếng Anh; giữ nguyên ngôn ngữ đó.
2. [ArchitectureTest](../src/test/java/com/diagramio/ArchitectureTest.java): thêm luật cho các quy tắc của `AGENTS.md` mà hiện chỉ có review giữ. Đã kiểm ngày 07/12/2026: code hiện tại không vi phạm luật nào dưới đây, nên chúng chỉ khóa lại hiện trạng.
   - Controller (lớp có `@RestController` trong `..api..`) không phụ thuộc `org.springframework.security.core.Authentication` hay `@AuthenticationPrincipal`; chỉ `CallerArgumentResolver` được đọc `Authentication`.
   - `api` không phụ thuộc các interface `*Repository` của `domain`, chỉ gọi service.
   - Chỉ `config` và `infrastructure.security` được phụ thuộc `BCryptPasswordHasher`; không lớp nào dùng `BCryptPasswordEncoder` ngoài `BCryptPasswordHasher` (mọi phép băm phải qua `BoundedPasswordHasher`).
   - `domain` không dùng `java.sql..`, `javax.sql..` (bổ sung vào danh sách cấm đã có).
   - Nếu làm B8: thêm `org.springframework.messaging..`, `org.springframework.web.socket..` vào lời giải thích (đã bị cấm vì nằm trong `org.springframework..`), và luật: chỉ `api` (handler STOMP) và `config` được phụ thuộc chúng.
3. Mỗi luật mới: thử làm sai một chỗ để thấy test đỏ, rồi bỏ chỗ sai đi.
4. Đánh dấu mục này trong checklist của kế hoạch.

**Xong khi:** `./mvnw verify` xanh; checklist đã đánh dấu.

### Việc 3. Lượt đo cuối C0 so với C-final

**Mục tiêu.** Kết quả tổng của pha 2: C0 (pha 1 + phần đo, tag `v2.0-m0`) so với C-final (mọi cải tiến) trên W1, W2, W3, đo trong **cùng một phiên Kaggle** ([kế hoạch mục 3.7](ke-hoach-pha-2.md#37-các-phép-so-sánh), hàng "Tổng"). Thêm số cho hai chỗ sửa của B4 chưa đo trên 3 instance: chờ JVM ấm khi khởi động lại cuốn chiếu, heap riêng cho mỗi instance ([ket-qua mục 8.5](pha-2/ket-qua.md#85-kiểm-lại-ba-chỗ-sửa)).

**Chốt C-final trước khi viết ma trận.** Đề xuất:

- `Cf`: tag mới nhất (`v2.7-b7`, hoặc tag của B8 nếu làm). Một instance sau Nginx, cache `two-level`, giới hạn tần suất và bulkhead như mặc định (bộ đo nâng giới hạn theo địa chỉ, vì mọi request của k6 đến từ một địa chỉ). Đây là cấu hình "mọi cải tiến" mà vẫn công bằng trên một máy.
- `Cf3h`: như `Cf` nhưng 3 instance, mỗi instance heap 2 GB. Chỉ dùng cho W7 và W7r (tính sẵn sàng), **không** dùng để so sức chứa: phiên `b4` cho thấy 3 instance trên một máy 4 vCPU có sức chứa thấp hơn 1 instance (ADR-0006). Trong báo cáo phải nói rõ vì sao C-final của phần sức chứa là một instance.
- Giữ cùng tổng số kết nối CSDL cho mọi cấu hình (`POOL_TOTAL`, mặc định 12). C0 mặc định 10 kết nối; đặt 12 cho cả C0 để bớt một khác biệt (phiên `b3`: chỉ 0,7-1,0 kết nối đang dùng ở 400 req/s, nên con số này hầu như không ảnh hưởng kết quả).

Bàn với nhóm và ghi quyết định vào ket-qua trước khi chạy: đổi định nghĩa sau khi đã có số đo thì kết quả không còn đáng tin.

**Các bước:**

1. Nhánh `pha2-final`. Trong [bench/kaggle/run_matrix.sh](../bench/kaggle/run_matrix.sh), thêm ma trận `final`. Bản nháp, dựa trên `b12` và `b4r` (sửa tag nếu C-final là tag khác):

   ```bash
     final)
       # Kết quả tổng của pha 2: C0 (pha 1 + phần đo) so với mọi cải tiến (Cf: một instance sau Nginx, cache hai
       # tầng); Cf3h (3 instance, heap riêng 2 GB) chỉ cho W7, W7r: trên một máy, thêm instance làm giảm sức chứa
       # (ADR-0006). CSDL mẫu của Cf chạy migration V2-V7 một lần (MIGRATE_TEMPLATES)
       CONFIGS=(C0 Cf Cf3h)
       DEFAULT_REF=([C0]=v2.0-m0 [Cf]=v2.7-b7 [Cf3h]=v2.7-b7)
       DEFAULT_ARGS=([C0]="--spring.datasource.hikari.maximum-pool-size=$POOL_TOTAL"
                     [Cf]="--diagramio.cache.mode=two-level" [Cf3h]="--diagramio.cache.mode=two-level")
       DEFAULT_INSTANCES=([Cf]=1 [Cf3h]=3)
       DEFAULT_HEAP=([Cf3h]=2g)
       : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}" "${MIGRATE_TEMPLATES:=1}"
       PLAN=(
         "w1 closed 50 ONLY=C0,Cf"
         "w2 fixed 400 WARMUP_RAMP=90 ONLY=C0,Cf"
         "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000 ONLY=C0,Cf"
         "w3 fixed 20 MAX_VUS=200 WARMUP_RAMP=90 ONLY=C0,Cf"
         "w3 capacity auto RATE_START=10 RATE_STEP=20 RATE_MAX=600 MAX_VUS=300 ONLY=C0,Cf"
         "w7 fixed 400 WARMUP_RAMP=90 ONLY=Cf3h"
         "w7r fixed 400 WARMUP_RAMP=90 MEASURE=420 ROLL_SETTLE=60 ONLY=Cf3h"
       )
       PROFILE_PLAN=("w2 fixed 400" "w3 fixed 20 MAX_VUS=200")
       ;;
   ```

   Cũng sửa: dòng chú thích đầu file (thêm `final` vào danh sách và đoạn mô tả), thông báo lỗi `die "ma trận không có: ..."`, danh sách ma trận trong [bench/README mục 1](../bench/README.md#1-chạy-trên-kaggle) và ô markdown đầu notebook.

2. Những chỗ cần kiểm khi thêm ma trận:
   - Cấu hình đầu tiên (`C0`) tạo schema của CSDL mẫu. `Cf` có migration V2-V7 (V7 viết lại bảng phiên bản), nên cần `MIGRATE_TEMPLATES=1` để migration chạy một lần, không chạy lại ở mỗi lần đo. Thời gian ghi ở `template-Cf.txt`.
   - `PROFILE_PLAN` lấy flame graph trước và sau cho báo cáo (kế hoạch, Phụ lục B). Nếu ma trận chạy quá lâu thì bỏ đi.
   - Ước thời gian theo các phiên trước: `b12` (4 cấu hình × 6 phép đo × 2 lần, warm-up 60 giây) mất 4,7 giờ. Ma trận trên có 2 cấu hình × 5 phép đo × 2 lần với warm-up 180 giây, cộng W7, W7r, cộng flame graph: khoảng 4-5 giờ, dưới giới hạn 12 giờ của Kaggle. Ghi thời gian thật vào chú thích sau phiên.
3. Chạy thử trên máy, trong container (bench/README mục 2), với dữ liệu nhỏ: `REPS=1 SCALE=0.02 WARMUP=10 MEASURE=20 bash /repo/bench/kaggle/run_matrix.sh final`. Mục đích là thấy mọi dòng của `PLAN` chạy được và `report.md` có đủ các mục, không phải lấy số. Các lần đo sức chứa vẫn dài; có thể tạm bỏ chúng khỏi `PLAN` khi thử.
4. `shellcheck bench/kaggle/*.sh`, rồi commit, merge, gắn tag (ví dụ `v2.8-final`; nếu không đổi code app thì tag này chỉ để notebook trỏ tới).
5. Trên Kaggle: notebook với `REF` là tag vừa gắn, `MATRIX = "final"`, `REPS = 2`. Chạy nền như việc 1.
6. Lưu kết quả vào `bench/results/` như việc 1.
7. Viết kết quả:
   - [ket-qua.md](pha-2/ket-qua.md): mục mới "Kết quả tổng C0 → C-final", trình bày theo mẫu [Phụ lục B của kế hoạch](ke-hoach-pha-2.md#phụ-lục-b-mẫu-bảng-kết-quả): sức chứa (p95 ≤ 100 ms), p95 ở 400 req/s, lỗi, CPU app và CSDL, SQL mỗi request, hit ratio cache, cho W1, W2, W3. Kèm biểu đồ (đường throughput-độ trễ, p95 theo endpoint) và flame graph trước, sau.
   - Mục 8.5: số W7r ở `Cf3h` cho hai chỗ sửa của B4 (p99 trong lúc khởi động lại cuốn chiếu so với phiên `b4`; GC: không còn Full GC hay evacuation failure). Nhớ rằng so giữa hai phiên khác nhau chỉ là tham khảo; trong cùng phiên này chỉ có cấu hình sau khi sửa.
   - Mục 5: bảng QA cuối cùng (mọi QA-*, đạt, đạt một phần, không đạt, kèm lý do).
   - Kế hoạch mục 9, README mục 7 và mục 6 (bảng kết quả).

**Xong khi:** có phiên `final` trong `bench/results/`; ket-qua có mục kết quả tổng và bảng QA cuối; mục "Lượt đo cuối" của checklist đã đánh dấu.

### Việc 4. Tài liệu kết thúc pha 2

**Mục tiêu.** Đủ các sản phẩm bàn giao ở [kế hoạch mục 7](ke-hoach-pha-2.md#7-sản-phẩm-bàn-giao).

**4.1. Tạo `docs/pha-2/kien-truc.md`** (chưa có). Vẽ bằng Mermaid trong markdown (GitHub hiển thị trực tiếp; `luong-nghiep-vu.md` mục 8 đã dùng). Nội dung:

- **C4 mức Context và Container, trước và sau.** Trước (pha 1): client → Spring Boot (một tiến trình) → PostgreSQL. Sau: client → Nginx → N instance API (Caffeine L1) → PostgreSQL, Redis (L2, pub/sub hủy L1, bucket giới hạn tần suất, cache token); worker xuất sơ đồ (cùng jar, profile `worker`) → PostgreSQL (`export_jobs`, `LISTEN/NOTIFY`); cổng quản trị 9090 (Actuator `health`, `prometheus`) chỉ trên `127.0.0.1`.
- **C4 mức Component của API:** 3 tầng `api` → `domain` → `infrastructure`, `config` nối dây; các port của domain và adapter của chúng. Bảng port và adapter đã có ở [kế hoạch mục 4.3](ke-hoach-pha-2.md#43-port-và-adapter-mới): sửa theo tên lớp thật trong code (ví dụ `CachingDiagramRepository`, `CachingDiagramVersionRepository`, `CachingShareRepository`, `BoundedPasswordHasher`, `RedisRateLimiter` với `LocalRateLimiter` dự phòng, `ExportJobRepository`).
- **Triển khai:** (a) `docker-compose.yml` (dev, một app); (b) `docker-compose.yml` + `docker-compose.scale.yml` (Nginx, 3 app, Redis, PostgreSQL, worker); (c) máy đo Kaggle: 4 vCPU, hệ thống được đo trên 3 CPU, k6 trên CPU riêng bằng `taskset` (xem `bench/kaggle/env.sh`, ADR-0001).
- **Sequence các luồng mới:** đọc sơ đồ có cache và ETag/304; ghi (UPDATE có điều kiện, cache ghi sau commit, hủy L1 qua pub/sub); tra token link chia sẻ có cache (dấu "đang đổi" trước khi đổi link); đăng nhập qua giới hạn tần suất và bulkhead; refresh token và thu hồi cả họ khi dùng lại; snapshot và khôi phục với `diagram_contents` (một câu lệnh CTE); xuất sơ đồ (claim, lease, fencing); tắt êm và khởi động lại cuốn chiếu.
- Mỗi sơ đồ một hai câu giải thích và link tới ADR tương ứng. Không chép lại nội dung ADR.

**4.2. [luong-nghiep-vu.md](luong-nghiep-vu.md).** Hiện có 8 luồng (1-7 là file `.drawio.svg` trong `docs/diagrams/`, 8 là Mermaid). Kế hoạch yêu cầu thêm: đọc có cache, ghi và cập nhật cache, (cộng tác nếu làm B8). Thêm ít nhất:

- "Đọc sơ đồ có cache và ETag" (L1 → L2 → CSDL; kiểm quyền trước khi trả 304).
- "Cập nhật sơ đồ và cache" (UPDATE có điều kiện; sau commit ghi cache chỉ khi version mới hơn; tầng sàn version khi thấy bản cũ; tin hủy L1 tới các instance khác).
- "Đăng nhập khi có giới hạn tần suất" (theo địa chỉ ở filter, theo email ở `AuthService`, bulkhead băm, 429/503 kèm `Retry-After`).
- Sửa luồng 3 (refresh token) cho họ token của B5 nếu sơ đồ chưa có.
- Thêm mục mới vào mục lục và bảng mã lỗi nếu có mã mới.

Dùng Mermaid cho luồng mới cho thống nhất với mục 8; không cần vẽ lại 1-7.

**4.3. [openapi.yaml](openapi.yaml).** Chạy app rồi xuất lại (`curl -o docs/openapi.yaml http://localhost:8080/v3/api-docs.yaml`); `git diff` phải trống nếu API không đổi. Kế hoạch nhắc mã 412: API hiện không dùng `If-Match` nên không trả 412 (PUT dùng `version` trong body, sai thì 409). Ghi điều này vào phần "khác kế hoạch" của ket-qua thay vì thêm 412.

**4.4. README.**

- Mục 7 thành "Pha 2: kiến trúc và kết quả": tóm tắt kiến trúc (link `kien-truc.md`), bảng kết quả chính C0 → C-final của việc 3, cách chạy lại (link `bench/README.md`, notebook công khai).
- Mục 8 (tài liệu liên quan): thêm `kien-truc.md`, `ket-qua.md`, `viec-tiep-theo.md`, ADR mới.
- Bảng thành viên ở đầu README: thêm người và phần việc đã làm.

**4.5. Rà soát chéo.** Một người không viết tài liệu đọc lại toàn bộ: số liệu ở README, ket-qua, ADR phải khớp nhau và khớp `summary.csv`; mọi link mở được (đặc biệt link tới tiêu đề có dấu).

**Xong khi:** mục "`ket-qua.md`, các ADR, `kien-truc.md`, `luong-nghiep-vu.md`, `openapi.yaml`, README mục Pha 2" của checklist đã đánh dấu.

### Việc 5. Notebook Kaggle công khai

1. Dùng chính notebook của phiên `final` (việc 3): ô đầu đã có `REF`, `MATRIX`, kết quả ở tab Output.
2. Trước khi công khai, mở log trong Output và kiểm: không có mật khẩu hay token thật. Bộ đo chỉ dùng tài khoản sinh ra và `JWT_SECRET` riêng cho bộ đo (`bench/kaggle/env.sh`); thấy giá trị khác thì dừng lại hỏi nhóm.
3. **Share → Public**. Lấy link.
4. Thêm link vào README (mục 6 hoặc mục 7) và ket-qua mục 2 (dòng của phiên `final`). Đánh dấu mục cuối của checklist.

### Việc 6. B8: cộng tác theo thao tác (tùy chọn)

Đây là phần Could (điểm cộng). Chỉ bắt đầu khi việc 1 và 2 đã xong, và việc 3, 4, 5, 8 còn đủ thời gian sau đó. B8 dở dang thì không merge; báo cáo vẫn đủ nếu không có B8.

**Bài toán và thiết kế gốc:** [kế hoạch, B8](ke-hoach-pha-2.md#b8-cộng-tác-thời-gian-thực-theo-thao-tác-could-điểm-cộng). Tóm tắt: hai người cùng sửa thì người lưu sau nhận 409 và phải tải lại cả sơ đồ; mỗi lần sửa gửi lại toàn bộ `data` (tới 2 MB). Thiết kế: client gửi thao tác trên từng phần tử (`node.update`, `edge.add`, `node.remove`, ...), server là bộ sắp thứ tự duy nhất cho mỗi sơ đồ, thao tác trên hai phần tử khác nhau luôn giao hoán nên không cần OT hay CRDT; sự kiện đẩy tới client qua WebSocket (STOMP) và Redis pub/sub giữa các instance. Mục tiêu QA-C1: tỉ lệ 409 gần 0 khi sửa khác phần tử, độ trễ lan truyền p95 ≤ 200 ms.

Kế hoạch viết trước B1-B7, nên phải chỉnh cho kiến trúc hiện tại. Những điểm phải giữ:

- **Quyền:** chỉ qua `DiagramAccess` (`EDIT` cho PATCH, `VIEW` cho `ops?since=` và đăng ký nhận sự kiện). Không viết `caller.canX(...)` trong service.
- **Ghi `diagrams` chỉ qua `DiagramRepository`**, để `CachingDiagramRepository` ghi trạng thái mới vào cache sau commit. Không sửa bảng `diagrams` bằng SQL ở adapter khác.
- **Mỗi lần ghi `data` phải ghi `content_hash`** (`ContentHash.of` của đúng chuỗi JSON app ghi xuống, B7). Không có hash thì snapshot sau đó sai.
- **`DiagramData.of(json)`** kiểm cấu trúc và giới hạn 2 MB của kết quả sau khi áp thao tác: thao tác hợp lệ mà làm sơ đồ vượt 2 MB thì trả 400, không ghi gì.
- **Transaction ngắn**, không gọi Redis hay gửi WebSocket trong transaction: phát sự kiện sau commit.
- **Ứng dụng worker không có web server:** mọi cấu hình WebSocket phải có `@ConditionalOnWebApplication` (`ExportWorkerProcessE2eTest` sẽ báo nếu thiếu).

**Các bước:**

1. **ADR-0010** (đề xuất trước khi viết code, để nhóm duyệt): sửa theo thao tác thay vì CRDT (kế hoạch, mục 4.4 đã có lý do); thứ tự do server quyết; xung đột cùng trường thì ghi sau thắng; giới hạn giữ `diagram_ops`; cách client bắt kịp khi hụt sự kiện; cách xử lý PUT và khôi phục (thay cả nội dung) trong luồng thao tác.
2. **Domain (Java thuần, test thuần):**
   - `DiagramOperation` (sealed interface: `NodeAdd`, `NodeUpdate`, `NodeRemove`, `EdgeAdd`, `EdgeUpdate`, `EdgeRemove`) và một lớp áp thao tác lên nội dung, trả nội dung mới cùng danh sách `applied` và `rejected`.
   - Quy tắc: thao tác lên phần tử không còn thì chỉ thao tác đó bị từ chối (không 409 cả lô); xóa node thì xóa luôn các edge nối vào; `edge.add` tới node không có thì từ chối; `node.add` trùng id thì từ chối.
   - Unit test: hai thao tác trên hai phần tử khác nhau cho cùng kết quả theo mọi thứ tự; xóa node kéo theo edge; lô có thao tác hỏng vẫn áp các thao tác còn lại.
3. **Migration `V8__diagram_ops.sql`:** bảng `diagram_ops (diagram_id UUID REFERENCES diagrams(id) ON DELETE CASCADE, version INT, ops JSONB, actor_id UUID NULL, share_id UUID NULL, created_at TIMESTAMPTZ DEFAULT now(), PRIMARY KEY (diagram_id, version))`. Giữ N bản gần nhất mỗi sơ đồ (ví dụ 500): xóa bản cũ hơn trong cùng transaction khi ghi, không cần job dọn. Ghi một dòng đánh dấu "thay toàn bộ" (`ops` rỗng, kiểu `replace`) cho mỗi lần PUT hay khôi phục, để client đọc `ops?since=` biết phải tải lại cả sơ đồ.
4. **Service `applyOperations(diagramId, caller, baseVersion, ops)`** trong `DiagramService`, chạy trong `TransactionRunner`:
   1. `DiagramAccess.requireLocked(diagramId, caller, EDIT)` (khóa dòng, các PATCH cùng sơ đồ xếp hàng);
   2. đọc `data` hiện tại (một câu SELECT; cần nội dung để áp thao tác);
   3. áp thao tác, `DiagramData.of(...)`;
   4. `updateIfVersion` qua `DiagramRepository` (version + 1, `content_hash` mới);
   5. ghi `diagram_ops`;
   6. sau commit: phát sự kiện `{diagramId, version, ops đã áp, actor}`.

   Khác PUT: `baseVersion` cũ hơn vẫn được áp, vì thao tác áp lên bản mới nhất; `baseVersion` chỉ để client biết mình thiếu những gì. Đánh đổi phải ghi trong ADR: mỗi PATCH vẫn đọc và ghi toàn bộ `data` trong CSDL (lợi ích là ít byte qua mạng và không 409, không phải ít việc cho CSDL). Áp thao tác thẳng bằng hàm `jsonb` trong SQL phức tạp hơn nhiều; chỉ làm nếu số đo cho thấy cần.
5. **API:**
   - `PATCH /api/v1/diagrams/{id}/content` → `200 {version, applied, rejected}`; 400 nếu thao tác sai cấu trúc; quyền như PUT (chủ sở hữu, link `EDIT`).
   - `GET /api/v1/diagrams/{id}/ops?since=<version>` → danh sách thao tác sau `since`; 410 nếu `since` cũ hơn bản giữ lại hoặc có dòng "thay toàn bộ" (client tải lại sơ đồ).
   - Body nhận qua `RequestSizeLimitFilter` như mọi request khác. Nginx không gửi lại PATCH (đã có quy tắc trong `AGENTS.md`).
   - Cập nhật OpenAPI.
6. **Phát sự kiện:** port `DiagramEventPublisher` trong `domain`. Adapter: một bản trong JVM (cache `none`, `local`, một instance) và một bản Redis pub/sub (`redis`, `two-level`). Có thể dùng chung kết nối pub/sub mà `RedisCacheMonitor` đang dùng để hủy L1, nhưng kênh riêng. Redis lỗi thì client hụt sự kiện: client thấy version nhảy cóc thì gọi `ops?since=`. Không bao giờ chặn request vì không gửi được sự kiện.
7. **WebSocket (Spring WebSocket + STOMP):**
   - Endpoint `/api/v1/ws`, broker đơn giản cho `/topic/diagrams/{id}`.
   - Xác thực một lần lúc CONNECT trong một `ChannelInterceptor` (JWT hoặc `X-Share-Token`), dùng lại đúng phần kiểm token của filter bảo mật hiện có, không viết thêm bản thứ hai.
   - Lúc SUBSCRIBE: kiểm `VIEW` qua `DiagramAccess`.
   - **Thu hồi link phải có hiệu lực ngay** (`AGENTS.md`, mục Security). Phiên WebSocket đang mở bằng một link vừa bị thu hồi phải bị đóng: phát một sự kiện "link bị thu hồi" tới mọi instance, instance đóng các phiên dùng token đó. JWT hết hạn thì đóng phiên lúc hết hạn.
   - `SecurityConfig`: mở đường bắt tay WebSocket, giữ thứ tự filter (`RequestSizeLimitFilter`, `TrustedProxyHeaderFilter`, giới hạn tần suất).
8. **Nginx** (`deploy/nginx/server.conf`, chỉ sửa ở đây):
   - Thêm `location` cho `/api/v1/ws` với `proxy_http_version 1.1`, header `Upgrade` và `Connection "upgrade"`, `proxy_read_timeout` dài hơn nhịp heartbeat của STOMP.
   - Giữ nguyên cách ghi đè `X-Forwarded-For`.
   - CI chạy `nginx -t`; thêm vào `NginxFailoverE2eTest` một ca WebSocket đi qua Nginx.
9. **Tắt êm và khởi động lại cuốn chiếu:** phiên WebSocket không tự kết thúc nên sẽ giữ instance tới hết `SHUTDOWN_TIMEOUT`. Khi instance nhận SIGTERM, gửi cho client lệnh kết nối lại (hoặc đóng phiên) để client nối sang instance khác, theo đúng thứ tự pha `SmartLifecycle` trong `AGENTS.md`. `GracefulShutdownE2eTest` phải xanh; thêm một ca có phiên WebSocket đang mở.
10. **Test:**
    - Unit test domain (bước 2) và test service với port giả.
    - E2E PATCH theo vai trò: chủ, link `EDIT` được; link `VIEW` 403; khách 401; người khác 403 hoặc 404 như các endpoint hiện có; payload sai 400; vượt 2 MB sau khi áp 400.
    - **Test hội tụ:** nhiều client gửi thao tác ngẫu nhiên cùng lúc. Trạng thái cuối trong CSDL phải bằng kết quả phát lại `diagram_ops`, và bằng trạng thái mà mỗi client dựng lại từ các sự kiện nhận được.
    - Hai instance thật (theo mẫu `TwoInstanceCacheE2eTest`): sửa ở instance A, client nối với instance B nhận được sự kiện; link bị thu hồi ở A thì phiên ở B bị đóng.
    - `SqlPerRequestE2eTest`: thêm hàng cho PATCH và `ops?since=`.
    - `ArchitectureTest`: xem việc 2.
11. **Đo (W4, ma trận `b8`):**
    - Script k6 mới `bench/k6/collab.js`: 20 VU cùng mở một sơ đồ, mỗi VU sửa một phần tử khác nhau mỗi giây. Mỗi VU giữ một kết nối WebSocket (module WebSocket của k6; tên module tùy phiên bản k6 mà `setup.sh` cài, xem tài liệu k6; khung STOMP tự viết vì k6 không có sẵn) và đo độ trễ lan truyền: thời điểm gửi ghi trong thao tác, so với lúc VU khác nhận sự kiện (cùng máy nên cùng đồng hồ).
    - So C7 (PUT toàn bộ, `v2.7-b7`) với C8 (PATCH và WebSocket): tỉ lệ 409, số lần sửa thành công mỗi giây, byte mỗi lần sửa, p95 xử lý, p95 lan truyền; C8 với 1 và 3 instance.
    - Thêm phần W4 vào `report.py` (theo mẫu phần WH, W6) và ma trận `b8` vào `run_matrix.sh`. Chạy thử trong container trước khi lên Kaggle.
12. **Tài liệu:** ADR-0010 (kèm số đo); ket-qua mục B8; luồng "Cộng tác" trong `luong-nghiep-vu.md`; README; `AGENTS.md` (quy tắc mới: sự kiện sau commit, quyền khi CONNECT, SUBSCRIBE, đóng phiên khi thu hồi); tag `v2.8-b8`.

Có thể làm sau nếu còn thời gian: danh tính khách (`guestId` theo phiên WebSocket) và presence (ai đang mở sơ đồ) bằng Redis có TTL (kế hoạch, B8 mục 4).

### Việc 7. Các phép đo và cải tiến tùy chọn khác

Mỗi việc dưới đây độc lập; chỉ làm khi các việc bắt buộc đã xong.

| Việc | Vì sao | Cách làm | Thời gian |
|---|---|---|---|
| Ma trận `b6r` | B6 chưa đạt QA-P4 (+64% p95) vì worker chung CPU với API. Cần biết riêng lập lịch SCHED_IDLE kéo p95 về được bao nhiêu ([ket-qua 10.7](pha-2/ket-qua.md#107-đo-lại-với-sched_idle-ma-trận-b6r-tùy-chọn)) | Notebook `REF = "v2.6.1"` (hoặc `v2.7-b7`), `MATRIX = "b6r"`; điền ket-qua 10.7, ADR-0008 | 1 giờ |
| Ma trận `tune` | Mục "Tinh chỉnh runtime" của checklist B1 chưa đánh dấu (pool Hikari 20, virtual threads) | `MATRIX = "tune"`; nếu không làm thì ghi lý do vào checklist (phiên `b3` đã cho thấy pool không phải nút thắt) | 1,5 giờ |
| Ma trận `b4r` | Chỉ cần nếu lượt đo cuối (việc 3) không có W7r ở 3 instance | `REF = "v2.4.1"`, `MATRIX = "b4r"` | 3,5-4 giờ |
| B5: giới hạn tốc độ băm | QA-R1 chưa đạt: bulkhead giới hạn số phép băm cùng lúc, không giới hạn được dưới một lõi CPU ([ket-qua 9.2](pha-2/ket-qua.md#92-w5-các-endpoint-khác-trong-lúc-bão-qa-r1)) | Thêm giới hạn số phép băm mỗi giây (token bucket trước `BoundedPasswordHasher`), đo lại bằng `b5`; ADR-0007 thêm mục | 2-3 ngày |
| B7: lưu delta | QA-ST1 không đạt vì khử trùng lặp chỉ gộp bản trùng hệt ([ADR-0009](adr/0009-luu-phien-ban-theo-noi-dung.md), "Hướng tiếp") | Lưu delta với một bản đầy đủ sau mỗi k phiên bản (k = 10: khoảng 20% dung lượng hiện nay). Đổi lại, đọc và khôi phục phải dựng JSON trong app, trái quy tắc "copy `data` trong CSDL": cần ADR mới và đo lại W3 | 1-2 tuần |

### Việc 8. Báo cáo cuối và slide

- Khung cho mỗi bài toán (kế hoạch mục 7): kịch bản chất lượng → số liệu trước → thay đổi → số liệu sau → **vì sao** (chỉ số phía server: CPU từng tiến trình, SQL mỗi request, hit ratio, GC) → đánh đổi và giới hạn.
- Kết quả âm và mục tiêu không đạt vẫn trình bày, kèm giải thích: QA-S1 (B4), QA-R1 (B5), QA-P4 (B6), QA-ST1 (B7). Đó cũng là kết luận kiến trúc.
- Nguồn: ket-qua.md (số liệu, biểu đồ trong `bench/results/<phiên>/charts/`), các ADR (lý do, phương án đã cân nhắc), kien-truc.md (sơ đồ), danh-gia-hien-trang.md (hiện trạng M0).
- Slide gợi ý: bài toán và phạm vi; phương pháp đo; hiện trạng C0; mỗi bài toán một hai slide; kết quả tổng C0 → C-final; bảng QA; giới hạn và hướng tiếp.

## 6. Checklist cho mỗi PR

- [ ] Nhánh từ `main` mới nhất, tên `pha2-<việc>`.
- [ ] `./mvnw verify` xanh ở máy; CI xanh trên PR và trên `main` sau khi merge.
- [ ] Không đổi tầng sai: `ArchitectureTest` xanh, không thêm import Spring, JPA hay thư viện mới vào `domain`.
- [ ] Đổi số câu SQL thì sửa `SqlPerRequestE2eTest` và giải thích trong PR.
- [ ] Thay đổi CSDL là migration mới (`V8`, `V9`, ...), không sửa migration cũ; `ddl-auto: validate` vẫn qua.
- [ ] Endpoint đổi thì `docs/openapi.yaml` đã xuất lại.
- [ ] Test có cả đường thành công và đường bị từ chối cho chủ, link `EDIT`, link `VIEW`, người khác, khách.
- [ ] Quyết định kiến trúc mới có ADR; tối ưu có số đo trước và sau.
- [ ] README, ket-qua, kế hoạch (checklist) và tài liệu này đã cập nhật.
- [ ] Script mới có quyền thực thi trong git (`git update-index --chmod=+x <file>`, kiểm bằng `git ls-files -s <file>` ra `100755`), `shellcheck` sạch.
- [ ] Không có secret, log thô, `results.tgz` trong commit; commit không có dòng ghi công công cụ AI.

## 7. Những chỗ dễ sai

- **Migration V7 không tương thích ngược.** Nó bỏ cột `diagram_versions.data`, nên app cũ hơn `v2.7-b7` không chạy được trên CSDL đã migrate. Triển khai thì tắt mọi instance cũ trước rồi mới chạy bản mới; quay lại bản cũ thì phải khôi phục CSDL từ bản sao lưu.
- **Ghi `diagrams` ngoài `DiagramRepository`**, hoặc ghi `data` mà không ghi `content_hash`: cache trả bản cũ hoặc snapshot sai mà không test nào thấy ngay. Đọc kỹ các mục cache và B7 trong `AGENTS.md` trước khi sửa tầng dữ liệu.
- **Thêm PostgreSQL hay Redis vào readiness**: một sự cố của CSDL làm Nginx bỏ mọi instance cùng lúc. Readiness chỉ báo về chính instance.
- **Tin `X-Forwarded-For` từ client**: chỉ `TrustedProxyHeaderFilter` được đọc header này. Cấu hình Nginx phải ghi đè, không nối thêm.
- **E2E đều chạy từ 127.0.0.1**, nên `E2eTestBase` nâng giới hạn theo địa chỉ; giới hạn theo email vẫn thật. Test nào đăng nhập sai nhiều lần với cùng một email sẽ bị chặn từ lần thứ 6. Test giới hạn tần suất cho mỗi client giả một `X-Forwarded-For` riêng.
- **`@WebMvcTest`** import `WebSliceTestConfig`, không import `SecurityConfig` một mình.
- **Cấu hình mới cần web server** mà không có `@ConditionalOnWebApplication` làm hỏng profile `worker`.
- **Phiên Kaggle:**
  - Quên bật Internet thì setup lỗi ngay.
  - Phiên tối đa 12 giờ; kết quả được ghi sau từng lần chạy, nên phiên dừng giữa chừng vẫn còn các lần đã xong.
  - Máy có thể khác nhau giữa các phiên (`env.txt` ghi lại); chỉ so cấu hình trong cùng phiên.
  - Bộ đo build jar từ tag: thay đổi chưa gắn tag thì không có trên Kaggle.
- **Chạy bộ đo trên máy với dữ liệu nhỏ** cho kết quả lạ không có trên Kaggle (ví dụ W3 với 200 VU trên khoảng 20 sơ đồ lớn sinh 409 ở mọi cấu hình, kể cả bản trước B7). Đừng sửa code vì những con số này; xem lại số trên Kaggle trước.
- **Notebook** `bench/kaggle/diagramio-bench.ipynb` dùng xuống dòng CRLF; git có thể cảnh báo, giữ nguyên.
- **Script `.sh` tạo trên Windows** mất quyền thực thi trong git; CI và Kaggle chạy chúng bằng `bash` nên vẫn chạy, nhưng quy tắc của repo là `100755`.

## 8. Muốn biết X thì đọc ở đâu

| Muốn biết | Đọc |
|---|---|
| Quy tắc code bắt buộc | [AGENTS.md](../AGENTS.md) |
| Kế hoạch, kịch bản W1-W7, QA-* | [ke-hoach-pha-2.md](ke-hoach-pha-2.md) |
| Hiện trạng trước pha 2 (C0) | [pha-2/danh-gia-hien-trang.md](pha-2/danh-gia-hien-trang.md) |
| Mọi số đo, giới hạn, việc tiếp | [pha-2/ket-qua.md](pha-2/ket-qua.md) |
| Đo thế nào cho đúng | [ADR-0001](adr/0001-phuong-phap-do.md), [bench/README.md](../bench/README.md) |
| Truy cập dữ liệu, UPDATE có điều kiện, snapshot trong CSDL | [ADR-0002](adr/0002-toi-uu-truy-cap-du-lieu.md) |
| Cache sơ đồ, ETag, sàn version, Redis hỏng | [ADR-0003](adr/0003-cache-hai-tang-etag.md) |
| Cache token link chia sẻ, thu hồi ngay | [ADR-0004](adr/0004-cache-token-chia-se.md) |
| Giới hạn body, khởi động khi Redis chết, CI, image | [ADR-0005](adr/0005-ra-soat-gia-co-sau-b3.md) |
| Nhiều instance, Nginx, tắt êm, khởi động lại cuốn chiếu | [ADR-0006](adr/0006-mo-rong-ngang-san-sang.md) |
| Giới hạn tần suất, bulkhead, họ refresh token | [ADR-0007](adr/0007-bao-ve-dang-nhap.md) |
| Hàng đợi xuất sơ đồ, worker | [ADR-0008](adr/0008-xuat-so-do-bat-dong-bo.md) |
| Lưu phiên bản theo nội dung | [ADR-0009](adr/0009-luu-phien-ban-theo-noi-dung.md) |
| Luồng xử lý từng chức năng | [luong-nghiep-vu.md](luong-nghiep-vu.md) |
| Đặc tả API | [openapi.yaml](openapi.yaml) |
| Thêm cấu hình hay ma trận đo | [bench/README mục 6](../bench/README.md#6-thêm-một-cấu-hình-mới), [run_matrix.sh](../bench/kaggle/run_matrix.sh) |
