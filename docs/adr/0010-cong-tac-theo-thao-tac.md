# ADR-0010: Cộng tác theo thao tác: sửa từng phần tử qua PATCH, server sắp thứ tự, sự kiện qua WebSocket STOMP (B8)

- Trạng thái: Đã triển khai, kiểm chứng bằng test và đo trên Kaggle (phiên `b8`). Phiên đo tìm ra sự kiện tới sai thứ tự khi chạy nhiều instance; bản sửa là `v2.8.1` (mục 4).
- Mốc: B8 trong [kế hoạch pha 2](../ke-hoach-pha-2.md) (Could, điểm cộng)
- Phạm vi:
  - Thêm `PATCH /api/v1/diagrams/{id}/content`, `GET /api/v1/diagrams/{id}/ops?since=` và WebSocket STOMP tại `/api/v1/ws`.
  - Hợp đồng của PUT, khôi phục và xóa không đổi; chúng chỉ phát thêm sự kiện cho người đang theo dõi.
  - Chưa làm mục 4 của kế hoạch (danh tính khách, presence) và mục 5 (chỉ là hướng mở rộng). Xem mục 8.
- Liên quan: [ADR-0003](0003-cache-hai-tang-etag.md) (cache sơ đồ ghi sau commit), [ADR-0004](0004-cache-token-chia-se.md) (thu hồi link), [ADR-0006](0006-mo-rong-ngang-san-sang.md) (nhiều instance, thứ tự tắt, Nginx), [ADR-0009](0009-luu-phien-ban-theo-noi-dung.md) (`content_hash`), [ADR-0001](0001-phuong-phap-do.md) (phương pháp đo)

## Bối cảnh

- **Người lưu sau nhận 409.** Sửa sơ đồ là `PUT` cả nội dung kèm `version`. Khi hai người cùng sửa, người lưu sau nhận 409, phải tải lại cả sơ đồ (tới 2 MB) rồi sửa lại, dù hai người sửa hai phần tử khác nhau.
- **Mỗi lần sửa gửi lại toàn bộ `data`**, kể cả khi chỉ dời một node.
- **Không thấy thay đổi của nhau** cho tới khi tải lại sơ đồ.
- **Sơ đồ là tập phần tử có `id`** (node, edge), không phải một chuỗi ký tự. Hai thao tác trên hai phần tử khác nhau giao hoán, nên không cần OT hay CRDT: chỉ cần một nơi quyết định thứ tự.
- **API chạy nhiều instance sau Nginx** (B4). Người sửa và người xem có thể nối vào hai instance khác nhau. Redis đã có sẵn cho cache hai tầng (B2).

## Quyết định

### 1. Thao tác trên từng phần tử

```json
{ "baseVersion": 41, "clientId": "tab-7",
  "ops": [
    { "op": "node.update", "id": "n7", "set": { "x": 320, "label": "Order" }, "unset": ["color"] },
    { "op": "edge.add", "edge": { "id": "e9", "source": "n7", "target": "n2" } },
    { "op": "node.remove", "id": "n3" } ] }
```

Response: `200 { "version": 42, "applied": [0, 2], "rejected": [{ "index": 1, "reason": "node n2 (edge target) does not exist" }] }`.

- Có sáu thao tác: `node.add`, `node.update`, `node.remove`, và ba thao tác tương ứng cho `edge`.
- Một lô có từ 1 tới 1.000 thao tác, áp lần lượt.
- Lô sai cú pháp thì cả lô bị từ chối với 400 (thao tác lạ, thiếu `id`, trường thừa, `set` không phải object...).
- **Một thao tác không áp được thì chỉ nó bị từ chối**, các thao tác khác của lô vẫn được áp. Các trường hợp: phần tử không còn, `add` trùng id, edge nối vào node không có.
- **Xóa node thì xóa luôn các edge nối vào nó.**
- **`id` và đầu nối của edge (`source`, `target`) không đổi được.** Muốn nối lại thì xóa edge rồi thêm edge mới. Nhờ quy tắc này, `edge.update` giao hoán với `node.remove`: nếu đổi được đầu nối sang một node đang bị xóa, kết quả sẽ khác nhau tùy thứ tự áp.
- **Hai thao tác cùng sửa một trường của một phần tử: thao tác áp sau thắng**, theo thứ tự của server.
- `DiagramEditor` (domain, Java thuần) là chỗ duy nhất áp thao tác. Server dùng nó trong transaction; test hội tụ dùng đúng nó để áp các sự kiện nhận được, nên hai bên luôn ra cùng một kết quả.
- Nội dung sau khi áp phải qua `DiagramData.of` như mọi nội dung từ người dùng: vượt 2 MB thì 400 và không ghi gì.
- `clientId` (tối đa 64 ký tự) được gửi lại trong sự kiện, để client nhận ra thay đổi của chính mình.

### 2. Server là bộ sắp thứ tự duy nhất của mỗi sơ đồ

`PATCH /diagrams/{id}/content` chạy trong một transaction ngắn (`CollaborationService.applyOperations`):

