# ADR-0007: Bảo vệ phần đăng nhập: giới hạn tần suất, bulkhead cho BCrypt, phát hiện refresh token bị dùng lại (B5)

- Trạng thái: Đã triển khai và đo (phiên `b5`, [kết quả](../pha-2/ket-qua.md) mục 9). Hết sụp đổ khi có bão đăng nhập; mức "p95 các endpoint khác tăng không quá 20%" của QA-R1 chưa đạt trên máy 3 CPU (mục Kết quả đo)
- Mốc: B5 trong [kế hoạch pha 2](../ke-hoach-pha-2.md)
- Liên quan: [ADR-0003](0003-cache-hai-tang-etag.md) (Redis, bộ theo dõi Redis, script Lua), [ADR-0005](0005-ra-soat-gia-co-sau-b3.md) (filter đứng trước Spring Security), [ADR-0006](0006-mo-rong-ngang-san-sang.md) (Nginx, nhiều instance), [ADR-0001](0001-phuong-phap-do.md) (phương pháp đo)

## Bối cảnh

- **BCrypt cố ý tốn CPU**: một lần kiểm tra mật khẩu (cost 10) mất khoảng 67 ms CPU trên máy dev. Đăng nhập, đăng ký, đổi mật khẩu đều tốn một lần. Pha 1 đã thấy p95 của đăng nhập tăng từ 320 lên 660 ms khi tải tăng. Một đợt đăng nhập dồn dập, do kẻ gian dò mật khẩu hay do người dùng thật cùng đăng nhập lại sau một sự cố, chiếm hết CPU và mọi endpoint khác chậm theo.
- **Không có giới hạn số lần thử**: một botnet dò mật khẩu bao lâu cũng được.
- **Refresh token bị đánh cắp vẫn dùng được** nếu kẻ gian dùng trước chủ: rotation (pha 1) chỉ làm token cũ hết hiệu lực, không phát hiện ai đó đang cầm một bản sao.
- **Địa chỉ client giả được**: `server.forward-headers-strategy=framework` tin `X-Forwarded-For` của bất kỳ ai. Trước B5 không có gì dựa vào địa chỉ client; giới hạn theo địa chỉ thì có.

## Quyết định

### 1. Giới hạn tần suất bằng token bucket

Cổng `RateLimiter` trong domain (`RateLimit`: tên, sức chứa, chu kỳ nạp đầy): bucket chứa tối đa `capacity` token, nạp lại đều, đầy sau `period`; mỗi lần được phép lấy một token, hết token thì phải chờ token kế tiếp (thời gian chờ trả về cùng kết quả). Hai cài đặt trong `infrastructure/ratelimit`:

- `LocalRateLimiter` (Caffeine): chế độ một instance. Giữ tối đa `max-local-buckets` bucket (mặc định 100.000) để kẻ dò bằng rất nhiều địa chỉ hay email không làm tràn bộ nhớ; bucket không ai đụng tới trong một chu kỳ nạp đầy dài nhất thì bị bỏ (lúc đó nó đã đầy, bỏ đi cũng như còn).
- `RedisRateLimiter`: khi chế độ cache có Redis (`redis`, `two-level`), mọi instance dùng chung bucket. Mỗi thao tác là một script Lua (nguyên tử), thời gian lấy bằng `TIME` của Redis nên đồng hồ lệch giữa các instance không ảnh hưởng. Khóa `diagramio:rate:<giới hạn>:<khóa>` là hash {`tokens`, `at`}, hết hạn sau một chu kỳ nạp đầy. Redis không dùng được (bộ theo dõi của ADR-0003 báo, hoặc lệnh lỗi) thì tính tạm trong JVM: giới hạn vẫn có, chỉ lỏng hơn N lần với N instance cho tới khi Redis trở lại. **Không bao giờ cho qua tự do chỉ vì không kiểm tra được.**

Số liệu: `diagramio_rate_limit_total{limit, result="allowed"|"rejected"}`.

| Giới hạn | Khóa | Mặc định | Kiểm tra ở đâu |
|---|---|---|---|
| `ip-credentials` | địa chỉ client | 20 lần mỗi phút, đăng nhập và đăng ký **chung một bucket** (cả hai đều tốn một phép băm) | `RateLimitFilter` trong chuỗi Spring Security, trước filter JWT: chặn trước khi đọc body, trước mọi phép băm và truy vấn |
| `ip-refresh` | địa chỉ client | 60 lần mỗi phút | `RateLimitFilter` |
| `login-email` | SHA-256 của email đã chuẩn hóa | 5 lần **sai**, nạp lại đầy sau 15 phút (sau 5 lần sai: một lần mỗi 3 phút) | `AuthService.login` |

