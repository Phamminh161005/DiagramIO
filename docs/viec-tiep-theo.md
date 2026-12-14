# Việc tiếp theo của pha 2 (tài liệu bàn giao)

Tài liệu này dành cho thành viên nhận làm tiếp pha 2 mà không theo dõi các phiên làm việc trước. Đọc xong phải biết: cái gì đã xong, cái gì còn thiếu, làm từng việc theo các bước nào, làm xong thì cần nộp lại những gì.

- Cập nhật ngày 14/12/2026 sau phiên Kaggle cuối `20261213-135759-final` (C-final = `v2.8.1`). Việc đo tổng và đồng bộ tài liệu đã hoàn tất; notebook Kaggle vẫn cần được công khai để thêm liên kết bàn giao.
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
   - [Việc 6. B8: cộng tác theo thao tác, phiên Kaggle `b8` (đã xong)](#việc-6-b8-cộng-tác-theo-thao-tác-phiên-kaggle-b8-đã-xong)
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
4. [docs/pha-2/ket-qua.md](pha-2/ket-qua.md): mục 1 (tóm tắt), 5 (đánh giá theo QA), 13 (giới hạn), 14 (việc tiếp theo).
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
| B7 | Lưu nội dung phiên bản một lần cho mỗi sơ đồ (khử trùng lặp theo SHA-256) | `v2.7-b7` | 0009 | [`20261207-201055-b7`](../bench/results/20261207-201055-b7/report.md) | WH giảm 15% dung lượng, QA-ST1 chưa đạt; W3 có p95 lưu phiên bản tăng 28% do băm trong CSDL các sơ đồ ghi trước B7, đã sửa bằng migration V8 (ADR-0009 mục 7); V7 mất 46,9 giây |
| B8 | Cộng tác theo thao tác: PATCH từng phần tử, sự kiện qua WebSocket STOMP và Redis | `v2.8-b8`, sửa ở `v2.8.1` | 0010 | [`20261213-044756-b8`](../bench/results/20261213-044756-b8/report.md) | 20 người sửa: 409 88,3% → 0%, lan truyền p95 2.685 → 62-68 ms (QA-C1 đạt ở 1 và 3 instance); 50 người sửa vượt trần khóa dòng (khoảng 50 lần sửa mỗi giây, sơ đồ 50 KB); sự kiện sai thứ tự giữa các instance, đã sửa ở `v2.8.1` ([ket-qua 12.4-12.5](pha-2/ket-qua.md#124-phiên-kaggle-b8)) |

Những gì còn thiếu so với [checklist của kế hoạch](ke-hoach-pha-2.md#9-checklist):

- [x] Số đo Kaggle của B7 (ma trận `b7`). [Kết quả B7](pha-2/ket-qua.md#11-b7-lưu-phiên-bản-theo-nội-dung)
- [x] `ArchitectureTest` mở rộng; `AGENTS.md` cập nhật quy tắc pha 2. Xem [quy tắc](../AGENTS.md#architecture) và [kiểm thử](../src/test/java/com/diagramio/ArchitectureTest.java).
- [x] B8: code, test, tài liệu (tag `v2.8-b8`, ADR-0010).
- [x] Phiên Kaggle `b8` và bản sửa `v2.8.1` ([việc 6](#việc-6-b8-cộng-tác-theo-thao-tác-phiên-kaggle-b8-đã-xong), [kết quả B8](pha-2/ket-qua.md#124-phiên-kaggle-b8)).
- [x] Lượt đo cuối C0 so với C-final trong cùng phiên Kaggle: [`20261213-135759-final`](../bench/results/20261213-135759-final/report.md); tổng hợp ở [ket-qua mục 13](pha-2/ket-qua.md#13-lượt-đo-tổng-cuối-c0--c-final). Các cảnh báo và kết quả không đạt được giữ nguyên.
- [x] Đồng bộ tài liệu kết thúc pha 2: `ket-qua.md`, ADR-0006/0009/0010, rà soát kiến trúc, luồng nghiệp vụ, OpenAPI và README. Bảng tổng ở README mục 7; đối chiếu phạm vi/điểm QA ở mục 13 của kết quả.
- [x] Notebook Kaggle công khai: [notebookb7 – Output](https://www.kaggle.com/code/toannguyvn18/notebookb7/output), link đã thêm vào README và `ket-qua.md`.
- [x] Tùy chọn: ma trận `b6r` đã chạy trên Kaggle ([kết quả và kết luận](pha-2/ket-qua.md#107-đo-lại-với-sched_idle-ma-trận-b6r-tùy-chọn)). `tune`, `guestId` và presence của B8 vẫn là tùy chọn chưa làm.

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
- Sửa một migration đã có trên `main` (`V1` tới `V9`). Flyway kiểm checksum nên app sẽ không khởi động được. Thay đổi CSDL mới là `V10__<mo_ta>.sql`, `V11__...`.
- Đưa số đo trên máy dev vào báo cáo như kết luận. Pha 2 chỉ so sánh số Kaggle, và hai cấu hình chỉ so với nhau khi đo trong **cùng một phiên** ([ADR-0001](adr/0001-phuong-phap-do.md)). Số máy dev chỉ dùng để thử bộ đo, hoặc cho các đại lượng không phụ thuộc phần cứng (dung lượng, số câu SQL).

**Các test giữ quy tắc, không được làm đỏ hay nới cho qua:**

- `ArchitectureTest`: tầng `domain` chỉ dùng Java thuần; `api` không gọi thẳng `infrastructure`; chỉ `api`, `config`, `infrastructure.security` dùng STOMP và WebSocket.
- `SqlPerRequestE2eTest`: số câu SQL, commit, lần lấy kết nối và số lần chở `data` của từng endpoint. Thay đổi làm đổi các con số này thì sửa con số trong test **cùng PR**, và giải thích trong mô tả PR vì sao số đổi.
- `ManagementEndpointsE2eTest`, `NginxFailoverE2eTest`, `GracefulShutdownE2eTest`, `RateLimitE2eTest`: các quy tắc bảo mật và vận hành ghi trong `AGENTS.md`.
- `CollaborationE2eTest`, `LiveSessionsTest`, `StompAccessInterceptorTest`: quyền của phiên WebSocket, đóng phiên khi mất quyền, hội tụ của các lô thao tác đồng thời (B8).

**Tài liệu:** viết bằng tiếng Việt như các file đang có. Mỗi quyết định kiến trúc mới có một ADR ([mẫu](ke-hoach-pha-2.md#phụ-lục-a-mẫu-adr)), số tiếp theo là **ADR-0011**. Endpoint hay hợp đồng API đổi thì xuất lại `docs/openapi.yaml` (lệnh ở README mục 5, "Việc thường làm khác").

## 4. Danh sách việc

| # | Việc | Bắt buộc | Thời gian ước | Phụ thuộc |
|---|---|---|---|---|
| 1 | Phiên Kaggle `b7` và báo cáo B7 (đã xong) | Có | 112 phút chạy ma trận | Không |
| 2 | Quy tắc pha 2 trong `AGENTS.md`, mở rộng `ArchitectureTest` (đã xong) | Có | Nửa ngày | Không |
| 3 | Lượt đo cuối C0 so với C-final | Có | 1 ngày chuẩn bị + 4-5 giờ máy chạy + 1 ngày viết | Việc 1, 6 (đã xong) |
| 4 | Tài liệu kết thúc: `kien-truc.md`, luồng mới, OpenAPI, README | Có | 2-3 ngày | Việc 3 cho bảng kết quả tổng |
| 5 | Notebook Kaggle công khai | Có | 1 giờ | Việc 3 |
| 6 | B8 và phiên Kaggle `b8` (đã xong, sửa ở `v2.8.1`) | Không (điểm cộng) | Ma trận chạy khoảng 2 giờ | Không |
| 7 | `b6r`, `tune`, cải tiến tùy chọn | Không | Mỗi ma trận 1-1,5 giờ máy chạy | |
| 8 | Báo cáo cuối và slide | Có | 2-3 ngày | Việc 3, 4 |

Việc 1, 2 và 6 đã xong, nên C-final gồm cả B8 và bản sửa sau phiên `b8`: C-final = `v2.8.1`. Cả phiên `b7` lẫn `b8` đều tìm ra một lỗi cần sửa trước lượt đo cuối.

## 5. Chi tiết từng việc

### Việc 1. Phiên Kaggle `b7`

**Đã xong.** Phiên `20261207-201055-b7` có đủ 16 lượt đo, số liệu W3 và thời gian migration trên dữ liệu chuẩn. WH giảm 15% dung lượng so với C6 và xác nhận dùng lại nội dung cho 9.000 bản sao lưu. QA-ST1 chưa đạt mục tiêu giảm 50%. Độ trễ lưu phiên bản trên W3 tăng 28%. Phân tích nêu riêng cảnh báo CPU k6 ở WH và lượt W2 bị bỏ iteration. [Kết quả pha 2, mục 11](pha-2/ket-qua.md#11-b7-lưu-phiên-bản-theo-nội-dung)

Khi cần chạy lại, import [notebook benchmark](../bench/kaggle/diagramio-bench.ipynb) lên Kaggle, chọn CPU, bật Internet và giữ `REF = "v2.7-b7"`, `MATRIX = "b7"`, `REPS = 2`. Chọn **Save Version → Save & Run All (Commit)**. Sau khi tải `results.tgz` từ tab **Output**, lưu báo cáo, CSV, biểu đồ, thông tin môi trường, manifest và các file tóm tắt từng lượt theo quy ước của bộ đo. [Hướng dẫn benchmark](../bench/README.md#1-chạy-trên-kaggle) · [Báo cáo phiên](../bench/results/20261207-201055-b7/report.md)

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
   - B8 đã thêm luật: chỉ `api`, `config` và `infrastructure.security` (interceptor STOMP, kiểm lại quyền của phiên đang mở) được phụ thuộc `org.springframework.messaging..`, `org.springframework.web.socket..`.
3. Mỗi luật mới: thử làm sai một chỗ để thấy test đỏ, rồi bỏ chỗ sai đi.
4. Đánh dấu mục này trong checklist của kế hoạch.

**Xong khi:** `./mvnw verify` xanh; checklist đã đánh dấu.

### Việc 3. Lượt đo cuối C0 so với C-final (đã xong)

**Mục tiêu.** Kết quả tổng của pha 2: C0 (pha 1 + phần đo, tag `v2.0-m0`) so với C-final (mọi cải tiến) trên W1, W2, W3, đo trong **cùng một phiên Kaggle** ([kế hoạch mục 3.7](ke-hoach-pha-2.md#37-các-phép-so-sánh), hàng "Tổng"). Thêm số cho hai chỗ sửa của B4 chưa đo trên 3 instance: chờ JVM ấm khi khởi động lại cuốn chiếu, heap riêng cho mỗi instance ([ket-qua mục 8.5](pha-2/ket-qua.md#85-kiểm-lại-ba-chỗ-sửa)).

**Chốt C-final trước khi viết ma trận.** Đề xuất:

- `Cf`: `v2.8.1` (B7, migration V8, B8 và bản sửa thứ tự sự kiện sau phiên `b8`). Lượt đo này cũng là lần đo lại W3 sau V8 (ADR-0009 mục 7). Một instance sau Nginx, cache `two-level`, giới hạn tần suất và bulkhead như mặc định (bộ đo nâng giới hạn theo địa chỉ, vì mọi request của k6 đến từ một địa chỉ). Đây là cấu hình "mọi cải tiến" mà vẫn công bằng trên một máy.
- `Cf3h`: như `Cf` nhưng 3 instance, mỗi instance heap 2 GB. Chỉ dùng cho W7 và W7r (tính sẵn sàng) và W4 (thứ tự sự kiện giữa các instance), **không** dùng để so sức chứa: phiên `b4` cho thấy 3 instance trên một máy 4 vCPU có sức chứa thấp hơn 1 instance (ADR-0006). Trong báo cáo phải nói rõ vì sao C-final của phần sức chứa là một instance.
- Giữ cùng tổng số kết nối CSDL cho mọi cấu hình (`POOL_TOTAL`, mặc định 12). C0 mặc định 10 kết nối; đặt 12 cho cả C0 để bớt một khác biệt (phiên `b3`: chỉ 0,7-1,0 kết nối đang dùng ở 400 req/s, nên con số này hầu như không ảnh hưởng kết quả).

Bàn với nhóm và ghi quyết định vào ket-qua trước khi chạy: đổi định nghĩa sau khi đã có số đo thì kết quả không còn đáng tin.

**Các bước:**

1. Nhánh `pha2-final`. Trong [bench/kaggle/run_matrix.sh](../bench/kaggle/run_matrix.sh), thêm ma trận `final`. Bản nháp, dựa trên `b12` và `b4r` (sửa tag nếu C-final là tag khác):

   ```bash
     final)
       # Kết quả tổng của pha 2: C0 (pha 1 + phần đo) so với mọi cải tiến (Cf: một instance sau Nginx, cache hai
       # tầng); Cf3h (3 instance, heap riêng 2 GB) chỉ cho W7, W7r và W4: trên một máy, thêm instance làm giảm sức chứa
       # (ADR-0006). CSDL mẫu của Cf chạy migration V2-V9 một lần (MIGRATE_TEMPLATES)
       CONFIGS=(C0 Cf Cf3h)
       DEFAULT_REF=([C0]=v2.0-m0 [Cf]=v2.8.1 [Cf3h]=v2.8.1)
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
         "w4 closed 20 COLLAB_MODE=patch ONLY=Cf3h"
         "w4 closed 50 COLLAB_MODE=patch ONLY=Cf3h"
       )
       PROFILE_PLAN=("w2 fixed 400" "w3 fixed 20 MAX_VUS=200")
       ;;
   ```

   Cũng sửa: dòng chú thích đầu file (thêm `final` vào danh sách và đoạn mô tả), thông báo lỗi `die "ma trận không có: ..."`, danh sách ma trận trong [bench/README mục 1](../bench/README.md#1-chạy-trên-kaggle) và ô markdown đầu notebook.

2. Những chỗ cần kiểm khi thêm ma trận:
   - Cấu hình đầu tiên (`C0`) tạo schema của CSDL mẫu. `Cf` có migration V2-V9 (V7 viết lại bảng phiên bản), nên cần `MIGRATE_TEMPLATES=1` để migration chạy một lần, không chạy lại ở mỗi lần đo. Thời gian ghi ở `template-Cf.txt`.
   - W4 trong `final` chỉ chạy ở `Cf3h`, để đo bản sửa thứ tự sự kiện của `v2.8.1` trên Kaggle (phiên `b8` đã so cách cũ và cách mới). Kỳ vọng: không lượt nào có version hụt hay sai thứ tự ở client, bảng "Dòng sự kiện" của báo cáo có `chờ thứ tự` lớn hơn 0 và `bỏ qua sau khi chờ` bằng 0 (trừ khi Redis lỗi). Thêm khoảng 30 phút.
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

**Kết quả:** phiên [`20261213-135759-final`](../bench/results/20261213-135759-final/report.md) dùng `v2.8.1`, có W1–W3, W3 sau V8, W4 trên 3 instance, W7 và W7r. Kết quả tổng, QA cuối và các cảnh báo được ghi ở [ket-qua mục 13](pha-2/ket-qua.md#13-lượt-đo-tổng-cuối-c0--c-final). W7r không ổn định lại trong cửa sổ đo; mục tiêu QA-C1 không đạt ở W4 50 người.

**Xong khi:** hoàn tất; giữ phiên đo và kết quả ở `bench/results/20261213-135759-final/`.

### Việc 4. Tài liệu kết thúc pha 2

**Mục tiêu.** Đủ các sản phẩm bàn giao ở [kế hoạch mục 7](ke-hoach-pha-2.md#7-sản-phẩm-bàn-giao).

**4.1. [docs/pha-2/kien-truc.md](pha-2/kien-truc.md)** (đã rà lại sau lượt đo cuối; kiến trúc `v2.8.1` và thứ tự sự kiện đã có). Vẽ bằng Mermaid trong markdown (GitHub hiển thị trực tiếp; `luong-nghiep-vu.md` mục 8 đã dùng). Nội dung:

- **C4 mức Context và Container, trước và sau.** Trước (pha 1): client → Spring Boot (một tiến trình) → PostgreSQL. Sau: client → Nginx → N instance API (Caffeine L1) → PostgreSQL, Redis (L2, pub/sub hủy L1, bucket giới hạn tần suất, cache token); worker xuất sơ đồ (cùng jar, profile `worker`) → PostgreSQL (`export_jobs`, `LISTEN/NOTIFY`); cổng quản trị 9090 (Actuator `health`, `prometheus`) chỉ trên `127.0.0.1`.
- **C4 mức Component của API:** 3 tầng `api` → `domain` → `infrastructure`, `config` nối dây; các port của domain và adapter của chúng. Bảng port và adapter đã có ở [kế hoạch mục 4.3](ke-hoach-pha-2.md#43-port-và-adapter-mới): sửa theo tên lớp thật trong code (ví dụ `CachingDiagramRepository`, `CachingDiagramVersionRepository`, `CachingShareRepository`, `BoundedPasswordHasher`, `RedisRateLimiter` với `LocalRateLimiter` dự phòng, `ExportJobRepository`).
- **Triển khai:** (a) `docker-compose.yml` (dev, một app); (b) `docker-compose.yml` + `docker-compose.scale.yml` (Nginx, 3 app, Redis, PostgreSQL, worker); (c) máy đo Kaggle: 4 vCPU, hệ thống được đo trên 3 CPU, k6 trên CPU riêng bằng `taskset` (xem `bench/kaggle/env.sh`, ADR-0001).
- **Sequence các luồng mới:** đọc sơ đồ có cache và ETag/304; ghi (UPDATE có điều kiện, cache ghi sau commit, hủy L1 qua pub/sub); tra token link chia sẻ có cache (dấu "đang đổi" trước khi đổi link); đăng nhập qua giới hạn tần suất và bulkhead; refresh token và thu hồi cả họ khi dùng lại; snapshot và khôi phục với `diagram_contents` (một câu lệnh CTE); xuất sơ đồ (claim, lease, fencing); tắt êm và khởi động lại cuốn chiếu.
- Mỗi sơ đồ một hai câu giải thích và link tới ADR tương ứng. Không chép lại nội dung ADR.

**4.2. [luong-nghiep-vu.md](luong-nghiep-vu.md).** Đã rà lại sau lượt đo cuối. Tài liệu có 12 luồng (1-7 là file `.drawio.svg` trong `docs/diagrams/`, 8-12 là Mermaid), gồm luồng cộng tác B8 và thứ tự sự kiện `v2.8.1`. Danh sách kế hoạch yêu cầu:

- "Đọc sơ đồ có cache và ETag" (L1 → L2 → CSDL; kiểm quyền trước khi trả 304).
- "Cập nhật sơ đồ và cache" (UPDATE có điều kiện; sau commit ghi cache chỉ khi version mới hơn; tầng sàn version khi thấy bản cũ; tin hủy L1 tới các instance khác).
- "Đăng nhập khi có giới hạn tần suất" (theo địa chỉ ở filter, theo email ở `AuthService`, bulkhead băm, 429/503 kèm `Retry-After`).
- Sửa luồng 3 (refresh token) cho họ token của B5 nếu sơ đồ chưa có.
- Thêm mục mới vào mục lục và bảng mã lỗi nếu có mã mới.

Dùng Mermaid cho luồng mới cho thống nhất với mục 8; không cần vẽ lại 1-7.

**4.3. [openapi.yaml](openapi.yaml).** Đã rà soát với API B8; đường dẫn PATCH, `ops?since=` và WebSocket STOMP khớp triển khai. Không đổi hợp đồng API trong lượt cuối nên không cần sinh lại file. API không dùng `If-Match`, do đó PUT dùng `version` trong body và trả 409 khi lệch, không trả 412.

**4.4. README.**

- Mục 7 thành "Pha 2: kiến trúc và kết quả": tóm tắt kiến trúc (link `kien-truc.md`), bảng kết quả chính C0 → C-final của việc 3, cách chạy lại (link `bench/README.md`, notebook công khai).
- Mục 8 (tài liệu liên quan): thêm `kien-truc.md`, `ket-qua.md`, `viec-tiep-theo.md`, ADR mới.
- Bảng thành viên ở đầu README: thêm người và phần việc đã làm.

**4.5. Rà soát chéo.** Một người không viết tài liệu đọc lại toàn bộ: số liệu ở README, ket-qua, ADR phải khớp nhau và khớp `summary.csv`; mọi link mở được (đặc biệt link tới tiêu đề có dấu).

**Kết quả:** cập nhật kết quả tổng và QA; rà soát tài liệu kiến trúc, luồng, OpenAPI và README đã đồng bộ với `v2.8.1` và phiên cuối. Notebook Kaggle đã công khai và liên kết ở README mục 7 cùng `ket-qua` mục 2 (xem Việc 5).

**Xong khi:** hoàn tất.

### Việc 5. Notebook Kaggle công khai

1. Dùng chính notebook của phiên `final` (việc 3): ô đầu đã có `REF`, `MATRIX`, kết quả ở tab Output.
2. Trước khi công khai, mở log trong Output và kiểm: không có mật khẩu hay token thật. Bộ đo chỉ dùng tài khoản sinh ra và `JWT_SECRET` riêng cho bộ đo (`bench/kaggle/env.sh`); thấy giá trị khác thì dừng lại hỏi nhóm.
3. [x] **Share → Public**. Notebook [`notebookb7`](https://www.kaggle.com/code/toannguyvn18/notebookb7/output) đã được chủ notebook công khai.
4. [x] Thêm link vào README mục 7 và `ket-qua` mục 2 (dòng của phiên `final`).

### Việc 6. B8: cộng tác theo thao tác, phiên Kaggle `b8` (đã xong)

B8 có code, test, tài liệu và số đo Kaggle: tag `v2.8-b8`, bản sửa `v2.8.1`, [ADR-0010](adr/0010-cong-tac-theo-thao-tac.md), [ket-qua mục 12](pha-2/ket-qua.md#12-b8-cộng-tác-theo-thao-tác), phiên [`20261213-044756-b8`](../bench/results/20261213-044756-b8/report.md).

**Đã có:**

- `PATCH /api/v1/diagrams/{id}/content`: một lô thao tác trên từng phần tử (`node.add`, `node.update`, `node.remove`, `edge.add`, `edge.update`, `edge.remove`). `CollaborationService.applyOperations` khóa dòng sơ đồ, áp lô bằng `DiagramEditor` lên bản mới nhất, ghi qua `DiagramRepository` (version + 1, `content_hash`) và ghi lô vào `diagram_ops` (migration V9, giữ 500 lô mỗi sơ đồ), tất cả trong một transaction. Thao tác không áp được chỉ bị từ chối riêng nó. `baseVersion` cũ vẫn được áp; lớn hơn version hiện tại thì 409.
- `GET /api/v1/diagrams/{id}/ops?since=`: chỉ trả lịch sử liền mạch tới version hiện tại; có PUT, khôi phục, lô đã bị cắt hoặc quá 2 MB ở giữa thì 410 (client tải lại sơ đồ).
- WebSocket STOMP tại `/api/v1/ws`, chỉ từ server tới client. CONNECT cần JWT hoặc link (401), SUBSCRIBE `/topic/diagrams/{id}` cần `VIEW`, SEND bị từ chối. Sự kiện phát sau commit, giữa các instance qua Redis pub/sub (kênh riêng, không dùng chung kênh của cache). Từ `v2.8.1`, mỗi instance giao sự kiện của một sơ đồ theo thứ tự version (`EventSequencer`, `diagramio.collab.reorder-wait`, mặc định 100 ms).
- Quyền của phiên đang mở: đổi vai trò hay thu hồi link, PUT (đổi công khai), khôi phục, xóa sơ đồ thì mọi phiên của sơ đồ được kiểm lại ngay, mất quyền thì bị đóng; ngoài ra quyền không bao giờ cũ hơn 5 giây khi một sự kiện tới phiên.
- Tắt êm (phiên nhận 1001 trước khi Tomcat dừng) và Nginx (`Upgrade` chỉ cho lần bắt tay WebSocket, `worker_shutdown_timeout 10s`).
- Test: `CollaborationE2eTest` (23 ca, gồm test hội tụ), hai instance, `CollaborationOrderingE2eTest` (thứ tự sự kiện qua hai instance, một instance có kết nối Redis chậm), `EventSequencerTest`, tắt êm, Nginx, `SqlPerRequestE2eTest`, `ArchitectureTest`. Quy tắc ở [AGENTS.md, mục Collaboration (B8)](../AGENTS.md#collaboration-b8).
- W4 (`bench/k6/collab.js`), ma trận `b8`, mục "Cộng tác (W4, B8)" trong `report.md`, có thêm bảng "Dòng sự kiện" (bộ đếm `held`, `missed`, `late`, `dropped`, `remote_failed` ở server).

**Kết quả phiên `b8`** (chi tiết ở [ket-qua 12.4](pha-2/ket-qua.md#124-phiên-kaggle-b8)):

- QA-C1 đạt ở 20 người sửa, cả 1 và 3 instance: 0% 409, lan truyền p95 62-68 ms. Cách cũ: 88% 409, lan truyền p95 2,7 giây.
- 50 người sửa một sơ đồ 50 KB vượt trần: không có 409, nhưng PATCH xếp hàng trên khóa dòng (62-190 ms chờ khóa trung bình), lan truyền p95 538-579 ms. Trần khoảng 50 lần sửa mỗi giây cho một sơ đồ cỡ này; hướng tiếp là gộp các lần sửa (kế hoạch, B8 mục 5).
- Với 3 instance, khoảng 0,01% sự kiện tới phiên sai thứ tự (không mất gì). Đã sửa ở `v2.8.1` ([ket-qua 12.5](pha-2/ket-qua.md#125-sự-kiện-sai-thứ-tự-ở-3-instance-và-bản-sửa-v281)); lượt đo cuối chạy lại W4 ở `Cf3h` để đo bản sửa (việc 3).

**Chưa làm, tùy chọn:** danh tính khách (`guestId` theo phiên WebSocket) và presence (ai đang mở sơ đồ) bằng Redis có TTL (kế hoạch, B8 mục 4; ADR-0010 mục 8).

### Việc 7. Các phép đo và cải tiến tùy chọn khác

Mỗi việc dưới đây độc lập; chỉ làm khi các việc bắt buộc đã xong.

| Việc | Vì sao | Cách làm | Thời gian |
|---|---|---|---|
| Ma trận `b6r` | Đã hoàn tất: C6i giảm ảnh hưởng so với C6 cùng phiên nhưng chỉ QA-P4 1/2 lượt; C6w2i không đạt. Cần CPU riêng nếu muốn kiểm chứng ngưỡng 20% ([ket-qua 10.7](pha-2/ket-qua.md#107-đo-lại-với-sched_idle-ma-trận-b6r-tùy-chọn)) | [`20261214-124227-b6r`](../bench/results/20261214-124227-b6r/report.md); đã cập nhật `ket-qua.md` và ADR-0008 | Đã chạy |
| Ma trận `tune` | Mục "Tinh chỉnh runtime" của checklist B1 chưa đánh dấu (pool Hikari 20, virtual threads) | `MATRIX = "tune"`; nếu không làm thì ghi lý do vào checklist (phiên `b3` đã cho thấy pool không phải nút thắt) | 1,5 giờ |
| Ma trận `b4r` | Không cần theo điều kiện ban đầu vì lượt cuối đã có W7r trên 3 instance. W7r chưa chứng minh được ổn định lại; nếu cần kiểm tra tiếp thì đo lại trên `v2.8.1` trong điều kiện kiểm soát tải/Redis, không dùng ma trận cũ `v2.4.1` để kết luận cho bản cuối. | — | — |
| B5: giới hạn tốc độ băm | QA-R1 chưa đạt: bulkhead giới hạn số phép băm cùng lúc, không giới hạn được dưới một lõi CPU ([ket-qua 9.2](pha-2/ket-qua.md#92-w5-các-endpoint-khác-trong-lúc-bão-qa-r1)) | Thêm giới hạn số phép băm mỗi giây (token bucket trước `BoundedPasswordHasher`), đo lại bằng `b5`; ADR-0007 thêm mục | 2-3 ngày |
| B7: lưu delta | QA-ST1 không đạt vì khử trùng lặp chỉ gộp bản trùng hệt ([ADR-0009](adr/0009-luu-phien-ban-theo-noi-dung.md), "Hướng tiếp") | Lưu delta với một bản đầy đủ sau mỗi k phiên bản (k = 10: khoảng 20% dung lượng hiện nay). Đổi lại, đọc và khôi phục phải dựng JSON trong app, trái quy tắc "copy `data` trong CSDL": cần ADR mới và đo lại W3 | 1-2 tuần |

### Việc 8. Báo cáo cuối và slide (đã xong)

**Trạng thái:** báo cáo cuối và slide đã hoàn thành dựa trên phiên [`20261213-135759-final`](../bench/results/20261213-135759-final/report.md); kết quả không đạt và giới hạn phép đo được trình bày rõ. Báo cáo chi tiết ở [ket-qua mục 13](pha-2/ket-qua.md#13-lượt-đo-tổng-cuối-c0--c-final), slide PowerPoint ở [output/bao-cao-pha-2-kaggle-final.pptx](pha-2/output/bao-cao-pha-2-kaggle-final.pptx).

- Khung cho mỗi bài toán (kế hoạch mục 7): kịch bản chất lượng → số liệu trước → thay đổi → số liệu sau → **vì sao** (chỉ số phía server: CPU từng tiến trình, SQL mỗi request, hit ratio, GC) → đánh đổi và giới hạn.
- Kết quả âm và mục tiêu không đạt vẫn trình bày, kèm giải thích: QA-S1 (B4), QA-R1 (B5), QA-P4 (B6), QA-ST1 (B7). Đó cũng là kết luận kiến trúc.
- Nguồn: ket-qua.md (số liệu, biểu đồ trong `bench/results/<phiên>/charts/`), các ADR (lý do, phương án đã cân nhắc), kien-truc.md (sơ đồ), danh-gia-hien-trang.md (hiện trạng M0).
- Slide gợi ý: bài toán và phạm vi; phương pháp đo; hiện trạng C0; mỗi bài toán một hai slide; kết quả tổng C0 → C-final; bảng QA; giới hạn và hướng tiếp.

## 6. Checklist cho mỗi PR

- [ ] Nhánh từ `main` mới nhất, tên `pha2-<việc>`.
- [ ] `./mvnw verify` xanh ở máy; CI xanh trên PR và trên `main` sau khi merge.
- [ ] Không đổi tầng sai: `ArchitectureTest` xanh, không thêm import Spring, JPA hay thư viện mới vào `domain`.
- [ ] Đổi số câu SQL thì sửa `SqlPerRequestE2eTest` và giải thích trong PR.
- [ ] Thay đổi CSDL là migration mới (`V9`, `V10`, ...), không sửa migration cũ; `ddl-auto: validate` vẫn qua.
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
- **B8:**
  - Ném exception trong `StompAccessInterceptor`: Spring nuốt nó (vì `setPreserveReceiveOrder`), client không nhận được gì. Từ chối bằng `LiveSessions.reject`.
  - Phát sự kiện trong transaction, hoặc thêm một thay đổi có thể lấy mất quyền (vai trò link, công khai, xóa) mà không phát sự kiện kiểm lại phiên: phiên WebSocket giữ quyền cũ.
  - Trả một phần lịch sử ở `ops?since=` thay vì 410: client áp thiếu và lệch khỏi CSDL mà không biết.
  - Bỏ `worker_shutdown_timeout` ở một bản cấu hình Nginx: phiên WebSocket giữ worker cũ sống mãi và `rolling-restart.sh` chờ không bao giờ xong.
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
| Cộng tác theo thao tác, WebSocket, quyền của phiên đang mở | [ADR-0010](adr/0010-cong-tac-theo-thao-tac.md) |
| Luồng xử lý từng chức năng | [luong-nghiep-vu.md](luong-nghiep-vu.md) |
| Đặc tả API | [openapi.yaml](openapi.yaml) |
| Thêm cấu hình hay ma trận đo | [bench/README mục 6](../bench/README.md#6-thêm-một-cấu-hình-mới), [run_matrix.sh](../bench/kaggle/run_matrix.sh) |