1. `DiagramAccess.requireLocked(..., EDIT)`: `SELECT ... FOR UPDATE` dòng sơ đồ, nên các PATCH cùng sơ đồ xếp hàng. Quyền như PUT: chủ, link quyền sửa.
2. `baseVersion` lớn hơn version hiện tại thì trả 409: client đang giữ một trạng thái không có thật.
   - Khác PUT, `baseVersion` cũ hơn vẫn được áp. Thao tác nhắm vào từng phần tử chứ không ghi đè cả nội dung; `baseVersion` chỉ cho biết client đã lỡ những version nào.
3. Đọc nội dung mới nhất, áp lô.
   - Không thao tác nào áp được thì không ghi gì và version giữ nguyên.
4. Ghi nội dung mới qua `DiagramRepository.updateIfVersion`: `version + 1` và `content_hash`.
   - Hash là `ContentHash.of` của chuỗi app ghi, như PUT (ADR-0009). Hash phải tính trong lúc giữ khóa, vì nội dung mới phụ thuộc trạng thái vừa khóa; giá khoảng 1,7 ms mỗi MB.
   - Ghi qua repository nên decorator cache ghi trạng thái mới vào cache sau commit (ADR-0003), như mọi lần ghi `diagrams`.
5. Ghi lô vào nhật ký `diagram_ops` (mục 3).
6. Sau commit, phát sự kiện `OperationsApplied` (mục 4).

Số câu SQL mỗi request (`SqlPerRequestE2eTest`, cache tắt):

| Request | SELECT | INSERT | UPDATE | Transaction | Lần mượn kết nối | Lần `data` đi qua app |
|---|---|---|---|---|---|---|
| PATCH của chủ sơ đồ, 1 thao tác, data 50 KB | 2 | 1 | 1 | 1 | 1 | 2 |
| PATCH qua link quyền sửa | 3 | 1 | 1 | 1 | 2 | 2 |
| PATCH không thao tác nào áp được | 2 | 0 | 0 | 1 | 1 | 1 |
| `GET /ops?since=` (2 lô) | 2 | 0 | 0 | 0 | 2 | 0 |

`data` đi qua app hai lần như PUT: một lần đọc để áp, một lần ghi kết quả. Câu ghi nhật ký vừa xóa lô quá cũ vừa thêm lô mới trong một câu lệnh (CTE).

### 3. Nhật ký `diagram_ops` và bắt kịp

Migration V9:

```sql
CREATE TABLE diagram_ops (
    diagram_id UUID NOT NULL REFERENCES diagrams (id) ON DELETE CASCADE,
    version    INTEGER NOT NULL,          -- version lần PATCH tạo ra
    ops        JSON NOT NULL,             -- các thao tác đã áp, đúng chuỗi gửi trong sự kiện
    ops_bytes  INTEGER NOT NULL,
    actor_id   UUID REFERENCES users (id) ON DELETE SET NULL,   -- NULL: người sửa qua link
    client_id  VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (diagram_id, version)
);
```

- **Nhật ký được ghi trong cùng transaction với UPDATE sơ đồ.** Nhờ vậy nhật ký có đúng các version đã commit: không có chuyện ghi sơ đồ xong mà mất lô, hay ngược lại.
- **Mỗi sơ đồ giữ `diagramio.collab.kept-batches` lô gần nhất** (500). Lô cũ hơn bị xóa ngay trong câu ghi lô mới, nên không cần job dọn.
- **`ops` là `json`, không phải `jsonb`.** Cột không bao giờ được truy vấn theo trường, chỉ ghi và đọc cả lô. Kiểu `json` giữ đúng chuỗi app đã ghi và bỏ được bước parse, chuẩn hóa. `ops_bytes` cho phép đọc nhật ký dừng đúng lúc tổng vượt giới hạn mà không phải đọc `ops`.
- **`GET /diagrams/{id}/ops?since=v`** trả các lô sau version `v`, theo thứ tự. Quyền `VIEW`; endpoint cần đăng nhập hoặc link, nên khách vô danh nhận 401 kể cả với sơ đồ công khai, như WebSocket và lịch sử phiên bản.
  - `since` bằng version hiện tại: danh sách rỗng. Lớn hơn: 400.
  - **410 Gone khi nhật ký không nối liền được tới version hiện tại.** Ba trường hợp:
    - có version không do PATCH tạo ra (PUT, khôi phục phiên bản không ghi nhật ký);
    - lô cần đã bị xóa khỏi nhật ký;
    - tổng các lô vượt 2 MB. Khi đó tải lại sơ đồ (tối đa 2 MB) rẻ hơn.

  Với 410, client tải lại sơ đồ.

### 4. Sự kiện sau commit, giữa các instance qua Redis

- **Domain chỉ thấy port `DiagramEventPublisher`.** Có bốn loại sự kiện:
  - `OperationsApplied`: PATCH. Sự kiện kèm `ops` khi lô không quá 64 KB; lô lớn hơn thì client lấy bằng `ops?since=`, để khung WebSocket luôn nhỏ.
  - `ContentReplaced`: PUT, khôi phục phiên bản.
  - `Deleted`.
  - `AccessChanged`: đổi vai trò hay thu hồi link. Sự kiện này chỉ dùng trong server (mục 6), không gửi tới client.

  Mọi sự kiện được phát sau commit. Câu lệnh tự commit (PUT, thu hồi) thì phát sau câu lệnh đó.