Vượt giới hạn: **429** kèm `Retry-After` (số giây, làm tròn lên, ít nhất 1) và khung JSON lỗi chung. Mọi giá trị là cấu hình `diagramio.rate-limit.*`; `enabled=false` tắt hẳn (bộ đo dùng để có cấu hình "trước B5").

Giới hạn theo email chạy như sau: mỗi lần thử **lấy token trước khi kiểm tra mật khẩu**, nên hết token thì bị từ chối mà không tốn phép băm nào, kể cả khi nhiều request của cùng một email chạy song song. Đăng nhập đúng đưa bucket về đầy (chỉ các lần sai liên tiếp bị đếm). Lần thử mà mật khẩu chưa kịp được kiểm tra (bulkhead đầy, CSDL lỗi) được trả lại token. Email chưa đăng ký cũng bị đếm như mọi email khác, để 429 không cho biết email nào đã đăng ký; khóa của bucket là bản băm của email, không có email nào nằm trên Redis.

### 2. Địa chỉ client chỉ lấy từ proxy tin cậy

`TrustedProxyHeaderFilter` thay cho `server.forward-headers-strategy=framework` (nay là `none`): chỉ áp dụng `Forwarded`, `X-Forwarded-*` khi địa chỉ của kết nối TCP nằm trong `diagramio.http.trusted-proxies` (mặc định `127.0.0.0/8, ::1`; `docker-compose.scale.yml` thêm các dải địa chỉ riêng của mạng Docker), và **xóa hẳn** các header đó với mọi request khác. Đặt rõ `none` để Spring Boot cũng không tự bật `RemoteIpValve` khi nhận ra nền tảng cloud.

Nginx (`deploy/nginx/server.conf`) **ghi đè** `X-Forwarded-For` bằng địa chỉ nó thấy (`$remote_addr`) thay vì nối thêm (`$proxy_add_x_forwarded_for`), và bỏ `Forwarded`, `X-Forwarded-Port`, `-Prefix`, `-Ssl`. Lý do: Spring lấy giá trị **đầu tiên** của `X-Forwarded-For` và ưu tiên `Forwarded`; nối thêm hay chuyển tiếp là để client tự chọn địa chỉ của mình sau mỗi request. `NginxFailoverE2eTest.clientsCannotPickTheirAddressThroughNginx` đỏ với cấu hình cũ (401 thay vì 429: mỗi request một "địa chỉ" mới, không bao giờ bị chặn).

Chỉ bộ đo: `diagramio.rate-limit.client-ip-header` lấy địa chỉ client từ một header (giả lập nhiều client từ một máy tạo tải). Để trống ở mọi môi trường thật; app ghi cảnh báo khi nó được đặt.

### 3. Bulkhead cho BCrypt

`BoundedPasswordHasher` bọc `BCryptPasswordHasher` (mọi phép băm: đăng nhập, đăng ký, đổi mật khẩu) bằng một `Semaphore` công bằng: tối đa N phép băm cùng lúc mỗi instance, request vượt trần chờ tối đa `max-wait` (mặc định 1 giây, đến trước được trước), quá thì **503** kèm `Retry-After: 1`. CPU dành cho BCrypt có trần, phần còn lại để cho các endpoint khác.

N mặc định là một nửa số CPU JVM thấy, ít nhất 1 (`diagramio.auth.hashing.max-concurrent=0`); kế hoạch ghi "số vCPU − 1". Trên máy 3-4 CPU dùng chung với PostgreSQL, CPU − 1 chỉ chừa một nhân cho mọi thứ khác; W5 đo cả hai (N = 1 và N = 2 trên 3 CPU của hệ thống được đo). `bulkhead=false` bỏ trần nhưng vẫn đo số phép băm chạy cùng lúc, để so với lúc bật. Số liệu: `diagramio_password_hashing_active`, `_rejected_total`, `_wait_seconds`.

### 4. Họ refresh token, phát hiện token bị dùng lại

Migration V5 thêm cột `family_id` (token có từ trước: mỗi token là một họ riêng) và index một phần trên các token còn dùng được. Mỗi lần đăng nhập mở một họ mới; refresh tạo token mới cùng họ. Theo OAuth 2.0 Security BCP:

