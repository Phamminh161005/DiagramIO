# Kiến trúc DiagramIO pha 2

DiagramIO cung cấp REST API để quản lý tài khoản, sơ đồ UML và ERD, link chia sẻ, lịch sử phiên bản và file xuất. Tài liệu mô tả kiến trúc đã triển khai đến B8. Xem [kết quả pha 2](ket-qua.md) để đối chiếu số đo và [kế hoạch pha 2](../ke-hoach-pha-2.md) để xem các hạng mục còn lại.

## 1. Ngữ cảnh hệ thống (C4 Context)

Ở pha 1, người dùng thao tác với sơ đồ, phiên bản và link chia sẻ qua một REST API. Pha 2 giữ các luồng này và bổ sung hai việc:

- **Xuất file qua hàng đợi.** API tiếp nhận yêu cầu, trả mã job và phục vụ trạng thái hoặc file qua HTTP.
- **Cộng tác theo thao tác (B8).** Người sửa gửi từng thao tác qua HTTP PATCH. Người đang mở sơ đồ nhận thay đổi của nhau qua WebSocket STOMP.

[Hiện trạng pha 1](danh-gia-hien-trang.md) · [ADR-0008](../adr/0008-xuat-so-do-bat-dong-bo.md) · [ADR-0010](../adr/0010-cong-tac-theo-thao-tac.md)

```mermaid
flowchart LR
    subgraph Before["Pha 1"]
        direction LR
        U1["Người dùng hoặc ứng dụng gọi REST API"]
        S1["DiagramIO<br/>Tài khoản, sơ đồ, chia sẻ và phiên bản"]
        U1 -->|REST API| S1
    end
    subgraph After["Pha 2 đến B8"]
        direction LR
        U2["Người dùng hoặc ứng dụng gọi REST API"]
        S2["DiagramIO<br/>Quản lý sơ đồ, cộng tác và xuất PNG, SVG, PDF, JSON"]
        U2 -->|REST API, PATCH thao tác và theo dõi job xuất file| S2
        S2 -->|WebSocket STOMP: thay đổi của người khác| U2
    end
```

## 2. Các tiến trình và kho dữ liệu (C4 Container)

Pha 1 có một tiến trình Spring Boot gọi PostgreSQL. Trong cấu hình nhiều instance của pha 2:

- Nginx phân phối lưu lượng API, kể cả kết nối WebSocket.
- Redis chia sẻ cache, bộ đếm giới hạn tần suất và sự kiện cộng tác giữa các instance.
- Worker xử lý việc xuất file từ PostgreSQL.
- PostgreSQL giữ dữ liệu gốc: phiên bản sơ đồ, nhật ký thao tác và hàng đợi xuất.

[ADR-0003](../adr/0003-cache-hai-tang-etag.md) · [ADR-0006](../adr/0006-mo-rong-ngang-san-sang.md) · [ADR-0008](../adr/0008-xuat-so-do-bat-dong-bo.md) · [ADR-0010](../adr/0010-cong-tac-theo-thao-tac.md)

```mermaid
flowchart LR
    subgraph Phase1["Pha 1"]
        direction LR
        C1["Client"] --> A1["Một tiến trình Spring Boot"]
        A1 --> P1[("PostgreSQL")]
    end
    subgraph Phase2["Pha 2 – cấu hình nhiều instance"]
        direction LR
        C2["Client"] -->|"HTTP và WebSocket"| N["Nginx / APP_PORT"]
        N --> A2["N instance REST API<br/>Caffeine L1 và broker STOMP riêng mỗi instance"]
        A2 --> P2[("PostgreSQL<br/>Sơ đồ, phiên bản, tài khoản, link,<br/>diagram_ops và export_jobs")]
        A2 <-->|"L2, pub/sub của cache và sự kiện cộng tác,<br/>token chia sẻ và rate limit"| R[("Redis dùng chung")]
        W["Worker xuất sơ đồ<br/>Cùng JAR, profile worker"] -->|"Claim job và lưu kết quả"| P2
        P2 -->|"LISTEN/NOTIFY đánh thức worker"| W
        A2 -.-> M["Actuator health và prometheus<br/>127.0.0.1:9090 trên từng instance"]
    end
```

### Cách triển khai và đo