- **Client nhận tin dạng `{type: ops|replaced|deleted, diagramId, version, ops?, actorId?, clientId?}`** trên `/topic/diagrams/{id}`. Version liên tiếp nhau: `ops` ở version `v` cộng với trạng thái `v - 1` cho ra trạng thái `v`. Client thấy hụt version thì gọi `ops?since=`; gặp `replaced` thì tải lại sơ đồ.
- **`DiagramEventBus`** (infrastructure) là cài đặt của port:
  - Giao thẳng sự kiện của chính instance cho các phiên ở đó, không vòng qua Redis.
  - Gửi sự kiện cho các instance khác qua kênh Redis pub/sub riêng, tách khỏi kênh của cache. Tin mang id instance gửi; instance bỏ qua tin của chính mình.
  - Mọi sự kiện xếp vào **một hàng đợi có giới hạn** (`event-queue`, 10.000) và được **một luồng** giao lần lượt, nên request không phải chờ gửi tới các phiên.
  - Hàng đợi đầy thì bỏ sự kiện và đếm ở `diagramio.collab.events{result=dropped}`; client thấy hụt version và tự bắt kịp.
- **Giao theo thứ tự version của từng sơ đồ** (`EventSequencer`, thêm ở `v2.8.1`):
  - Một luồng giao chỉ giữ thứ tự *tới*. Sự kiện của chính instance đi thẳng, còn của instance khác đi vòng qua Redis. Hai lần PATCH nối tiếp trên hai instance (`v` ở A, `v + 1` ở B) vì vậy có thể tới phiên nối vào B theo thứ tự `v + 1` rồi `v`. Phiên `b8` đo được 13-100 lần như vậy mỗi lần chạy 3 instance (mục Đo).
  - Sự kiện có version (`ops`, `replaced`) mà version trước nó chưa giao thì được giữ lại, lâu nhất `diagramio.collab.reorder-wait` (mặc định 100 ms) kể từ lúc nó tới. Version còn thiếu tới thì cả chuỗi được giao theo thứ tự. Hết hạn mà vẫn thiếu (sự kiện mất thật: Redis lỗi, hàng đợi đầy ở instance gửi) thì giao tiếp và bỏ qua chỗ hụt; client thấy hụt và bắt kịp như trước. Sự kiện tới sau khi đã bỏ qua, hoặc trùng, bị bỏ.
  - Sự kiện đầu tiên của một sơ đồ (hoặc sau 60 giây không có sự kiện) được giao ngay, vì chưa biết version trước nó. `Deleted` và `AccessChanged` không có version, được giao ngay; sau `Deleted`, sự kiện có version còn tới của sơ đồ đó bị bỏ.
  - Khi không có gì sai thứ tự thì không thêm độ trễ nào. Lúc Redis lỗi, sự kiện ngay sau một sự kiện mất chờ thêm tối đa 100 ms. Mỗi sơ đồ giữ tối đa 1.024 sự kiện, quá thì thôi chờ ngay.
  - Bộ đếm `diagramio.collab.events{result=held|missed|late}`: sự kiện phải chờ, số version bị bỏ qua sau khi chờ, sự kiện tới muộn hoặc trùng. `reorder-wait: 0` tắt bước này (giao theo thứ tự tới, như `v2.8-b8`).
  - Thứ tự cũng giữ quyền đúng: một `replaced` vì sơ đồ thôi công khai luôn tới `LiveSessions` trước các `ops` sau nó, nên phiên vừa mất quyền không nhận các `ops` đó trước khi bị kiểm tra lại.
  - `publish` không bao giờ ném lỗi. Redis lỗi thì instance khác lỡ sự kiện, và client của chúng bắt kịp như trên. Sự kiện không phải nơi giữ dữ liệu, nhật ký mới là nơi đó.
- **Không dùng broker STOMP ngoài** (RabbitMQ, ActiveMQ relay). Mỗi instance dùng broker trong bộ nhớ, chỉ phục vụ phiên nối vào nó; sự kiện giữa các instance đi qua Redis đã có.

### 5. WebSocket STOMP, xác thực bằng interceptor

- **Client nối `/api/v1/ws` và gửi thông tin xác thực trong khung `CONNECT`**: header `Authorization: Bearer ...` hoặc `X-Share-Token`.
  - Trình duyệt không đặt được header `Authorization` cho bước bắt tay, nên Spring Security cho bước bắt tay đi qua. Token cũng không nằm trong URL hay log truy cập.
  - `CallerAuthenticator` là chỗ kiểm token duy nhất, dùng chung với filter HTTP (`JwtAuthenticationFilter`, `ShareTokenAuthenticationFilter`), nên hai đường luôn ra cùng một `Caller`.
  - Không có JWT hợp lệ lẫn link còn hiệu lực thì trả ERROR 401.
  - Origin nào cũng được bắt tay (`allowed-origins: "*"`): không dùng cookie, nên một trang lạ không mượn được quyền của người dùng (không có CSWSH).
