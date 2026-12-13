# ADR-0006: Mở rộng ngang và tính sẵn sàng: nhiều instance sau Nginx, tắt máy êm (B4)

- Trạng thái: Đã triển khai và đo; các sửa đổi được kiểm tra lại trong phiên cuối `20261213-135759-final`. W7 có 1–2 lỗi POST 5xx trong hai lượt (dưới 0,01%; hồi phục sau 1–4 giây), vẫn đạt QA-A1 `<1%`. W7r không có lỗi request nhưng cũng không ổn định lại trong cửa sổ đo. Xem [kết quả](../pha-2/ket-qua.md#13-lượt-đo-tổng-cuối-c0--c-final) mục 13.3.
- Mốc: B4 trong [kế hoạch pha 2](../ke-hoach-pha-2.md)
- Liên quan: [ADR-0003](0003-cache-hai-tang-etag.md) (cache hai tầng, pub/sub, sàn version), [ADR-0004](0004-cache-token-chia-se.md) (token chỉ trên Redis khi nhiều instance), [ADR-0005](0005-ra-soat-gia-co-sau-b3.md) (giới hạn body), [ADR-0001](0001-phuong-phap-do.md) (phương pháp đo)

## Bối cảnh

Trước B4 chỉ có một tiến trình app. Thêm bản để tăng năng lực thì không được. Tiến trình chết là ngừng dịch vụ. Triển khai bản mới phải dừng hệ thống, và request đang chạy lúc dừng bị cắt ngang.

Phần khó của việc chạy nhiều instance đã được giải quyết trước:

- App không giữ phiên: xác thực bằng JWT, mọi trạng thái nằm ở PostgreSQL.
- Cache sơ đồ ở mỗi instance (L1) được giữ đúng bằng Redis pub/sub, heartbeat và sàn version ([ADR-0003](0003-cache-hai-tang-etag.md) mục 8). Token chia sẻ chỉ cache trên Redis, nên thu hồi có hiệu lực ngay ở mọi instance ([ADR-0004](0004-cache-token-chia-se.md), kiểm bằng `TwoInstanceCacheE2eTest`).

Việc còn lại của B4 là hạ tầng và vòng đời: chia tải cho N instance; tắt một instance (khi triển khai) mà không rơi request; một instance chết đột ngột thì mất ít nhất có thể, và biết chính xác mất gì.

## Quyết định

Chiến thuật: dư thừa chủ động (active-active), cân bằng tải, theo dõi sức khỏe, tắt êm.

1. **Nginx làm load balancer** (`deploy/nginx/`, dùng chung cho docker-compose, bộ đo Kaggle và test):
   - `least_conn`: instance đang có ít request dở nhất nhận request mới. Instance chậm (vừa khởi động, JIT chưa ấm, đang dọn rác) tự nhận ít đi.
   - Kiểm tra sức khỏe thụ động (`max_fails=1 fail_timeout=5s`): một lần lỗi kết nối thì bỏ qua instance đó 5 giây, rồi thử lại bằng chính request thật. Nginx bản mã nguồn mở không có kiểm tra chủ động. Với khởi động lại có kế hoạch, việc này không quan trọng: Nginx được báo trước (mục 4).
   - Gửi lại sang instance khác khi lỗi (`proxy_next_upstream error timeout http_502 http_503`, tối đa 2 lần, trong 10 giây). Nginx không bao giờ gửi lại POST, PATCH đã tới app, vì app có thể đã xử lý. GET, PUT, DELETE thì gửi lại. PUT an toàn khi gửi lại nhờ optimistic locking: nếu lần đầu đã ghi xong, lần gửi lại nhận 409 và client đọc lại như với mọi lần 409, không ghi đè được gì.
   - Hai nhóm kết nối tới cùng các instance. GET, PUT, DELETE dùng nhóm giữ kết nối (keepalive 32, đóng kết nối rảnh sau 30 giây, sớm hơn 60 giây của Tomcat, nên không bao giờ gửi vào một kết nối app vừa đóng). POST, PATCH luôn mở kết nối mới: instance đang tắt từ chối ngay ở bước kết nối, lúc request chưa được gửi, nên Nginx chuyển nó sang instance khác an toàn.
   - `keepalive_min_timeout 2s` (từ Nginx 1.27.4): khi nạp lại cấu hình, worker cũ không đóng ngay kết nối keep-alive rảnh của client. Thiếu nó, một request client vừa gửi vào kết nối đó bị reset; nếu là POST thì client nhận lỗi.
   - Body request nằm trong bộ nhớ của Nginx (`client_body_buffer_size 4m`, bằng giới hạn của app; Nginx chỉ cấp đúng cỡ body). Với mặc định 16 KB, body lớn hơn bị ghi ra file tạm và tới app chậm thêm 40 ms (mục Kết quả đo).
   - Header `X-Forwarded-*` và `Host` giữ địa chỉ client đã dùng, để `Location` và `shareUrl` trỏ đúng ra ngoài (`server.forward-headers-strategy=framework`). Lỗi do chính Nginx sinh (502, 504, 413) theo khung JSON của API. Body tối đa 8 MB, lớn hơn giới hạn 4 MB của app, để app tự trả 413 theo khung của nó.
2. **App tắt êm và có probe:**
   - `server.shutdown=graceful`, `spring.lifecycle.timeout-per-shutdown-phase=${SHUTDOWN_TIMEOUT:20s}`.
   - Probe `liveness` và `readiness` trên cổng quản trị (`/actuator/health/liveness`, `/actuator/health/readiness`; cổng API vẫn không có Actuator). Readiness không gồm PostgreSQL và Redis. Đó là tài nguyên dùng chung: nếu readiness phụ thuộc chúng, Redis chết sẽ kéo mọi instance ra khỏi load balancer cùng lúc, trong khi app vẫn chạy tiếp được bằng CSDL (ADR-0003, ADR-0004).
   - Thứ tự khi nhận SIGTERM (các SmartLifecycle dừng theo phase, phase lớn dừng trước):
     1. Readiness chuyển sang `REFUSING_TRAFFIC`.
     2. `ShutdownConfig` đóng cổng nghe: kết nối mới bị từ chối ở bước kết nối, Nginx chuyển sang instance khác với mọi phương thức. Sau đó chờ 500 ms (`diagramio.http.shutdown-accept-grace`) để các kết nối đã nhận đọc xong request.
     3. Spring Boot tạm dừng connector và chờ các request đang chạy, tối đa `SHUTDOWN_TIMEOUT`.
     4. `RedisCacheMonitor` dừng sau web server (phase thấp hơn): request đang được làm nốt vẫn có L2 và pub/sub. Khi nó dừng, L1 thôi được tin (`subscriptionStopped`), vì không còn nhận được tin hủy từ instance khác.
   - Lý do của bước 2: Spring Boot tạm dừng connector trước rồi mới đóng cổng nghe. Kết nối đã nhận mà chưa kịp đọc request bị Tomcat đóng mà không xử lý; với POST, Nginx không được gửi lại, nên client nhận 502 (mục Kiểm chứng có số đo).
3. **Docker Compose** (`docker-compose.scale.yml`, ghi đè file gốc): `up --scale app=N`. App không có `container_name` và cổng ra máy; chỉ Nginx mở cổng. Nginx dùng DNS của Docker (`resolver 127.0.0.11 valid=5s` và tham số `resolve` của `server`, từ Nginx 1.27.3), nên thêm, bớt hay khởi động lại bản sao không cần nạp lại Nginx. Mỗi bản sao: cache `two-level`, `APP_POOL_SIZE` kết nối CSDL (tổng chia số bản sao), `mem_limit` 2 GB (heap 1,5 GB, 75% của nó; mỗi bản sao cần heap riêng đủ lớn, mục Kết quả đo), healthcheck readiness, `stop_grace_period` 30 giây (lâu hơn `SHUTDOWN_TIMEOUT`).
4. **Khởi động lại cuốn chiếu** (`deploy/rolling-restart.sh`). Với từng bản sao:
   1. Ghi danh sách instance có bản sao đó là `down`, `nginx -t`, nạp lại.
   2. Chờ tới khi không còn worker nào của cấu hình cũ. `nginx -s reload` trả về ngay, và worker cũ vẫn phục vụ nốt kết nối theo cấu hình cũ, tức là vẫn có thể gửi tới bản sao vừa bị đánh dấu.
   3. `docker restart -t 30` (SIGTERM, tắt êm như mục 2), chờ healthcheck báo sẵn sàng.
   4. Trả lại danh sách mặc định. Script lỗi giữa chừng thì `trap` vẫn trả lại.
   5. Chờ `SETTLE_SECONDS` (mặc định 60) rồi mới sang bản sao kế tiếp: JVM vừa khởi động còn biên dịch JIT dưới tải thật trong 1-2 phút, dùng 1-1,5 nhân (mục Kết quả đo).
5. **Bộ đo Kaggle** chạy N tiến trình `java -jar` trên cổng API + i, Nginx sinh cấu hình từ đúng `http.conf` và `server.conf` ở trên, cùng bố trí CPU. Tổng số kết nối CSDL (12) chia đều cho các instance (12 = 1×12 = 2×6 = 3×4). Heap: ma trận `b4` chia đều 2 GB, ma trận `b4r` thêm cấu hình mỗi instance 2 GB. W7 giết instance 1 bằng `kill -9` ở giây 60 của pha đo và bật lại ở giây 120. W7r khởi động lại cuốn chiếu cả 3 instance theo đúng trình tự của mục 4 ([ADR-0001](0001-phuong-phap-do.md), mục "Nhiều instance").

## Các phương án đã cân nhắc

| Vấn đề | Phương án | Chọn và lý do |
|---|---|---|
| Load balancer | Nginx; HAProxy; Spring Cloud Gateway; DNS round-robin | **Nginx**: kế hoạch đã chọn, cấu hình ngắn, có sẵn ở mọi môi trường (image chính thức, gói nginx.org cho Kaggle). HAProxy có kiểm tra chủ động nhưng thêm một công cụ, trong khi kiểm tra thụ động cộng đánh dấu `down` trước khi tắt đã đủ. Gateway viết bằng Java là thêm một JVM cần ấm. DNS round-robin không bỏ được instance chết |
| Chia tải | round-robin; `least_conn`; băm theo id sơ đồ | **`least_conn`**: tự tránh instance chậm. Băm theo id làm L1 trúng nhiều hơn và ít phải hủy, nhưng sơ đồ nóng dồn hết vào một instance (W2 chọn sơ đồ theo Zipf); để làm thí nghiệm tùy chọn |
| Phát hiện instance hỏng | Kiểm tra chủ động (Nginx Plus, HAProxy, module ngoài); thụ động | **Thụ động**: instance chết bị phát hiện ở lần kết nối lỗi đầu tiên, và request đó được gửi lại. Khởi động lại có kế hoạch thì không dựa vào phát hiện lỗi: Nginx được báo trước (`down`) |
| POST, PATCH khi instance tắt | Cho phép gửi lại (`non_idempotent`); kết nối riêng không keepalive; khóa idempotency | **Kết nối riêng**: gửi lại POST có thể tạo trùng (hai phiên bản, hai link). Khóa idempotency đúng nhất nhưng đổi API và cần bảng lưu khóa, ngoài phạm vi. Kết nối mới cho mỗi POST, PATCH tốn một lần bắt tay TCP trên localhost, đổi lại instance đang tắt luôn từ chối ở bước kết nối |
| Thứ tự tắt | Mặc định của Spring Boot; đóng cổng nghe trước rồi tắt êm; thêm đánh dấu `down` ở Nginx | **Cả hai lớp**: đóng cổng nghe trước giảm lỗi khi bị tắt mà không báo trước (`docker stop`, hệ điều hành tắt); đánh dấu `down` trước khi tắt bỏ hẳn lỗi khi triển khai có kế hoạch (số đo ở Kiểm chứng) |
| Body request lớn ở Nginx | Mặc định (16 KB trong bộ nhớ, phần lớn hơn ra file tạm); `proxy_request_buffering off`; `client_body_buffer_size` bằng giới hạn của app | **Bộ đệm 4 MB**: body nằm trọn trong bộ nhớ nên header và body đi chung một lần ghi, không còn chờ delayed ACK. Tắt buffering thì Nginx bật `TCP_NODELAY` cho kết nối tới app, nhưng client chậm giữ luồng Tomcat suốt lúc gửi body, và PUT đã bắt đầu gửi body không còn được chuyển sang instance khác. Đổi lại, một upload đang chạy chiếm tới 4 MB RAM của Nginx thay vì đĩa |
| Nhịp khởi động lại cuốn chiếu | Ngay sau readiness; chờ cố định; chờ tới khi CPU của instance vừa khởi động lắng xuống | **Chờ cố định (60 giây, chỉnh được)**: đơn giản, giống `minReadySeconds` của Kubernetes. Chờ theo CPU phải đọc số liệu từng instance và đặt ngưỡng; chưa cần khi một khoảng chờ cố định đã đủ |
| Bộ nhớ mỗi instance | Chia một ngân sách heap cho N instance; mỗi instance heap riêng đủ dùng | **Heap riêng**: cache trong JVM, luồng, bộ đệm là chi phí cố định của mỗi JVM; chia nhỏ heap làm G1 hụt chỗ (mục Kết quả đo). Khi mỗi instance có máy riêng, nó cũng có RAM riêng |
| Readiness | Gồm PostgreSQL, Redis; chỉ trạng thái của chính instance | **Chỉ instance**: lỗi của tài nguyên dùng chung không được kéo cả cụm ra khỏi load balancer |
| Cập nhật sang image mới | `docker compose up` (tạo lại mọi bản sao cùng lúc); blue-green bằng hai service; Swarm, Kubernetes | **Ngoài phạm vi, ghi là hạn chế**: Compose không có cập nhật cuốn chiếu. Script chỉ khởi động lại container đang chạy (đủ để chứng minh tắt êm và đổi instance không rơi request). Triển khai thật dùng bộ điều phối có rolling update và readiness probe, cùng các probe đã có |

## Hệ quả

- **Sẵn sàng.** Khởi động lại có kế hoạch không rơi request nào. Instance chết đột ngột thì chỉ mất các POST, PATCH đang chạy trên đúng instance đó (client nhận 502, không biết thao tác đã xong chưa), cộng các lần 409 của PUT đã ghi xong rồi được gửi lại. GET không lỗi: Nginx gửi lại sang instance khác.
- **Chi phí** (phiên `b4`, mục Kết quả đo). Nginx tốn 0,10 nhân ở 400 req/s; thời gian xử lý trong app không đổi ở mọi endpoint, trừ PUT phải chờ body (chỗ phải sửa thứ nhất). Mỗi JVM thêm vào tốn CPU cố định (JIT, GC, luồng), và mỗi instance có L1 riêng, trúng ít hơn (86% ở 1 instance, 70% ở 3). Trên một máy 4 vCPU, thêm instance không thêm CPU, nên sức chứa giảm: 800 req/s ở một app, 600-700 ở 3 instance.
- **Rủi ro còn lại**, ghi rõ để không bị hiểu nhầm là đã giải quyết:
  - *Cửa sổ giữa commit và cập nhật cache.* App ghi CSDL rồi mới ghi trạng thái mới lên Redis và báo các instance khác (sau commit, ADR-0003). Instance chết đúng giữa hai bước thì Redis và L1 của instance khác giữ bản cũ. Bản cũ đó bị sửa ở lần ghi kế tiếp vào sơ đồ: UPDATE có điều kiện không khớp, app đọc version thật từ CSDL và dựng sàn cho cả cụm (ADR-0003 mục 8). Nếu không có lần ghi nào, bản cũ sống tới hết thời gian sống (L1 10 phút, Redis 30 phút). Dữ liệu trong CSDL không bao giờ sai. Muốn đóng hẳn cửa sổ thì phải đặt dấu "đang đổi" trước khi ghi như B3, tốn thêm một lượt Redis cho mọi lần ghi sơ đồ; chưa làm.
  - *Kết nối nằm trong hàng đợi của nhân hệ điều hành.* Kết nối đã bắt tay xong nhưng app chưa nhận bị reset khi cổng nghe đóng. Với POST, client nhận 502. Chỉ xảy ra khi instance bị tắt mà Nginx không được báo trước.
  - *Instance vừa khởi động tốn CPU và chậm.* Khởi động dưới tải mất 31-35 giây (W7), và trong 1-2 phút sau đó JVM dùng 1-1,5 nhân để biên dịch JIT, lấy CPU của các instance đang phục vụ. Khi nó nhận lại traffic, p99 vọt lên 392-521 ms trong 1-2 giây (phiên `b4`, 400 req/s). Nginx bản mã nguồn mở không có `slow_start`. Một bước làm ấm trước readiness chỉ chuyển chỗ tốn CPU chứ không bỏ được nó, và W7 vẫn không tránh được: sau `kill -9`, Nginx gửi request ngay khi cổng mở, không chờ readiness. Cách thật sự là còn dư CPU: mỗi instance chạy trên máy riêng, hoặc khởi động lại lúc tải thấp. Chưa làm gì thêm ngoài khoảng chờ giữa hai lần khởi động lại.
  - *Nginx là điểm hỏng duy nhất* trong cấu hình này. Triển khai thật cần hai Nginx với địa chỉ IP chuyển được (keepalived), hoặc load balancer của nhà cung cấp đám mây.
  - *Cập nhật sang image mới* bằng Compose làm gián đoạn ngắn (xem bảng trên).
- Quy tắc cho người sửa code ở [AGENTS.md](../../AGENTS.md): mọi thay đổi cấu hình Nginx sửa ở `deploy/nginx/` (cả ba nơi dùng chung), giữ thứ tự tắt, không đưa tài nguyên dùng chung vào readiness.

## Kết quả đo (phiên `b4`)

Phiên [`20261128-050730-b4`](../../bench/results/20261128-050730-b4/report.md), Kaggle CPU (Xeon 2,20 GHz, 3 CPU cho hệ thống được đo), Nginx 1.30.8, mỗi phép đo 2 lần; chi tiết ở [kết quả](../pha-2/ket-qua.md) mục 8.

| Cấu hình | Sức chứa W2 (req/s, 2 lần lặp) | p95 / p99 ở 400 req/s (ms) | CPU app / Nginx (nhân) | GC (ms/giây) | Trúng L1 | Heap dùng tối đa / heap |
|---|---|---|---|---|---|---|
| C3: một app, heap 2 GB | 800, 800 | 11,9 / 41,2 | 0,58 / – | 2,3 | 86% | 1,7 / 2 GB |
| C4x1: 1 instance sau Nginx | 800, 700 | 15,7 / 53,9 | 0,58 / 0,10 | 2,6 | 85% | 1,8 / 2 GB |
| C4x2: 2 instance, 1 GB mỗi instance | 700, 300 | 15,9 / 53,6 | 0,80 / 0,10 | 5,7 | 77% | 1,0 / 1 GB |
| C4x3: 3 instance, 682 MB mỗi instance | 600, 700 | 22,4 / 79,5 | 0,98 / 0,11 | 12,9 | 70% | 0,68 / 0,68 GB |

| Sự cố (C4x3, 400 req/s) | Request lỗi | Gửi lại | Ổn định lại | Khởi động dưới tải (s) | p99 lớn nhất |
|---|---|---|---|---|---|
| W7: `kill -9` rồi bật lại (2 lần) | 1 POST mỗi lần (0,002%) | 30, 33 | sau 1 giây | 35, 31 | 817 ms, 392 ms |
| W7r: khởi động lại cuốn chiếu, chờ 5 giây (2 lần) | 0; 18 request hết 60 giây chờ ở lần 1 | 0 | chưa trong pha đo | 31-69-125; 37-60-87 | 12,6 s; 1,4 s |

- **QA-A1 đạt.** Một instance chết đột ngột chỉ làm mất đúng request POST đang chạy trên nó. Nginx chuyển 30-33 request sang instance khác, và 1 giây sau hệ thống phục vụ bình thường (10 giây liền không có giây xấu). Lần khởi động lại instance đó gây thêm vài giây trễ (CPU, JVM nguội), không có lỗi.
- **QA-S1 không đạt trên một máy, đúng như kế hoạch đã dự báo.** Sức chứa giảm 12-25% từ 1 xuống 3 instance. Lý do: mọi instance chia nhau 3 CPU, mỗi JVM tốn thêm CPU cố định, và heap chia nhỏ làm GC quá tải. Đây là giới hạn của máy, không phải của kiến trúc: ở 400 req/s, PostgreSQL chỉ dùng 0,37-0,42 nhân, Redis 0,04-0,05, nên trên các máy riêng, tầng dùng chung còn chịu được nhiều lần tải hiện tại.
- **Ba chỗ phải sửa, rút ra từ số liệu:**
  1. *PUT qua Nginx chậm thêm 40 ms.* PUT qua Nginx chia hai nhóm rõ rệt: phần lớn dưới 10 ms, 17-20% rơi vào 40-59 ms. Đúng nhóm có body trên 16 KB. Nginx ghi một cảnh báo "a client request body is buffered to a temporary file" cho mỗi request như vậy, 1.926 lần trong một lần chạy C4x1. Body từ file tạm tới app bằng một lần ghi riêng sau header. Socket tới upstream không có `TCP_NODELAY` (Nginx chỉ bật cho body không đệm), nên lần ghi đó chờ app ACK phần đầu, mà app hoãn ACK 40 ms vì còn chờ body. Vì thế p99 của mọi cấu hình sau Nginx không xuống dưới 50 ms, kể cả ở 100 req/s, trong khi app nghe thẳng có p99 11 ms. Phía app, PUT trung bình 16,1 ms qua Nginx so với 9,1 ms khi nghe thẳng (app đứng chờ body), mọi endpoint khác bằng nhau. Sửa: `client_body_buffer_size 4m`. Thử A/B trong container Ubuntu 24.04 (Nginx 1.30.8, 150 req/s, cùng dữ liệu, chạy nối tiếp; số trên máy dev chỉ để kiểm chứng):

     | Nginx | Cảnh báo file tạm | PUT từ 40 ms trở lên | p95 của PUT | p99 chung |
     |---|---|---|---|---|
     | Bộ đệm 16 KB (mặc định) | 220 | 19,2% | 87,8 ms | 69,5 ms |
     | Bộ đệm 4 MB | 0 | 2,1% (sơ đồ 0,5-1,5 MB) | 11,0 ms | 12,4 ms |
     | Không có Nginx (cùng lượt thử) | – | – | 24,2 ms | 20,8 ms |

  2. *Khởi động lại cuốn chiếu dồn ứ.* JVM vừa khởi động dùng 1-1,5 nhân trong 1-2 phút (lúc ổn định khoảng 0,35 nhân mỗi instance). Bộ đo chỉ chờ 5 giây trước instance kế tiếp, nên các lần làm ấm chồng lên nhau: 3 CPU bận 100% suốt 210 giây, instance thứ ba chỉ được 0,15-0,35 nhân và mất 125 giây mới khởi động xong, p99 lên 12,6 giây. Sửa: chờ `SETTLE_SECONDS` (script) / `ROLL_SETTLE` (bộ đo), mặc định 60 giây.
  3. *Heap chia nhỏ không đủ.* Ở 682 MB mỗi instance, heap dùng tới 675-679 MB. G1 thất bại khi chép đối tượng (3-19 lần mỗi instance trong một lần chạy 400 req/s), có Full GC, pause tới 354 ms, và trong mỗi lần chạy 180 giây có 3-6 giây p99 vượt 100 ms (1 instance, 2 instance: không giây nào). Ở 1 GB (C4x2), lần đo sức chứa thứ hai hỏng ngay bậc 400 req/s: pause 0,2-0,65 giây làm lệnh Redis hết thời gian chờ, và Nginx không kết nối được tới instance trong 1 giây nên tạm bỏ nó. Cache trong JVM chiếm tới 35% một heap nhỏ (25% cho sơ đồ, 10% cho phiên bản), còn sơ đồ 0,5-1,5 MB là đối tượng "humongous" của G1. Sửa: mỗi bản sao 2 GB RAM (heap 1,5 GB) trong `docker-compose.scale.yml`, và bộ đo có thêm cấu hình mỗi instance 2 GB.
- **Kiểm lại:** ma trận `b4r` dựng sẵn nhưng không chạy riêng. Chỗ sửa body Nginx được kiểm lại ở phiên `b5`: không có body ra file tạm; p99 PUT qua Nginx từ 54 xuống 35-44 ms. W7r ở phiên cuối `20261213-135759-final` dùng 3 instance, heap 2 GiB riêng mỗi instance và settle 60 giây. Không có lỗi/5xx/409 nhưng không ổn định lại trong cửa sổ đo; k6 chạm 0,81/0,89 CPU và Redis ghi nhận lỗi trong pha đo, nên kết quả không chứng minh được SLO restart.

## Kiểm chứng

- `GracefulShutdownE2eTest`: giữ khóa dòng (`SELECT ... FOR UPDATE`) để một PUT đang chạy dở, rồi đóng app. Test theo trạng thái thật của connector (`isPaused` của Tomcat), không đoán theo thời gian:
  - Giai đoạn 1: readiness là `REFUSING_TRAFFIC`, liveness vẫn `CORRECT`, cổng API không nhận kết nối mới, nhưng connector chưa tạm dừng, và request trên kết nối đã nhận vẫn trả 200.
  - Giai đoạn 2: connector tạm dừng; request mới trên kết nối cũ không được xử lý (version trong CSDL không đổi); bộ theo dõi Redis còn chạy và L1 còn được tin.
  - Nhả khóa thì PUT dở trả 200 version 2, và Redis có version 2. Sau đó bộ theo dõi mới dừng và L1 thôi được tin.

  Đã thử gây lỗi hai chỗ, lần nào test cũng đỏ: đặt `RedisCacheMonitor` về phase mặc định; cho `ShutdownConfig` dừng sau web server.
- `NginxFailoverE2eTest`: Nginx thật (image `nginx:1.28-alpine`, đúng các file của `deploy/nginx/`) trước hai instance thật.
  1. `Location`, `shareUrl` mang địa chỉ client đã dùng, không phải cổng của instance.
  2. PUT có body 1 MB đi qua Nginx mà không bị ghi ra file tạm (không có cảnh báo "buffered to a temporary file" cho request đó). Bỏ `client_body_buffer_size` thì test đỏ.
  3. Body quá lớn nhận 413 dạng JSON từ app hoặc từ Nginx.
  4. Đánh dấu `down` một instance, chờ worker cũ thoát, rồi tắt nó giữa lúc 4 luồng liên tục GET, PUT, POST: không request nào lỗi.
  5. Không còn instance nào: Nginx trả 502 dạng JSON của API.

  Ổn định 8/8 lần chạy cả lớp.
- Thứ tự tắt, đo bằng cùng test (4 client, 10 lần tắt một trong hai instance mà không đánh dấu `down` trước):

  | Cách tắt | POST nhận 502 | GET, PUT lỗi |
  |---|---|---|
  | Mặc định của Spring Boot | 7 | 0 |
  | Có `ShutdownConfig` | 3 | 0 |
  | Có `ShutdownConfig`, đánh dấu `down` trước khi tắt | 0 (18 lần tắt) | 0 |

- `ManagementEndpointsE2eTest`: probe trả `UP` trên cổng quản trị; trên cổng API chúng không tồn tại (401 cho khách như mọi đường dẫn không công khai, 404 khi đã đăng nhập).
- Compose 3 bản sao ở máy dev, dưới tải hỗn hợp: `rolling-restart.sh` trọn một lượt, 0 request lỗi trong 15.309.
- CI: `nginx -t` với đúng các file và đường dẫn của `docker-compose.scale.yml`, `docker compose config` cho file override, `shellcheck` cho `deploy/`.
- Bộ đo nhiều instance chạy thử trọn vẹn bằng ma trận `quick` trong container Ubuntu 24.04 trắng (cài từ đầu, Nginx 1.30.8 của nginx.org, 2 instance, 50 req/s). Số đo trên máy dev chỉ để kiểm tra bộ đo, không dùng để kết luận. W7: 0 lỗi trên 2.978 request; Nginx chuyển 22 request sang instance còn sống. W7r: 0 lỗi, 0 request phải gửi lại trên 4.455 request. Sau ba sửa đổi, chạy lại `quick` (heap cố định 768 MB mỗi instance, W7r chờ 10 giây): không cảnh báo file tạm nào; W7 0 lỗi, ổn định lại ngay; W7r 0 lỗi, ổn định lại sau 3 giây, mỗi instance khởi động 16-17 giây.
- Số đo Kaggle: phiên `b4`, kiểm Nginx ở `b5`, kiểm restart/heap trong phiên cuối; [tổng hợp và giới hạn](../pha-2/ket-qua.md#133-b4-khởi-động-cuốn-chiếu-và-heap-riêng).