| Môi trường | Cách bố trí |
|---|---|
| Phát triển bằng Docker Compose | Một API mở cổng `APP_PORT` (mặc định 8080), một worker, PostgreSQL và Redis. API mặc định dùng cache `local` trong JVM. |
| Docker Compose nhiều instance | Ghép hai file Compose và dùng `--scale app=3`. Nginx giữ cổng API, các bản sao API ở trong mạng Docker và dùng cache `two-level`. Với ba API, mặc định mỗi bản sao có giới hạn RAM 2 GB và pool 4 kết nối CSDL. |
| Benchmark Kaggle | Máy 4 vCPU dành ba CPU cho hệ thống được đo và một CPU cho k6. Bộ đo dùng `taskset` để giữ phân bổ này. Các ma trận chọn số instance, chế độ cache, Nginx và worker theo kịch bản đo. |

Actuator nghe trên cổng quản trị nội bộ. Readiness phản ánh khả năng nhận request của từng API, nên sự cố Redis hay PostgreSQL dùng chung không trực tiếp làm readiness của cả cụm chuyển sang lỗi. Ở Docker Compose nhiều instance, worker chạy cùng các container trên máy. Khi triển khai có tải, có thể cấp CPU riêng cho worker để tránh tranh CPU với API. [Compose mặc định](../../docker-compose.yml) · [Compose nhiều instance](../../docker-compose.scale.yml) · [Phương pháp đo](../adr/0001-phuong-phap-do.md) · [Kết quả B6](ket-qua.md#10-b6-xuất-sơ-đồ-qua-hàng-đợi-phiên-b6)

## 3. Thành phần bên trong API (C4 Component)

Controller nhận `Caller` từ `CallerArgumentResolver` rồi gọi service. Domain giữ nghiệp vụ và các interface (port). Spring tạo service và nối port với adapter trong `config`. Các decorator cache và giới hạn tần suất nằm ở infrastructure. [Quy tắc kiến trúc](../../AGENTS.md#architecture)

```mermaid
flowchart TB
    Client["Client"]
    subgraph API["com.diagramio.api"]
        Web["Controller, DTO và CallerArgumentResolver"]
    end
    subgraph Domain["com.diagramio.domain"]
        Service["Service nghiệp vụ và DiagramAccess"]
        Port["Port do domain khai báo"]
        Service --> Port
    end
    subgraph Infra["com.diagramio.infrastructure"]
        IO["Adapter SQL, JPA, cache và bảo mật"]
    end
    Config["com.diagramio.config<br/>Tạo bean và nối adapter"]
    Client --> Web --> Service
    IO -->|triển khai| Port
    IO --> Stores[("PostgreSQL và Redis")]
    Config -.-> Service
    Config -.-> IO
```

| Port | Adapter đang dùng | Trách nhiệm |
|---|---|---|
| `DiagramRepository` | `DiagramRepositoryAdapter`, bọc bằng `CachingDiagramRepository` | SQL cho sơ đồ, ghi theo version và đồng bộ cache sau commit |
| `DiagramVersionRepository` | `DiagramVersionRepositoryAdapter`, bọc bằng `CachingDiagramVersionRepository` | Lịch sử, đọc snapshot và chép nội dung snapshot trong CSDL |
| `DiagramShareRepository` | `DiagramShareRepositoryAdapter`, bọc bằng `CachingShareRepository` | Quản lý link và cache kết quả tra token |
| `UserRepository`, `RefreshTokenRepository` | `UserRepositoryAdapter`, `RefreshTokenRepositoryAdapter` | Lưu tài khoản và trạng thái token bằng Spring Data JPA |
| `TransactionRunner` | `TransactionTemplateRunner` | Transaction cho các bước phải nhất quán, như xoay token hoặc sao lưu rồi khôi phục |
| `RateLimiter` | `MeteredRateLimiter` bọc `LocalRateLimiter` hoặc `RedisRateLimiter` | Đếm lượt theo địa chỉ hoặc email. Khi Redis lỗi, chuyển sang bộ đếm trong JVM |
| `PasswordHasher` | `BoundedPasswordHasher` bọc `BCryptPasswordHasher` | Giới hạn số phép BCrypt chạy đồng thời trong mỗi JVM |
| `ExportJobRepository`, `DiagramRenderer` | `JdbcExportJobRepository`, `FormatRenderer` | Hàng đợi PostgreSQL và render SVG, PNG, PDF, JSON |
| `DiagramOperationLog` | `DiagramOperationLogAdapter` | Nhật ký thao tác `diagram_ops` (B8): ghi lô cùng transaction với sơ đồ, đọc các lô sau một version |
| `DiagramEventPublisher` | `DiagramEventBus`, với `RedisDiagramEventChannel` khi có Redis | Sự kiện sau commit (thao tác, nội dung bị thay, xóa, quyền đổi) tới các phiên WebSocket của mọi instance |

Phía WebSocket nằm ngoài domain:

- `WebSocketConfig` (`config`) dựng broker STOMP trong bộ nhớ.
- `StompAccessInterceptor` và `LiveSessions` (`infrastructure.security`) xác thực khung CONNECT, kiểm tra quyền khi SUBSCRIBE và kiểm tra lại quyền của các phiên đang mở.
- `DiagramEventBroadcaster` (`api`) chuyển sự kiện thành tin trên `/topic/diagrams/{id}`.

## 4. Các luồng chính

### Đọc, cập nhật và đăng nhập

- **Đọc có cache và ETag.** L1 → L2 → PostgreSQL. Với `If-None-Match`, kiểm tra quyền trước khi so ETag, rồi trả 304 nếu version khớp. [Sơ đồ đọc](../luong-nghiep-vu.md#9-đọc-sơ-đồ-có-cache-và-etag) · [ADR-0003](../adr/0003-cache-hai-tang-etag.md)
- **Cập nhật theo version.** PostgreSQL quyết định lệnh ghi có khớp version hay không. Cache nhận trạng thái đã commit và thông báo version mới cho các instance khác. [Sơ đồ cập nhật](../luong-nghiep-vu.md#10-cập-nhật-sơ-đồ-và-đồng-bộ-cache) · [ADR-0002](../adr/0002-toi-uu-truy-cap-du-lieu.md) · [ADR-0003](../adr/0003-cache-hai-tang-etag.md)
- **Đăng nhập.** Giới hạn theo địa chỉ ở filter và theo email trong service. `BoundedPasswordHasher` giới hạn số phép BCrypt đồng thời. [Sơ đồ đăng nhập](../luong-nghiep-vu.md#11-đăng-nhập-khi-có-giới-hạn-tần-suất) · [ADR-0007](../adr/0007-bao-ve-dang-nhap.md)

### Tra token chia sẻ và đổi quyền

Khóa cache là SHA-256 của token. Chế độ `local` dùng JVM. Chế độ `redis` và `two-level` chỉ dùng Redis cho cache token chia sẻ. Khi thấy dấu “đang đổi” hoặc không đọc được cache, luồng tra đi thẳng tới PostgreSQL. [ADR-0004](../adr/0004-cache-token-chia-se.md)

```mermaid
sequenceDiagram
    participant A as API
    participant C as Cache token
    participant DB as PostgreSQL
    A->>C: tra bằng SHA-256 của token
    alt Cache có kết quả và không có dấu đang đổi
        C-->>A: link hoặc kết quả không tìm thấy
    else Trượt cache, đang đổi hoặc cache lỗi
        A->>DB: đọc link hiện tại
        DB-->>A: link hoặc kết quả không tìm thấy
    end
    Note over A,DB: Chủ sơ đồ yêu cầu đổi quyền hoặc thu hồi link
    A->>C: đặt dấu đang đổi trước khi ghi
    alt Đặt dấu thành công
        A->>DB: đổi quyền hoặc xóa link
        DB-->>A: ghi đã commit
        A->>C: xóa mục cache để lần sau tra lại
    else Không đặt được dấu
        A->>A: trả 503 và giữ nguyên link
    end
```

### Xoay refresh token

Mỗi lần đăng nhập mở một họ token. Khi xoay, token mới giữ nguyên họ. Nếu một token đã thu hồi bị dùng lại hoặc thua trong cuộc đua thu hồi bằng UPDATE có điều kiện, hệ thống kết thúc cả phiên bằng cách thu hồi họ token trước khi trả 401. [Luồng refresh](../luong-nghiep-vu.md#3-làm-mới-token-rotation) · [ADR-0007](../adr/0007-bao-ve-dang-nhap.md)

```mermaid
sequenceDiagram
    participant C as Client
    participant A as AuthService
    participant DB as PostgreSQL
    C->>A: POST /auth/refresh-token
    A->>DB: mở transaction và tìm token theo hash
    alt Token hợp lệ và thu hồi có điều kiện thành công
        A->>DB: lưu hash token mới cùng family_id
        A->>DB: commit transaction
        A-->>C: 200 với cặp token mới
    else Token đã thu hồi hoặc thua cuộc đua thu hồi
        A->>DB: thu hồi các token còn hiệu lực của cả họ
        A->>DB: commit transaction
        A-->>C: 401
    else Token không tồn tại hoặc hết hạn
        A-->>C: 401
    end
```

### Lưu và khôi phục phiên bản

Lưu và khôi phục cùng khóa dòng sơ đồ trong transaction. Snapshot dùng một câu SQL với CTE để thêm nội dung nếu hash chưa có trong sơ đồ, rồi thêm dòng phiên bản. Bản khôi phục sao lưu trạng thái hiện tại trước khi chép nội dung đích. [Luồng lưu](../luong-nghiep-vu.md#5-lưu-phiên-bản-snapshot) · [Luồng khôi phục](../luong-nghiep-vu.md#6-khôi-phục-phiên-bản) · [ADR-0009](../adr/0009-luu-phien-ban-theo-noi-dung.md)

```mermaid
sequenceDiagram
    participant A as Service phiên bản
    participant DB as PostgreSQL
    participant Cache as Cache sơ đồ
    A->>DB: mở transaction, khóa dòng và kiểm tra EDIT
    alt Lưu phiên bản
        A->>DB: kiểm tra version nếu client gửi
        A->>DB: CTE thêm nội dung theo hash và tạo snapshot
        A->>DB: commit transaction
    else Khôi phục
        A->>DB: tìm snapshot đích thuộc sơ đồ
        A->>DB: tạo snapshot sao lưu bằng cùng CTE
        A->>DB: UPDATE FROM diagram_contents, chép data và hash
        A->>DB: commit transaction
        A->>Cache: ghi trạng thái mới sau commit
    end
```

### Cộng tác theo thao tác

PATCH khóa dòng sơ đồ, áp lô thao tác lên bản mới nhất, ghi nội dung và lô vào nhật ký trong một transaction. Sau commit, sự kiện được giao cho các phiên của instance đó và gửi qua Redis tới các instance khác. Mỗi instance giao sự kiện của một sơ đồ theo thứ tự version (sự kiện tới sớm chờ version trước nó tối đa 100 ms); client hụt sự kiện thì bắt kịp từ nhật ký. [Luồng cộng tác](../luong-nghiep-vu.md#12-cộng-tác-theo-thao-tác) · [ADR-0010](../adr/0010-cong-tac-theo-thao-tac.md)

```mermaid
sequenceDiagram
    participant A as CollaborationService
    participant DB as PostgreSQL
    participant Bus as DiagramEventBus
    participant R as Redis
    participant WS as Phiên STOMP
    A->>DB: BEGIN; khóa dòng, kiểm tra EDIT
    A->>DB: đọc nội dung, áp lô (DiagramEditor)
    A->>DB: UPDATE diagrams (version + 1, content_hash)
    A->>DB: xóa lô quá cũ và thêm lô mới vào diagram_ops; COMMIT
    A->>Bus: publish sau commit
    Bus->>WS: giao cho phiên của instance này (một luồng, theo thứ tự version)
    Bus->>R: gửi cho instance khác
    R-->>WS: instance khác sắp theo version rồi giao cho phiên của nó
```

### Xuất file và vận hành nhiều instance

- **Xuất file.** API chép nội dung vào job ngay trong PostgreSQL. Worker claim một lần bằng khóa có thời hạn, vẽ ngoài transaction và chỉ lưu kết quả nếu vẫn giữ lần thử đó. `LISTEN/NOTIFY` giúp lấy việc sớm, vòng poll vẫn chạy khi bỏ lỡ thông báo. [Sơ đồ xuất file](../luong-nghiep-vu.md#8-xuất-sơ-đồ-qua-hàng-đợi) · [ADR-0008](../adr/0008-xuat-so-do-bat-dong-bo.md)
- **Khởi động lại cuốn chiếu.** Script đưa từng instance ra khỏi Nginx và đợi worker Nginx cũ thoát trước khi restart. Khi nhận SIGTERM, API từ chối lưu lượng mới, đóng cổng lắng nghe, rồi phục vụ nốt request đang chạy. Sau đó broker STOMP đóng các phiên WebSocket với mã 1001, rồi mới dừng các bean phục vụ request. Nginx đóng nốt kết nối của worker cũ sau 10 giây (`worker_shutdown_timeout`), nên phiên WebSocket đang mở không làm lần reload bị treo. [Script restart](../../deploy/rolling-restart.sh) · [ADR-0006](../adr/0006-mo-rong-ngang-san-sang.md)

```mermaid
sequenceDiagram
    participant S as rolling-restart.sh
    participant N as Nginx
    participant A as Một instance API
    S->>N: đánh dấu instance down, kiểm tra cấu hình và reload
    S->>N: chờ worker của cấu hình cũ thoát
    S->>A: docker restart gửi SIGTERM
    A->>A: readiness chuyển sang từ chối lưu lượng
    A->>A: đóng cổng lắng nghe và phục vụ nốt request
    A->>A: đóng phiên WebSocket (1001), client nối lại instance khác
    A->>A: dừng các bean còn lại rồi khởi động lại
    S->>A: chờ Docker healthcheck báo ready
    S->>N: đưa instance trở lại và reload
    S->>S: chờ JVM ấm trước khi xử lý instance tiếp theo
```