- **`StompAccessInterceptor` kiểm tra từng khung** (AGENTS.md: xác thực một lần ở biên, không viết trong từng handler):
  - **SUBSCRIBE**:
    - Chỉ nhận `/topic/diagrams/{uuid}`; quyền `VIEW` qua `DiagramAccess`, nên trả 404, 401 hoặc 403 như HTTP.
    - Mỗi kết nối theo dõi tối đa 16 sơ đồ; id đăng ký không được trùng.
    - Phiên được ghi nhận **trước** khi kiểm tra quyền: một lần thu hồi chạy song song chắc chắn thấy phiên này. Nếu kiểm tra thất bại thì phiên bị gỡ ra.
    - SUBSCRIBE kèm `receipt` nhận RECEIPT sau khi broker đã ghi nhận đăng ký. Từ lúc đó mọi sự kiện đều tới, nên client biết bắt kịp từ version nào.
  - **SEND bị từ chối (400).** Mọi lần ghi đi qua PATCH, nơi đã có xác thực, giới hạn kích thước (413), kiểm tra dữ liệu và response nói rõ thao tác nào được áp.
  - **Khung bị từ chối thì không tới broker.** Phiên nhận khung ERROR có header `status` (mã HTTP) và `message`, rồi kết nối bị đóng.
    - Interceptor không ném lỗi mà tự gửi ERROR (`LiveSessions.reject`). Với `setPreserveReceiveOrder(true)`, Spring chỉ ghi log và nuốt lỗi từ interceptor, nên client sẽ không nhận được gì.
    - Khung không đọc được hay quá lớn trả ERROR 400 (`StompErrors`).
- **Thứ tự**:
  - `setPreserveReceiveOrder(true)`: các khung của một phiên được xử lý theo thứ tự gửi, nên UNSUBSCRIBE không tới broker trước SUBSCRIBE.
  - `setPreservePublishOrder(true)`: sự kiện tới mỗi phiên theo đúng thứ tự giao.

### 6. Quyền của một phiên mở hàng giờ

`LiveSessions` giữ cho quyền của một phiên WebSocket không cũ hơn quyền của một request HTTP:

- Trước khi giao một sự kiện thao tác, phiên nào đã kiểm tra quyền quá `recheck-after` (5 giây) thì được kiểm tra lại.
- `AccessChanged` và `ContentReplaced` (PUT có thể đổi công khai sang riêng tư) làm mọi phiên theo dõi sơ đồ đó được **kiểm tra lại ngay**.
  - Mỗi lần kiểm tra lại, token của phiên được kiểm tra lại từ đầu (JWT, link qua `CallerAuthenticator`).
  - Thông tin quyền dùng để kiểm tra không cũ hơn version của sự kiện: thông tin đọc nhanh (cache, instance khác) mà cũ hơn thì đọc lại trong một transaction.
  - Việc kiểm tra chạy trên luồng giao sự kiện, trước khi sự kiện được gửi.
  - Không kiểm tra được (CSDL lỗi) thì phiên bị đóng với 503, không bao giờ được nhận tiếp mà chưa kiểm tra.
- Kết quả theo từng trường hợp:
  - Link bị thu hồi: ERROR 401, kết nối bị đóng.
  - Sơ đồ thôi công khai: phiên của tài khoản khác chủ nhận ERROR 403, kết nối bị đóng.
  - Link đổi từ sửa sang xem: phiên vẫn mở, vì vẫn còn quyền `VIEW`.
- Access token hết hạn thì phiên bị đóng; client nối lại bằng token mới.
- Redis lỗi đúng lúc thu hồi thì instance kia lỡ `AccessChanged`. Phiên ở đó vẫn bị kiểm tra lại trước sự kiện thao tác kế tiếp, nên thu hồi có hiệu lực chậm nhất `recheck-after`.

### 7. Thứ tự khi tắt và Nginx

- **Broker dừng ở `WebSocketConfig.PHASE = SMART_LIFECYCLE_PHASE - 512`**, sau khi Spring Boot đã chờ xong các request HTTP và trước khi Tomcat dừng.
  - Một PATCH đang chạy vẫn phát được sự kiện.
  - Mọi phiên nhận mã đóng 1001 (going away). Cổng nghe đã đóng từ trước (ADR-0006), nên client nối lại qua Nginx sang instance khác rồi bắt kịp bằng `ops?since=`.
  - Mặc định của Spring (phase 0) dừng broker **sau** Tomcat: phiên bị cắt không có mã đóng và lần tắt mất hơn 10 giây. Bỏ phần ghi đè này thì `GracefulShutdownE2eTest` thất bại.