- Gửi lại một token **đã thu hồi** (đã dùng để refresh, hoặc đã đăng xuất) nghĩa là có hai bên cùng cầm nó, server không biết bên nào là chủ: thu hồi **mọi token còn dùng được của họ**, kể cả token mới nhất trong tay người dùng thật, rồi trả 401. Người dùng phải đăng nhập lại; kẻ gian mất token đã đánh cắp. Ghi log cảnh báo (domain dùng `System.Logger` của JDK, Spring Boot chuyển sang Logback).
- Hai request đồng thời cùng một token: câu `UPDATE ... WHERE NOT revoked` chỉ để một request thắng; request thua thu hồi cả họ (gồm token request kia vừa nhận). Việc thu hồi họ nằm trong transaction của refresh và **được commit** trước khi trả 401.
- Đăng xuất thu hồi cả họ của token gửi lên (phiên đăng nhập đó trên thiết bị đó); các phiên khác không bị ảnh hưởng.

## Các phương án đã cân nhắc

| Vấn đề | Phương án | Chọn và lý do |
|---|---|---|
| Thư viện token bucket | Bucket4j cùng bucket4j-redis (kế hoạch); RateLimiter của Resilience4j; tự viết | **Tự viết** (hai lớp, khoảng 150 dòng): backend Redis của Bucket4j mở kết nối và cách tuần tự hóa riêng, nằm ngoài bộ theo dõi Redis của ADR-0003, trong khi quy tắc của dự án là Redis lỗi thì mọi thành phần cùng chuyển sang đường dự phòng theo một công tắc. RateLimiter của Resilience4j chỉ trong một JVM, không theo khóa. Script Lua riêng cùng kiểu với ghi có so version (B2) và dấu "đang đổi" của token chia sẻ (B3), kiểm bằng Redis thật (Testcontainers) như chúng |
| Thuật toán | Cửa sổ cố định; nhật ký trượt; token bucket; GCRA | **Token bucket nạp liên tục**: cho một đợt dồn bằng sức chứa rồi giữ tốc độ đều. Cửa sổ cố định cho gấp đôi ở ranh giới hai cửa sổ; nhật ký trượt giữ từng request (tốn bộ nhớ theo số request). GCRA tương đương token bucket nhưng khó giải thích hơn |
| Đếm lần sai theo email | Tăng bộ đếm sau khi sai; lấy token trước khi kiểm tra | **Lấy trước**: tăng sau thì 100 request song song cùng email đều thấy "mới 4 lần sai" và đều được kiểm tra. Lấy trước, trả lại khi chưa kiểm tra được, đặt lại khi đúng |
| Phạm vi khóa | Theo địa chỉ; theo cặp (email, địa chỉ); theo email | **Theo email** (cộng giới hạn theo địa chỉ): kẻ dò đổi địa chỉ sau mỗi lần thử (kiểu `spray` của W5) thì giới hạn theo địa chỉ hay theo cặp đều vô dụng. Cái giá: kẻ gian giữ được tài khoản của nạn nhân ở trạng thái bị chặn (mục Hệ quả) |
| Kích thước bulkhead | CPU − 1 (kế hoạch); CPU / 2; số cố định | **CPU / 2, đổi được bằng cấu hình**; W5 đo N = 1 và N = 2 |
| Bulkhead mỗi instance hay toàn cụm | Semaphore trong JVM; semaphore phân tán trên Redis | **Trong JVM**: thứ cần bảo vệ là CPU của chính instance đó, đúng khi mỗi instance có máy riêng. Semaphore phân tán thêm một lượt Redis cùng thuê và trả quyền cho mỗi phép băm mà không bảo vệ gì thêm. Nhiều instance trên cùng một máy thì trần nhân lên (mục Hệ quả) |
| Header chuyển tiếp | `forward-headers-strategy=native` (`RemoteIpValve` của Tomcat, danh sách proxy bằng regex); filter riêng | **Filter riêng**: danh sách proxy bằng CIDR như mọi cấu hình mạng khác, chạy giống nhau trong MockMvc lẫn mọi servlet container, xóa hẳn header của client không tin cậy. `RemoteIpValve` cũng làm được, đổi lại cấu hình bằng regex và chỉ kiểm được khi có Tomcat thật |
| Dùng lại refresh token | Chỉ từ chối token cũ (pha 1); thu hồi cả họ; cho token liền trước một khoảng ân hạn vài giây | **Thu hồi cả họ, không ân hạn**: đúng khuyến nghị, đơn giản. Client gửi lại refresh vì mạng chập chờn, hoặc hai tab cùng refresh, sẽ bị đăng xuất: client nên chỉ refresh một lần tại một thời điểm (ghi trong OpenAPI) |

## Hệ quả