- `DiagramEventBus` dừng ở `SMART_LIFECYCLE_PHASE - 2048`: sau broker (phiên vẫn nhận sự kiện tới lúc bị đóng) và trước kết nối Redis.
- **Nginx** (`deploy/nginx/`):
  - Chỉ bước bắt tay WebSocket được chuyển tiếp `Upgrade` và `Connection: upgrade` (hai `map` trong `http.conf`).
  - Mọi request khác vẫn gửi `Connection` rỗng để giữ kết nối tới app, và không `Upgrade` nào khác (h2c...) tới được app.
  - `proxy_read_timeout 30s` dài hơn heartbeat STOMP 10 giây (`diagramio.collab.heartbeat`).
- **`worker_shutdown_timeout 10s`**:
  - Sau `nginx -s reload`, worker cũ chỉ thoát khi mọi kết nối của nó đã đóng, mà phiên WebSocket mở hàng giờ. Khởi động lại cuốn chiếu chờ worker cũ thoát tối đa 15 giây (`deploy/rolling-restart.sh`), nên nó sẽ hỏng ở bước đầu.
  - Quá 10 giây, Nginx đóng nốt các kết nối còn lại; client nối lại qua worker mới.
  - Bỏ dòng này thì `NginxFailoverE2eTest` thất bại.

### 8. Phần của kế hoạch chưa làm

- **Danh tính khách và presence** (mục 4 của kế hoạch, "nếu còn thời gian"): chưa làm. Người dùng chung một link vẫn chưa phân biệt được (`actorId` rỗng, chỉ có `clientId` do client tự đặt).
- **Một luồng ghi trong bộ nhớ cho mỗi sơ đồ**, gộp thao tác, ghi trễ xuống CSDL và Nginx định tuyến dính theo id sơ đồ (mục 5): chỉ là hướng mở rộng, xem Hệ quả.

## Các phương án đã cân nhắc

| Vấn đề | Phương án | Chọn và lý do |
|---|---|---|
| Giải xung đột | OT; CRDT (Yjs, Automerge); server sắp thứ tự cho từng sơ đồ | **Server sắp thứ tự**: thao tác trên phần tử khác nhau vốn giao hoán. OT và CRDT dành cho chuỗi ký tự, cần thư viện phía client và metadata lớn |
| Đường ghi | Khung STOMP `SEND`; HTTP PATCH | **PATCH**: dùng lại xác thực, giới hạn kích thước, kiểm tra dữ liệu và mã lỗi của HTTP. Response nói rõ thao tác nào được áp. Nginx không bao giờ gửi lại PATCH (ADR-0006). WebSocket chỉ còn chiều xuống |
| Sự kiện giữa các instance | Broker STOMP ngoài (RabbitMQ relay); Redis pub/sub; Nginx dính theo sơ đồ | **Redis pub/sub**: đã có trong hệ thống. Mất tin thì client bắt kịp bằng nhật ký, nên không cần hàng đợi bền. Định tuyến dính theo sơ đồ không hợp với một kết nối theo dõi nhiều sơ đồ |
| Bắt kịp | Luôn tải lại sơ đồ; Redis Stream; bảng nhật ký trong CSDL | **Bảng nhật ký, cùng transaction**: có đúng các version đã commit, không có khe hở do ghi hai nơi; hụt thì 410 rồi tải lại |
| Lưu `ops` | `jsonb`; `json` | **`json`**: chỉ ghi và đọc nguyên lô, giữ đúng chuỗi của sự kiện |
| Quyền của phiên | Kiểm tra trước mọi sự kiện; chỉ lúc SUBSCRIBE; kiểm tra lại theo hạn cộng ngay khi quyền đổi | **Theo hạn (5 giây) cộng ngay khi quyền đổi**: thu hồi có hiệu lực ngay khi sự kiện tới được, chậm nhất 5 giây khi không; không tốn một lần đọc quyền cho mỗi sự kiện |
| Xác thực WebSocket | Header ở bước bắt tay; token trong query string; khung `CONNECT` | **Khung `CONNECT`**: trình duyệt làm được, token không nằm trong URL hay log |

## Hệ quả