- Mã trạng thái mới: 429 (đăng nhập, đăng ký, refresh token), 503 (đăng nhập, đăng ký, đổi mật khẩu), đều kèm `Retry-After`; `docs/openapi.yaml` đã cập nhật.
- **Hành vi đổi có chủ đích**: gửi lại một refresh token đã đổi giờ kết thúc cả phiên đăng nhập (trước đây token mới vẫn dùng được); đăng xuất thu hồi mọi refresh token của phiên. Access token đã cấp vẫn dùng được tới khi hết hạn (15 phút): JWT không trạng thái, thu hồi tức thì cần danh sách đen, ngoài phạm vi.
- **Khóa tạm tài khoản của người khác** (cái giá của giới hạn theo email): kẻ gian cứ 3 phút thử sai một lần là giữ được một email ở trạng thái bị chặn, chủ tài khoản đăng nhập đúng cũng nhận 429. Giới hạn: tạm thời (đầy lại sau 15 phút không bị dò), phiên đã đăng nhập vẫn chạy (access token, refresh token không bị đụng tới). Hướng sau này: CAPTCHA hoặc xác thực hai lớp thay cho chặn cứng, hoặc miễn chặn cho thiết bị đã từng đăng nhập thành công (OWASP).
- **Lộ email đã đăng ký qua thời gian phản hồi**: email chưa đăng ký không tốn phép băm nên 401 nhanh hơn. Không sửa: đăng ký vốn đã trả 409 cho email đã có; cả hai endpoint dùng chung giới hạn 20 lần mỗi phút mỗi địa chỉ, dò hàng loạt rất chậm.
- **Giới hạn theo địa chỉ cần địa chỉ đúng**: đứng sau proxy khác Nginx của repo thì phải khai `trusted-proxies` và proxy đó phải ghi đè `X-Forwarded-For`. Sai cấu hình thì hoặc mọi client chung địa chỉ của proxy (chung một bucket, người dùng thật bị chặn), hoặc client tự chọn địa chỉ.
- **Bulkhead là của một instance**: ba instance trên cùng một máy (C4x3 trên Kaggle) cho tới 3N phép băm cùng lúc trên cùng CPU. Vì vậy W5 chạy một instance sau Nginx.
- Mỗi lần đăng nhập thêm hai hoặc ba lượt Redis (giới hạn theo địa chỉ, theo email, xóa bucket khi đúng), không đáng kể so với một phép băm. Số câu SQL mỗi request không đổi (`SqlPerRequestE2eTest`); chỉ đường dùng lại token thêm một câu `UPDATE` thu hồi họ.
- Bộ đo: `bench/kaggle/app-bench.yml` (header địa chỉ giả lập, giới hạn theo địa chỉ đặt cao cho mọi kịch bản trừ W5), kịch bản W5 (`bench/k6/lib/storm.js`), ma trận `b5`.

## Kiểm chứng

- Đơn vị: `LocalRateLimiterTest` (sức chứa, thời gian chờ, nạp liên tục, trả lại không vượt sức chứa, 16 luồng không lấy quá sức chứa), `MeteredRateLimiterTest`, `BoundedPasswordHasherTest` (trần, chờ rồi 503, nhả quyền khi lỗi, bị ngắt khi chờ), `RateLimitFilterTest` (chung bucket đăng nhập/đăng ký, chỉ POST tới đúng đường dẫn, header của bộ đo chỉ khi được cấu hình), `TrustedProxyHeaderFilterTest`, `GlobalExceptionHandlerTest` (429, làm tròn `Retry-After`), `AuthServiceTest` (lần sai thứ 6 bị chặn trước khi băm, mật khẩu đúng cũng chờ, đăng nhập đúng xóa số lần sai, email chưa đăng ký bị đếm như nhau, trả lại token khi bulkhead đầy hay CSDL lỗi, dùng lại token và thua cuộc đua đều thu hồi họ và commit).
- Redis thật (Testcontainers): `RedisRateLimiterTest` (script Lua, TTL, hai instance chung bucket, 8 luồng không lấy quá sức chứa, Redis bị báo chết hoặc treo thì tính trong JVM).
- PostgreSQL thật: `RepositoryAdaptersTest` (thu hồi họ chỉ đụng token còn dùng được của đúng họ), `RefreshTokenFamilyMigrationTest` (V5 trên CSDL đã có token).
- HTTP: `RateLimitE2eTest` (429 theo địa chỉ kèm `Retry-After` và khung JSON, client khác và endpoint khác không bị ảnh hưởng, lần sai thứ 6 theo email từ địa chỉ nào cũng bị chặn, email chưa đăng ký như nhau), `AuthE2eTest` (dùng lại token đã đổi kết thúc phiên, phiên khác không bị ảnh hưởng), `NginxFailoverE2eTest.clientsCannotPickTheirAddressThroughNginx` (Nginx thật, hai instance, bucket trên Redis).
- Chạy jar thật: 5 lần sai cùng email trả 401, lần thứ 6 trả 429 với `Retry-After: 180`; 20 request từ một địa chỉ được qua, request thứ 21 trả 429 với `Retry-After: 3`.