- **Sửa hai phần tử khác nhau không còn 409.** Sửa cùng một trường thì lần áp sau thắng.
- **Một lần sửa chỉ gửi thao tác (khoảng 100 byte)** thay vì cả sơ đồ. Chiều nhận nhiều lên theo số người theo dõi: mỗi sự kiện tới mọi phiên.
- **PATCH giữ khóa dòng trong lúc đọc, áp, ghi lại cả nội dung và tính hash**, nên các lần sửa cùng một sơ đồ chạy nối tiếp. Với sơ đồ 50 KB, phiên `b8` cho thấy một sơ đồ nhận được khoảng 50 lần sửa mỗi giây: ở 20 người sửa (20 lần/giây) lan truyền p95 là 62-68 ms, ở 50 người sửa thì mỗi PATCH chờ khóa trung bình 62-190 ms và lan truyền p95 lên 538-579 ms (mục Đo). Trần này giảm theo kích thước nội dung. Hướng tiếp khi một sơ đồ có rất nhiều người sửa là mục 5 của kế hoạch: một luồng ghi trong bộ nhớ, gộp nhiều lô thành một lần ghi.
- **Mỗi lần PATCH ghi thêm một dòng nhật ký.** Nhật ký có giới hạn (500 lô mỗi sơ đồ) và được dọn trong cùng câu lệnh.
- **PUT và khôi phục vẫn chạy như trước.** Version của chúng không có lô trong nhật ký: người đang theo dõi nhận `replaced`, còn ai bắt kịp qua đó thì nhận 410 và tải lại.
- **Sự kiện của một sơ đồ tới mỗi phiên theo thứ tự version** (từ `v2.8.1`), kể cả khi người sửa nối vào nhiều instance. Đổi lại, khi Redis mất một sự kiện, các sự kiện sau nó tới trễ thêm tối đa `reorder-wait` (100 ms).
- **Mỗi instance giữ các phiên WebSocket của nó** (bộ nhớ, heartbeat 10 giây mỗi chiều, một kết nối qua Nginx). Tắt hay khởi động lại instance đóng phiên với 1001; client nối lại.
- `ArchitectureTest` có thêm luật: chỉ `api`, `config` và `infrastructure.security` được dùng `org.springframework.messaging` và `org.springframework.web.socket`. Domain không biết WebSocket.
- Quy tắc mới trong `AGENTS.md`: sự kiện sau commit, interceptor từ chối khung chứ không ném lỗi, kiểm tra lại quyền của phiên, phase của broker, cấu hình WebSocket của Nginx, nhật ký và 410.
- Bộ đo:
  - kịch bản W4 (`bench/k6/collab.js`) và `callAsync` trong `lib/api.js` (request không chặn vòng sự kiện WebSocket của VU);
  - ma trận `b8`;
  - mục "Cộng tác (W4, B8)" trong báo cáo.

## Kiểm chứng

- **Domain (Java thuần)**:
  - `DiagramOperationTest`: cú pháp thao tác.
  - `DiagramEditorTest`: từ chối từng thao tác, xóa node kéo theo edge, thao tác đồng thời giao hoán, giữ nguyên số và phần tử ghi bằng PUT.
  - `CollaborationServiceTest`: `baseVersion` cũ vẫn áp và tương lai thì 409; không áp được gì thì không ghi; sự kiện sau commit, kèm hay không kèm `ops`; 410 ở mọi trường hợp hụt.
- **E2E, PostgreSQL thật** (`CollaborationE2eTest`, 23 ca):
  - Thứ tự, ETag và từ chối từng thao tác của PATCH; vượt 2 MB.
  - Quyền của chủ, link sửa, link xem, người lạ, khách và sơ đồ công khai.
  - `ops?since` và 410 qua PUT, khôi phục.
  - `CONNECT`, `SUBSCRIBE`, `SEND` bị từ chối với đúng mã; khung hỏng hay quá lớn.
  - Thu hồi link đóng phiên (401); thôi công khai đóng phiên tài khoản khác (403); đổi vai trò giữ phiên.
  - **Test hội tụ**: 4 người gửi đồng thời 20 lô thao tác ngẫu nhiên mỗi người. Trạng thái trong CSDL bằng kết quả phát lại sự kiện mà hai người theo dõi nhận được, và bằng kết quả phát lại `ops?since`.
- **Hai instance** (`TwoInstanceCacheE2eTest`): PATCH ở instance này tới người theo dõi ở cả hai; thu hồi link hay thôi công khai ở instance này đóng phiên ở instance kia.
- **Tắt và Nginx**:
  - `GracefulShutdownE2eTest`: phiên WebSocket nhận 1001 khi instance tắt, kể cả lúc đang chờ request chạy xong.
  - `NginxFailoverE2eTest`: WebSocket qua Nginx, và reload không bị phiên đang mở giữ lại.
  - Đã thử bỏ `PHASE` và `worker_shutdown_timeout`: các test này thất bại.
- **Đơn vị**: `LiveSessionsTest`, `StompAccessInterceptorTest`, `DiagramEventBusTest`, `RedisDiagramEventChannelTest`.
- **Thứ tự sự kiện (`v2.8.1`)**:
  - `EventSequencerTest` (14 ca, đồng hồ giả): giao theo thứ tự, sự kiện tới sớm chờ rồi theo sau, version không tới bị bỏ qua sau hạn chờ và bản tới muộn bị bỏ, mỗi sự kiện chờ tính từ lúc nó tới, trùng bị bỏ, các sơ đồ độc lập, `AccessChanged` không chờ, `Deleted` bỏ sự kiện đang chờ và sự kiện sau nó, quên sơ đồ lâu không có sự kiện, giới hạn số sự kiện chờ, `reorder-wait: 0`.
  - `DiagramEventBusTest`: sự kiện từ instance khác tới muộn vẫn tới phiên trước sự kiện mới hơn của chính instance; version không tới bị bỏ qua sau hạn chờ.
  - `CollaborationOrderingE2eTest`: hai instance thật, kết nối Redis của một instance đi qua proxy TCP chậm 20 ms (`DelayingTcpProxy`). 4 người sửa xen kẽ trên hai instance, mỗi người 20 PATCH; mỗi phiên trên hai instance phải nhận đủ version 3-82 đúng thứ tự, không version nào bị bỏ qua. Với `-Ddiagramio.test.reorder-wait=0ms` (tắt bước sắp thứ tự) test thất bại ở cả hai lần thử.