## Kết quả đo (phiên `b5`)

Phiên [`20261201-131556-b5`](../../bench/results/20261201-131556-b5/report.md), Kaggle CPU (3 CPU cho hệ thống được đo), một instance sau Nginx. W5 là W2 400 req/s cộng 100 lần đăng nhập mỗi giây trong 60 giây: 40% dò từ 4 địa chỉ, 30% dò 20 tài khoản từ nhiều địa chỉ, 30% người dùng thật. Trung vị hai lần lặp; chi tiết ở [ket-qua.md](../pha-2/ket-qua.md) mục 9.

| | C4x1 (B5 tắt) | C5 (bulkhead 1) | C5n2 (bulkhead 2) |
|---|---|---|---|
| p95 của các endpoint khác trước → trong bão | 14,6 ms → **10.478 ms** | 15,7 → **31,3 ms** | 14,2 → **45,4 ms** |
| Lỗi của các endpoint khác trong bão | 0,51% | 0 | 0 |
| Hồi lại sau bão | sau 20-30 giây | ngay | ngay |
| CPU hệ thống được đo bận trong bão | 97% | 82% | 96% |
| Phép băm chạy cùng lúc (trung bình) | 147 | 1 | 2 |
| Lần sai được kiểm tra mỗi tài khoản bị dò | 26,8 (không chặn) | **5,0** | **5,0** |
| Lượt dò từ ít địa chỉ bị 429 trước khi băm | 0 | 94% | 93% |
| Đăng nhập thật thành công trong bão | 100%, p95 17,8 giây | 21%, p95 1,2 giây | 35%, p95 1,3 giây |

Kết luận:
- **Mục tiêu chính của B5 đạt: một đợt đăng nhập dồn dập không còn kéo sụp cả hệ thống.** Không có B5, khoảng 24 lần đăng nhập mỗi giây đã chiếm hết 3 CPU: 147 phép băm chạy cùng lúc, p95 các endpoint khác lên 10,5 giây, Redis hết thời gian chờ vì đói CPU.
- **Chặn dò mật khẩu đúng thiết kế.** Mỗi tài khoản bị dò chịu đúng 5 lần sai (100 lần cho 20 tài khoản, cả hai lần lặp). Lượt dò từ ít địa chỉ bị chặn ở filter: số lượt được qua khớp đúng 20 lần ban đầu cộng phần nạp lại.
- **Mức "tăng không quá 20%" của QA-R1 chưa đạt:** p95 tăng khoảng gấp đôi (+106%). Bulkhead theo số phép băm cùng lúc không xuống dưới 1, mà một phép băm liên tục là một trong ba CPU của hệ thống được đo (độ bận 49% → 82%). Giữ được +20% thì phần băm phải cỡ 0,3 nhân, tức 2-3 lần đăng nhập mỗi giây mỗi instance trên máy này.
- **Cái giá là năng lực đăng nhập có trần:** khoảng 8 lần mỗi giây mỗi instance trên máy này (một lần băm khoảng 119 ms). Đăng nhập vượt trần nhận 503 sau tối đa 1 giây chờ, kèm `Retry-After`; trong bão 79% lượt đăng nhập thật bị như vậy.
- **Giữ mặc định một nửa số CPU.** Bulkhead 2 (công thức số CPU − 1 của kế hoạch) cho đăng nhập thật qua nhiều hơn 65% nhưng đẩy CPU lên 96% và p95 các endpoint khác lên 45 ms (có lúc 138 ms).
- **Không tốn gì khi không có bão:** ở W2 400 req/s, p95 13,0 so với 13,5 ms, CPU app 0,67 so với 0,66 nhân, cùng số SQL mỗi request.

Hướng tiếp theo nếu cần giữ các endpoint khác trong mức +20% khi có bão (chưa làm, chờ nhu cầu thật):
- giới hạn **tốc độ** băm (số lần mỗi giây, như một token bucket cho chính BCrypt) thay vì số phép băm cùng lúc, để phần CPU cho băm nhỏ hơn một nhân;
- tách năng lực đăng nhập ra instance hoặc máy riêng, để bão đăng nhập chỉ đốt CPU của phần đó;
- thêm CPU cho mỗi instance: cùng một nhân cho băm thì phần còn lại lớn hơn.