- **Không đổi hành vi**: `SqlPerRequestE2eTest` (thêm 4 dòng của B8, các dòng cũ giữ nguyên), `ArchitectureTest`, toàn bộ `./mvnw verify`.

## Đo

QA-C1 (kế hoạch, mục 2.4), đo bằng W4:

- tỉ lệ 409 gần bằng 0 khi mỗi người sửa một phần tử khác nhau;
- độ trễ lan truyền tới người sửa khác, p95 ≤ 200 ms.

Ngoài ra W4 đo số lần sửa thành công mỗi giây, byte mỗi lần sửa và thời gian tới khi server xác nhận.

- **Kịch bản (`bench/k6/collab.js`)**:
  - N người cùng sửa một sơ đồ cỡ M (khoảng 50 KB, 123 node), mỗi người một node, trung bình 1 lần mỗi giây.
  - Thời điểm sửa ngẫu nhiên ±50% nhưng có seed, nên mọi cấu hình nhận cùng một lịch sửa. Rải đều tuyệt đối thì các lần PUT không bao giờ chồng nhau và 409 của cách cũ thấp giả tạo.
  - **put** (cách trước B8, client tốt nhất có thể): đọc sơ đồ mới nhất, PUT cả sơ đồ, 409 thì đọc lại và thử lại. Người khác thấy thay đổi ở lần đọc kế tiếp của họ.
  - **patch**: một thao tác qua PATCH; thay đổi của người khác tới qua STOMP.
  - Lan truyền đo từ lúc sửa tới lúc một người khác thấy giá trị mới, mỗi cặp (lần sửa, người nhận) một mẫu.
  - Cuối lần chạy, số version tăng thêm phải bằng số lần sửa xong.
- **Ma trận `b8`**:
  - C7 (`v2.7.1`, put), C8 (patch, 1 instance) và C8x3 (patch, 3 instance sau Nginx, sự kiện qua Redis), với 20 và 50 người sửa.
  - Thêm W2 400 req/s ở C7, C8, để thấy hạ tầng cộng tác không làm chậm kịch bản chính.

### Chạy thử trên máy dev

Docker Desktop trên Windows, một instance, cache `local`, k6 2.3.0 trong container, 20 người sửa, pha đo 30 giây (patch qua Nginx: 45 giây). Số này chỉ để kiểm tra kịch bản: máy tạo tải, app và CSDL dùng chung CPU, và mạng của Docker Desktop thêm độ trễ.

| Cách sửa | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi lần sửa | Xác nhận p50 / p95 | Lan truyền p50 / p95 / p99 |
|---|---|---|---|---|---|
| put (GET rồi PUT cả sơ đồ) | 19,8 | 39,4% | 79,7 KB / 128,4 KB | 29 / 130 ms | 437 / 1.032 / 1.228 ms |
| patch (PATCH + STOMP) | 19,8 | 0% | 116 B / 7,3 KB | 20 / 37 ms | 20 / 37 / 50 ms |
| patch qua Nginx (`deploy/nginx/`) | 19,8 | 0% | 116 B / 7,4 KB | 18 / 39 ms | 18 / 40 / 56 ms |

- Hai cách nhận cùng một lịch sửa và đều theo kịp nhịp sửa (không bỏ lượt nào).
- Ở cách cũ, cứ 10 lần PUT thì 4 lần bị 409 dù không ai sửa phần tử của người khác. Mỗi lần sửa phải gửi trung bình 1,7 lần cả sơ đồ.
- Lan truyền của cách cũ là chu kỳ đọc lại (trung bình nửa giây). Với cách mới, lan truyền gần bằng thời gian một lần PATCH.
- Nhận 7,3 KB mỗi lần sửa ở cách mới là 20 phiên, mỗi phiên nhận một tin khoảng 370 byte.
- Mọi lần chạy đều đạt kiểm tra toàn vẹn:
  - version tăng đúng bằng số lần sửa xong;
  - không phiên nào hụt hay nhận sai thứ tự version;
  - không có lỗi WebSocket.

### Phiên Kaggle `b8`

Phiên [`20261213-044756-b8`](../../bench/results/20261213-044756-b8/report.md), Kaggle CPU (Intel Xeon 2,20 GHz, 4 vCPU), CPU 0-2 cho hệ thống được đo, CPU 3 cho k6. C7 = `v2.7.1` (put), C8 = `v2.8-b8` (patch, 1 instance, pool 12), C8x3 = `v2.8-b8` (patch, 3 instance sau Nginx, pool 4 mỗi instance, sự kiện qua Redis). Mỗi phép đo 2 lần lặp; trung vị (min-max).

| Người sửa | Cấu hình | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi lần sửa | Xác nhận p50 / p95 (ms) | Lan truyền p50 / p95 / p99 (ms) | QA-C1 |
|---|---|---|---|---|---|---|---|
| 20 | C7 put | 7,2 | 88,3% | 417 KB / 470 KB | 889 / 2.402 | 1.114 / 2.685 / 3.652 | không đạt |
| 20 | C8 patch | 19,9 | 0% | 117 B / 7,4 KB | 31 / 71 | 30 / 68 (52-85) / 103 | **đạt** |
| 20 | C8x3 patch | 19,9 | 0% | 117 B / 7,4 KB | 32 / 64 | 30 / 62 (56-69) / 92 | **đạt** |
| 50 | C7 put | 2,7 | 95,3% | 1.047 KB / 1.101 KB | 4.026 / 8.699 | 4.393 / 9.216 / 10.276 | không đạt |
| 50 | C8 patch | 47,9 (46,0-49,8) | 0% | 118 B / 18,5 KB | 186 / 667 | 140 / 538 (279-796) / 1.003 | không đạt |
| 50 | C8x3 patch | 48,9 | 0% | 118 B / 18,5 KB | 194 / 609 | 158 / 579 (518-640) / 878 | không đạt |

- **QA-C1 đạt ở 20 người sửa, mức kế hoạch đặt ra**, ở cả 1 và 3 instance: không có 409, lan truyền p95 62-68 ms, mỗi lần sửa gửi 117 byte thay vì cả sơ đồ.
- **Cách cũ không theo kịp nhịp sửa.** Ở 20 người sửa, 88% lần PUT bị 409 và chỉ 7,2 trong 20 lần sửa mỗi giây xong; 26% lần sửa hỏng sau 10 lần thử lại (0,88^10 ≈ 28%). Ở 50 người là 95% và 2,7 lần mỗi giây. Nút thắt là k6 (0,99-1,0 CPU để gửi và đọc 0,4-1 MB mỗi lần sửa), không phải server: CPU app 0,34-0,39 nhân, p95 server 6-15 ms. Một client thật không tốn ít hơn: mỗi lần sửa vẫn phải đọc và gửi lại cả sơ đồ vài lần.
- **50 người sửa một sơ đồ là trên trần của PATCH**, dù không có 409 và mọi lần sửa đều xong. Trong `pg_stat_statements`, `SELECT ... FOR UPDATE` chờ khóa trung bình 3,9-6,9 ms ở 20 người (C8) nhưng 62-121 ms ở 50 người (C8) và 160-190 ms (C8x3). Phần làm việc trong khóa không đổi: `UPDATE` cả nội dung 4,3-6,2 ms (khoảng 14 KB WAL mỗi lần), đọc `data` 1,4-2,4 ms, ghi nhật ký 0,3-0,5 ms, cộng phần áp thao tác, tính hash và các vòng đi về giữa app và CSDL. Mỗi lần sửa giữ khóa khoảng 20 ms, nên một sơ đồ 50 KB nhận được khoảng 50 lần sửa mỗi giây; 48-49 lần mỗi giây là đã sát trần, và hai lần lặp chênh nhau nhiều (lan truyền p95 279 và 796 ms ở C8), đúng kiểu hàng đợi gần bão hòa. 3 instance không nâng được trần vì mọi lần sửa vẫn xếp hàng trên cùng một dòng; mỗi lần sửa đang chờ khóa còn giữ một kết nối CSDL, nên với pool 4 mỗi instance có lúc tới 22 request phải chờ kết nối. k6 cũng dùng 0,93-0,94 CPU ở mức này.
- **Sự kiện sai thứ tự ở 3 instance (đã sửa ở `v2.8.1`).** k6 thấy 13, 83 và 100 version "hụt" ở ba trong bốn lần chạy C8x3 (khoảng 0,01% số lần giao), và mỗi version hụt đều tới sau đó: số lần sai thứ tự bằng đúng số version hụt, và server không bỏ sự kiện nào (`dropped` 0, `remote_failed` 0). Đó là sự kiện của instance này giao thẳng vượt sự kiện của instance khác đang đi qua Redis. Dữ liệu không sai (client bắt kịp qua `ops?since`, version tăng đúng bằng số lần sửa xong ở cả 12 lần chạy), nhưng mỗi lần như vậy là một request thừa và một khoảng client hiển thị trạng thái nhảy cóc. Bản sửa là bước sắp thứ tự ở mục 4; `CollaborationOrderingE2eTest` tái hiện lỗi trên máy dev và giữ cho nó không quay lại. Lượt đo cuối của pha 2 chạy lại W4 3 instance để đo bản sửa trên Kaggle.
- **W2 400 req/s không chậm đi vì hạ tầng cộng tác:** p95 97,4 (90,2-104,7) ms ở C7 và 48,9 (20,0-77,8) ms ở C8, cả hai cùng 0% lỗi. Ở cả hai cặp lần lặp chạy kề nhau C8 không chậm hơn C7. Máy ở phiên này nhiễu (lệnh Redis hết thời gian chờ ở hai lượt, iteration bị bỏ ở cả bốn), nên khoảng dao động rộng và số này không dùng để so với phiên khác. Migration V9 chạy 0,063 giây.
