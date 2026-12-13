# Luồng nghiệp vụ

Tài liệu này mô tả các luồng xử lý chính của DiagramIO. Xem [kiến trúc pha 2](pha-2/kien-truc.md) để biết các thành phần tham gia, và [openapi.yaml](openapi.yaml) để xem hợp đồng API đầy đủ.

1. [Xác thực một request](#1-xác-thực-một-request)
2. [Phân quyền theo Caller](#2-phân-quyền-theo-caller)
3. [Làm mới token (rotation)](#3-làm-mới-token-rotation)
4. [Cập nhật sơ đồ (optimistic locking)](#4-cập-nhật-sơ-đồ-optimistic-locking)
5. [Lưu phiên bản (snapshot)](#5-lưu-phiên-bản-snapshot)
6. [Khôi phục phiên bản](#6-khôi-phục-phiên-bản)
7. [Vòng đời link chia sẻ](#7-vòng-đời-link-chia-sẻ)
8. [Xuất sơ đồ qua hàng đợi](#8-xuất-sơ-đồ-qua-hàng-đợi)
9. [Đọc sơ đồ có cache và ETag](#9-đọc-sơ-đồ-có-cache-và-etag)
10. [Cập nhật sơ đồ và đồng bộ cache](#10-cập-nhật-sơ-đồ-và-đồng-bộ-cache)
11. [Đăng nhập khi có giới hạn tần suất](#11-đăng-nhập-khi-có-giới-hạn-tần-suất)
12. [Cộng tác theo thao tác](#12-cộng-tác-theo-thao-tác)

Trong các sơ đồ draw.io, ô xanh lá là điểm bắt đầu hoặc kết thúc thành công, ô xanh dương là bước xử lý, hình thoi vàng là điều kiện và ô đỏ là kết thúc bằng lỗi. Các file gốc nằm trong [diagrams](diagrams). Sơ đồ trình tự dùng Mermaid ngay trong tài liệu. Các đường dẫn viết gọn, bỏ tiền tố `/api/v1`. Phản hồi lỗi thông thường có các trường `timestamp`, `status`, `error`, `message` và `path`.

| Mã | Khi nào |
|---|---|
| 400 | Dữ liệu gửi lên sai: thiếu trường, sai định dạng, `data` sai cấu trúc, `size` lớn hơn 100 |
| 401 | Chưa xác thực: không có JWT hoặc token chia sẻ hợp lệ, sai email/mật khẩu, refresh token không dùng được; bị từ chối trên một sơ đồ khi không có tài khoản lẫn link của sơ đồ đó |
| 403 | Đã biết người gọi là ai (có tài khoản, hoặc có link của chính sơ đồ đó) nhưng không đủ quyền với sơ đồ |
| 404 | Không tìm thấy sơ đồ, phiên bản, link, hoặc token chia sẻ đã bị thu hồi |
| 409 | Xung đột: version sơ đồ đã thay đổi (PUT), `baseVersion` của PATCH lớn hơn version hiện tại, email hoặc username đã tồn tại, tải file xuất khi job chưa xong hoặc đã lỗi |
| 410 | Không bắt kịp được bằng nhật ký thao tác (`ops?since=`): có version do PUT hay khôi phục tạo ra, lô đã bị xóa khỏi nhật ký, hoặc quá nhiều; client tải lại sơ đồ |
| 413 | Body lớn hơn giới hạn HTTP (mặc định 4 MB), bị chặn trước khi xác thực hoặc phân tích JSON |
| 429 | Quá giới hạn tần suất: quá nhiều lần đăng nhập, đăng ký hay refresh token từ một địa chỉ, quá nhiều lần đăng nhập sai với một email, hoặc quá nhiều job xuất chưa xong; kèm `Retry-After` (số giây nên chờ) |
| 503 | Tạm thời không phục vụ được một cách an toàn: quá nhiều phép băm mật khẩu đang chạy cùng lúc, hoặc không đổi được link chia sẻ vì cache dùng chung không phản hồi; kèm `Retry-After`, dữ liệu giữ nguyên |

---

## 1. Xác thực một request

Endpoint: áp dụng cho mọi endpoint.

Mỗi request đi qua hai filter trước khi tới controller: filter JWT, sau đó là filter `X-Share-Token`. Hai filter này không tự chặn request. Thiếu hoặc sai token thì chỉ không xác định được người gọi, còn việc trả 401 do `SecurityConfig` quyết định. Kết quả cuối cùng là một `Caller`, gồm `userId` nếu đã đăng nhập và sơ đồ cùng quyền của link chia sẻ nếu có.

![Xác thực một request](diagrams/1-xac-thuc-request.drawio.svg)

- JWT hợp lệ là JWT có chữ ký đúng và chưa hết hạn. "Có token chia sẻ" nghĩa là request có header `X-Share-Token` và token đó vẫn còn trong bảng `diagram_shares`. Kết quả tra token được cache (khóa là SHA-256 của token, [ADR-0004](adr/0004-cache-token-chia-se.md)) nhưng thu hồi và đổi quyền vẫn có hiệu lực ngay từ request tiếp theo, ở mọi instance.
- Trước cả hai filter, body lớn hơn 4 MB bị từ chối với 413 mà không đọc (không thì một body vài chục MB bị parse hết rồi mới bị từ chối, vài request như vậy làm app hết bộ nhớ).
- Đăng nhập, đăng ký, refresh token còn qua giới hạn tần suất theo địa chỉ client, cũng trước filter JWT ([ADR-0007](adr/0007-bao-ve-dang-nhap.md)): mặc định 20 lần mỗi phút cho đăng nhập và đăng ký cộng lại (cả hai đều tốn một phép băm mật khẩu), 60 lần mỗi phút cho refresh token. Vượt thì 429 ngay, không tốn phép băm hay truy vấn nào. Địa chỉ client là địa chỉ của kết nối, hoặc giá trị `X-Forwarded-For` nếu kết nối đến từ proxy tin cậy (Nginx); header đó từ client khác bị bỏ qua.
- Đăng nhập sai liên tiếp với một email bị giới hạn: sau 5 lần sai thì chỉ được thử một lần mỗi 3 phút (đầy lại sau 15 phút), kể cả với mật khẩu đúng và từ địa chỉ khác; đăng nhập đúng xóa số lần sai. Email chưa đăng ký cũng bị đếm như vậy, để 429 không cho biết email nào đã đăng ký.
- Phép băm mật khẩu (đăng nhập, đăng ký, đổi mật khẩu) có trần số lần chạy cùng lúc: request vượt trần chờ tối đa 1 giây rồi nhận 503, để một đợt đăng nhập dồn dập không chiếm hết CPU của các endpoint khác. Lần đăng nhập bị 503 không bị tính là sai.
- Endpoint công khai gồm đăng ký, đăng nhập, refresh token, `/health`, `/shares/{token}`, Swagger, `GET /diagrams/public` và `GET /diagrams/{id}`. Với `GET /diagrams/{id}`, người chưa đăng nhập vẫn vào được controller, sau đó service mới quyết định có cho xem hay không.
- Bước "Đủ quyền, dữ liệu đúng?" là phần kiểm tra trong service: dữ liệu gửi lên có đúng định dạng (400), quyền theo `Caller` qua `DiagramAccess` (mục 2, không đủ thì 403, hoặc 401 nếu người gọi không có tài khoản lẫn link của sơ đồ), sơ đồ có tồn tại (404), version có khớp (409). Các mục sau mô tả chi tiết phần này cho từng luồng.
- Người đã đăng nhập mà vẫn gửi `X-Share-Token` thì hai thông tin được gộp lại. Nhờ vậy chủ sơ đồ mở link của chính mình vẫn giữ quyền chủ, và người sửa có đăng nhập vẫn được ghi vào `updated_by`.

## 2. Phân quyền theo Caller

Endpoint: các endpoint thao tác trên một sơ đồ.

Toàn bộ luật quyền nằm trong `domain/access/Caller` (`canView`, `canViewHistory`, `canEdit`, `canManage`, `canExport`). Service không gọi trực tiếp các hàm này mà gọi `DiagramAccess` với mức quyền cần (`VIEW`, `VIEW_HISTORY`, `EDIT`, `MANAGE`, `EXPORT`), nên không cần biết người gọi dùng JWT hay link chia sẻ, và mọi module trả cùng mã lỗi 404/401/403. Kiểm tra quyền chỉ đọc chủ, cờ công khai và version của sơ đồ, không đọc `data`.

![Phân quyền theo Caller](diagrams/2-phan-quyen.drawio.svg)

- Chỉ chủ mới đổi được `isPublic`, xóa sơ đồ và quản lý link. Người có link edit sửa được nội dung nhưng không làm được ba việc này.
- Ô "Lỗi 403" là trường hợp đã biết người gọi nhưng không đủ quyền. Nếu endpoint bắt buộc đăng nhập mà người gọi chưa xác thực thì trả 401 ngay từ bước xác thực (mục 1).
- Sơ đồ công khai không mở lịch sử phiên bản cho người ngoài. Chủ sơ đồ có thể đã xóa thông tin nhạy cảm trước khi công khai, nhưng các snapshot cũ vẫn còn giữ thông tin đó.
- Link của sơ đồ A không có tác dụng gì với sơ đồ B.
- `EXPORT` (xuất sơ đồ, mục 8) là xem được sơ đồ **và** có tài khoản hoặc link của chính sơ đồ đó: khách xem được sơ đồ công khai nhưng xuất thì nhận 401, vì mỗi lần xuất tạo một việc nặng và chép cả nội dung sơ đồ vào CSDL.

## 3. Làm mới token (rotation)

Endpoint: `POST /auth/refresh-token`.

Access token chỉ có hạn 15 phút. Refresh token có hạn 7 ngày nhưng chỉ dùng được một lần: mỗi lần làm mới, token cũ bị thu hồi và người dùng nhận token mới. DB chỉ lưu SHA-256 của refresh token, nên dù DB bị lộ thì cũng không dùng được các token này.

![Làm mới token](diagrams/3-lam-moi-token.drawio.svg)

- Khi xoay token, việc thu hồi token cũ và lưu token mới nằm trong cùng một transaction. Nếu lưu token mới thất bại, việc thu hồi token cũ cũng rollback.
- "Token còn dùng được" nghĩa là SHA-256 của token có trong bảng `refresh_tokens`, chưa bị thu hồi và chưa hết hạn.
- Refresh token mới là chuỗi ngẫu nhiên 32 byte, DB chỉ lưu bản băm cùng hạn 7 ngày.
- Mỗi lần đăng nhập mở một "họ" refresh token (`family_id`); token sinh ra từ các lần làm mới nối tiếp thuộc cùng họ, tức là cùng một phiên đăng nhập.
- Gửi lại một refresh token đã thu hồi (đã dùng để làm mới, hoặc đã đăng xuất) nhận 401, và **mọi token còn dùng được của cùng họ bị thu hồi**, kể cả token mới nhất trong tay người dùng thật: có hai bên cùng cầm một token, server không biết bên nào là chủ, nên kết thúc cả phiên ([ADR-0007](adr/0007-bao-ve-dang-nhap.md), theo OAuth 2.0 Security BCP). Người dùng đăng nhập lại; kẻ gian mất token đã đánh cắp. Việc thu hồi họ được commit trước khi trả 401.
- Hai request đồng thời cùng một token: câu `UPDATE ... WHERE NOT revoked` chỉ cho một request thắng, request thua cũng thu hồi cả họ như trên. Client nên chỉ làm mới một lần tại một thời điểm (ví dụ nhiều tab dùng chung một lần làm mới).
- Đăng xuất (`POST /auth/logout`) thu hồi cả họ của token được gửi lên: phiên đăng nhập đó kết thúc, phiên trên thiết bị khác không bị ảnh hưởng. Access token đã cấp vẫn dùng được tới khi hết hạn (15 phút).
- Trước mọi bước, giới hạn tần suất theo địa chỉ client (mục 1) có thể trả 429.

## 4. Cập nhật sơ đồ (optimistic locking)

Endpoint: `PUT /diagrams/{id}`.

Nhiều người có thể sửa cùng một sơ đồ. Vì vậy client phải gửi kèm `version` mà mình đang thấy. Nếu người khác đã lưu trước đó (version đã tăng), server từ chối thay vì ghi đè lên thay đổi của họ.

![Cập nhật sơ đồ](diagrams/4-cap-nhat-so-do.drawio.svg)

- "Hợp lệ" gồm hai việc: đã xác thực bằng JWT hoặc `X-Share-Token` (không thì 401), và body đúng: `title` không rỗng, `diagramType` là UML hoặc ERD, có `version` và `data` (không thì 400).
- "Được sửa" gồm sơ đồ có tồn tại (không thì 404) và quyền `EDIT`, tức là chủ hoặc người có link edit (không thì 403). "Đúng version" là `version` gửi lên bằng `version` trong DB.
- `data` phải là object có mảng `nodes` và `edges`, tối đa 2 MB.
- Khi lưu, chỉ chủ đổi được `isPublic`; người sửa qua link gửi giá trị khác thì vẫn giữ giá trị đang có trong DB (câu ghi không chạm cột này). `updatedBy` là người đăng nhập, để NULL nếu sửa qua link mà không đăng nhập.
- Có hai lớp chống ghi đè. Bước kiểm tra trong code chỉ từ chối ngay (409, không ghi) khi `version` gửi lên **nhỏ hơn** version đọc được lúc kiểm tra quyền. Version đó có thể lấy từ cache nên có thể chậm hơn DB, nhưng không bao giờ đi trước DB. Quyết định cuối cùng là chính câu ghi, một lệnh `UPDATE ... WHERE id = ? AND version = ?` (B1). Nó bắt được hai trường hợp: hai request cùng qua bước kiểm tra gần như cùng lúc, và cache chậm hơn DB. Câu `UPDATE` không khớp dòng nào thì trả 409 kèm version hiện tại trong DB, không cần transaction hay khóa.
- Sau khi ghi, trạng thái mới được ghi vào cache, chỉ khi version mới hơn bản đang có ([ADR-0003](adr/0003-cache-hai-tang-etag.md)). Response có `ETag: W/"<version>"`; client mở lại sơ đồ với `If-None-Match` thì nhận 304 nếu chưa ai sửa (quyền vẫn được kiểm tra trước).
- Khi nhận 409, client tải lại sơ đồ bằng `GET` để lấy version mới rồi sửa lại.

## 5. Lưu phiên bản (snapshot)

Endpoint: `POST /diagrams/{id}/versions`.

Snapshot là bản chụp cố định của `data` tại thời điểm lưu, được đánh số 1, 2, 3... riêng cho từng sơ đồ. Luồng này phải xử lý trường hợp nhiều người lưu cùng lúc, đồng thời bảo đảm bản chụp đúng là nội dung người lưu đang thấy.

![Lưu phiên bản](diagrams/5-luu-phien-ban.drawio.svg)

- "Ghi chú hợp lệ" là `note` không quá 255 ký tự. "Được sửa" giống mục 4. "Đúng version" chỉ được kiểm tra khi client có gửi `version`.
- Từ bước khóa dòng tới bước lưu snapshot chạy trong một transaction. Dòng sơ đồ bị khóa bằng `SELECT ... FOR UPDATE` nên các request lưu cùng lúc trên cùng sơ đồ phải xếp hàng, không ai lấy trùng số thứ tự. Ràng buộc `UNIQUE (diagram_id, version_number)` là lớp bảo vệ cuối cùng, nếu vẫn trùng thì trả 409.
- Trường `version` gửi kèm giúp tránh tình huống: An vừa `PUT` xong, Bình sửa chen vào, rồi request lưu của An lại chụp nhầm nội dung của Bình. Việc so version diễn ra sau khi đã khóa, nên không ai chen vào được giữa lúc so và lúc chụp.
- Snapshot lưu `data` hiện tại, ghi chú và `createdBy` (để NULL nếu tạo qua link mà không đăng nhập). `data` được chép ngay trong CSDL bằng một câu `INSERT ... SELECT` (cả số thứ tự cũng tính trong câu đó), không đi qua app.
- Từ B7 ([ADR-0009](adr/0009-luu-phien-ban-theo-noi-dung.md)), mỗi nội dung khác nhau của một sơ đồ chỉ được lưu một lần (bảng `diagram_contents`, khóa là sơ đồ và SHA-256 của nội dung); phiên bản chỉ giữ hash. Lưu một nội dung sơ đồ đã có (chưa sửa gì từ lần lưu trước, hay vừa khôi phục) chỉ thêm một dòng phiên bản nhỏ. Hash do app tính mỗi lần ghi sơ đồ, nên snapshot không phải băm `data`. Người dùng không thấy khác biệt nào: mỗi phiên bản vẫn có số thứ tự, ghi chú và nội dung riêng.

## 6. Khôi phục phiên bản

Endpoint: `POST /diagrams/{id}/versions/{version_id}/restore`.

Khôi phục là chép `data` của một snapshot cũ vào sơ đồ hiện tại. Theo đặc tả, trạng thái hiện tại phải được tự động sao lưu trước, để nếu khôi phục nhầm thì vẫn lấy lại được.

![Khôi phục phiên bản](diagrams/6-khoi-phuc-phien-ban.drawio.svg)

- "Được sửa" giống mục 4. "Phiên bản hợp lệ" là phiên bản tồn tại và thuộc đúng sơ đồ này.
- Toàn bộ luồng chạy trong một transaction. Bản sao lưu được tạo trước rồi mới ghi đè, nên không bao giờ có lúc sơ đồ đã bị ghi đè mà chưa có bản sao lưu. Bản sao lưu có ghi chú `Auto backup before restoring version N`.
- Chỉ phần `data` được khôi phục; tiêu đề, loại sơ đồ và `isPublic` giữ nguyên. Các snapshot cũ không bị sửa hay xóa.
- Cả bản sao lưu lẫn việc ghi đè đều chép `data` ngay trong CSDL (`INSERT ... SELECT`, `UPDATE ... FROM`); `data` chỉ đi lên app một lần để trả response. Trạng thái hiện tại thường vừa được lưu thành phiên bản, nên bản sao lưu thường không tốn thêm một bản sao nội dung nào (B7).
- Response trả về cả sơ đồ sau khi khôi phục và snapshot sao lưu vừa tạo.

## 7. Vòng đời link chia sẻ

Endpoint: `POST /diagrams/{id}/shares` (tạo link), `GET /shares/{token}` (mở link), `PATCH` và `DELETE /diagrams/{id}/shares/{share_id}` (đổi quyền, thu hồi).

Chia sẻ hoạt động giống Google Docs: chủ sơ đồ tạo link với quyền view hoặc edit, ai có link thì dùng được, không bắt buộc đăng nhập.

![Vòng đời link chia sẻ](diagrams/7-link-chia-se.drawio.svg)

- Token là chuỗi ngẫu nhiên 24 byte (48 ký tự hex), `role` là `view` hoặc `edit`.
- `shareUrl` được tạo từ địa chỉ server đang nhận request (localhost, Docker hay máy chủ thật) và trỏ tới `GET /shares/{token}`, vì pha 1 chưa có frontend.
- Thu hồi xóa hẳn link, nên từ request sau mở link sẽ nhận 404 và header `X-Share-Token` bị bỏ qua. Điều này giữ nguyên khi có cache token và khi chạy nhiều instance: trước khi thu hồi hay đổi quyền, link được đánh dấu "đang đổi" trên cache dùng chung; nếu không đánh dấu được (Redis lỗi) thì thao tác trả 503 và link giữ nguyên, thay vì báo đã thu hồi trong khi instance khác còn cho token đi qua.
- Người dùng link mà không đăng nhập thì `updated_by` và `created_by` để NULL. Những người dùng chung một link có cùng danh tính chia sẻ.
- Chỉ chủ sơ đồ quản lý được link. Các endpoint `/shares` cần tài khoản, nên người chỉ cầm link (kể cả link edit) nhận 401; người đăng nhập nhưng không phải chủ nhận 403.

## 8. Xuất sơ đồ qua hàng đợi

Endpoint: `POST /diagrams/{id}/exports` (yêu cầu), `GET /exports/{jobId}` (trạng thái), `GET /exports/{jobId}/file` (tải file).

Vẽ một sơ đồ lớn thành PNG hay PDF tốn từ vài trăm ms tới vài giây CPU. Nếu vẽ ngay trong request thì luồng xử lý request bị giữ suốt lúc vẽ và mọi request khác chậm theo. Vì vậy API chỉ ghi yêu cầu vào hàng đợi rồi trả ngay; một tiến trình worker riêng vẽ và lưu file ([ADR-0008](adr/0008-xuat-so-do-bat-dong-bo.md)).

```mermaid
sequenceDiagram
    participant C as Client
    participant A as API
    participant DB as PostgreSQL
    participant W as Worker
    C->>A: POST /diagrams/{id}/exports {format: png}
    A->>DB: kiểm tra quyền EXPORT, đếm job chưa xong
    A->>DB: INSERT export_jobs ... SELECT title, version, data FROM diagrams
    A-->>C: 202, Location: /exports/{jobId}, Retry-After: 1
    DB-->>W: NOTIFY export_jobs (hoặc worker tự hỏi lại sau 1 giây)
    W->>DB: lấy job: UPDATE ... SET status = running, locked_until = now() + 60 s (FOR UPDATE SKIP LOCKED)
    W->>W: vẽ PNG (không giữ kết nối hay khóa nào)
    W->>DB: lưu file, status = done (chỉ khi vẫn là lần thử của mình)
    C->>A: GET /exports/{jobId}
    A-->>C: 200 {status: done, downloadUrl}
    C->>A: GET /exports/{jobId}/file
    A-->>C: 200 image/png
```

- `format` là `svg`, `png`, `pdf` hoặc `json` (sai thì 400). Quyền là `EXPORT` (mục 2): không có tài khoản lẫn link của sơ đồ thì 401, có mà không xem được sơ đồ thì 403, sơ đồ không có thì 404.
- Mỗi người có tối đa 5 job chưa xong (người chỉ cầm link: tính theo sơ đồ); quá thì 429 kèm `Retry-After`.
- Job chép tên, version và nội dung sơ đồ ngay trong CSDL lúc yêu cầu, nên file đúng nội dung lúc đó (`renderedVersion`) dù sơ đồ bị sửa ngay sau; nội dung không đi qua app.
- Client hỏi trạng thái theo `Retry-After`. `status` đi từ `queued` sang `running` rồi `done` (kèm `downloadUrl`) hoặc `failed` (kèm `error`). Tải file khi chưa xong hoặc đã lỗi thì 409. Mỗi lần hỏi trạng thái hay tải file đều kiểm tra lại quyền: link bị thu hồi hay sơ đồ thôi công khai thì job cũ cũng không đọc được nữa.
- Nhiều worker cùng lấy việc mà không bao giờ trùng job (`FOR UPDATE SKIP LOCKED`). Worker chết giữa lúc vẽ thì job ở lại `running` tới hết hạn giữ việc (60 giây), rồi worker khác lấy lại; kết quả muộn của worker cũ (nếu nó chỉ chậm chứ chưa chết) bị bỏ vì số lần thử đã khác. Vẽ lỗi thì thử lại, tối đa 3 lần, rồi `failed`.
- File được giữ 24 giờ rồi bị dọn cùng job; xóa sơ đồ xóa luôn các job của nó.
- Bản đồng bộ `GET /diagrams/{id}/export?format=png` vẽ ngay trong request; chỉ có khi server chạy `diagramio.export.mode=sync`, dùng để đo so sánh với bản hàng đợi. Ở mỗi chế độ, các endpoint của chế độ kia trả 404.

## 9. Đọc sơ đồ có cache và ETag

Endpoint `GET /diagrams/{id}`. Client có thể gửi lại ETag của bản đang giữ bằng `If-None-Match`. Với yêu cầu có điều kiện, API đọc thông tin kiểm tra quyền và version trước. Nhánh 304 kết thúc mà không nạp `data`. [ADR-0003](adr/0003-cache-hai-tang-etag.md)

```mermaid
sequenceDiagram
    participant C as Client
    participant A as API và DiagramAccess
    participant L1 as Caffeine L1
    participant L2 as Redis L2
    participant DB as PostgreSQL
    C->>A: GET /diagrams/{id} với If-None-Match
    A->>L1: tra thông tin quyền và version
    alt Trượt L1
        A->>L2: đọc metadata của bản ghi cache
        opt Trượt L2 hoặc Redis không dùng được
            A->>DB: SELECT thông tin quyền và version
        end
    end
    A->>A: kiểm tra quyền VIEW
    alt Không tồn tại hoặc thiếu quyền
        A-->>C: 404, 401 hoặc 403
    else ETag khớp
        A-->>C: 304, ETag, body rỗng
    else ETag khác
        A->>A: tải sơ đồ và kiểm tra VIEW trên bản trả về
        Note over A,DB: Tra toàn bộ sơ đồ theo thứ tự L1, L2 rồi CSDL
        A-->>C: 200, ETag và nội dung
    end
```

- Sơ đồ minh họa cache `two-level`. Chế độ `local` dùng L1, `redis` dùng L2 và `none` đọc trực tiếp CSDL.
- Khi request thiếu `If-None-Match`, API đi thẳng vào bước tải sơ đồ và kiểm tra `VIEW` trên bản trả về. Response 200 có ETag theo version dạng `W/"3"` để client dùng cho lần đọc sau.

## 10. Cập nhật sơ đồ và đồng bộ cache

Endpoint `PUT /diagrams/{id}`. Sau khi kiểm tra `EDIT`, câu cập nhật có điều kiện là nơi quyết định request có được ghi hay không. Sơ đồ dưới đây mô tả thêm cách kết quả ghi được chuyển tới cache ở chế độ `two-level`. [ADR-0002](adr/0002-toi-uu-truy-cap-du-lieu.md) · [ADR-0003](adr/0003-cache-hai-tang-etag.md) · [ADR-0009](adr/0009-luu-phien-ban-theo-noi-dung.md)

```mermaid
sequenceDiagram
    participant A as API và DiagramService
    participant R as CachingDiagramRepository
    participant DB as PostgreSQL
    participant L1 as L1 trên instance ghi
    participant L2 as Redis
    participant B as L1 trên instance khác
    A->>A: kiểm tra EDIT và từ chối sớm nếu version gửi lên thấp hơn
    A->>R: updateIfVersion với version client gửi
    R->>DB: UPDATE theo id và version, ghi data cùng content_hash
    alt Ghi thành công
        DB-->>R: trạng thái đã ghi với version mới
        Note over R,L2: Từ đây là các bước sau commit
        R->>L1: nâng sàn version, chỉ ghi bằng putIfNewer
        R->>L2: ghi bản mới hoặc đánh dấu sàn, phát tin qua pub/sub
        L2-->>B: báo id sơ đồ và version
        B->>B: nâng sàn trước khi bỏ bản cũ
        R-->>A: trả trạng thái mới để gửi 200 và ETag
    else Câu ghi không khớp dòng nào
        R->>DB: đọc lại thông tin quyền và version để đồng bộ cache
        R->>R: nâng sàn theo version đã biết hoặc ghi dấu đã xóa
        R-->>A: báo không cập nhật, service trả 409 hoặc 404 nếu đã xóa
    end
```

- Sàn version ngăn một lần đọc chậm nạp lại bản đã biết là cũ. Với sơ đồ vượt ngưỡng dung lượng cache, chỉ nâng sàn và loại bản cũ. Tin pub/sub mang version để các instance khác loại bản cũ khỏi L1. Các lần đọc tiếp theo nạp lại qua cache hoặc CSDL theo mục 9.
- Với người sửa qua link, câu ghi giữ nguyên quyền công khai hiện có trong CSDL. Hash nội dung đi cùng lần ghi `data` để snapshot sau đó dùng lại đúng nội dung đã lưu.

## 11. Đăng nhập khi có giới hạn tần suất

Endpoint `POST /auth/login`. Kiểm tra theo địa chỉ diễn ra trước filter JWT và trước khi truy vấn tài khoản. Kiểm tra theo email diễn ra trong `AuthService`, dùng SHA-256 của email chuẩn hóa làm khóa. [ADR-0007](adr/0007-bao-ve-dang-nhap.md)

```mermaid
sequenceDiagram
    participant C as Client
    participant F as RateLimitFilter
    participant A as AuthService
    participant L as RateLimiter
    participant DB as PostgreSQL
    participant B as BoundedPasswordHasher
    C->>F: POST /auth/login
    F->>L: lấy lượt theo địa chỉ client
    alt Hết lượt theo địa chỉ
        F-->>C: 429 và Retry-After
    else Còn lượt
        F->>A: đi tiếp qua chuỗi bảo mật và controller
        A->>L: lấy lượt theo email đã băm
        alt Hết lượt theo email
            A-->>C: 429 và Retry-After
        else Còn lượt
            A->>DB: tra tài khoản theo email chuẩn hóa
            opt Tìm thấy tài khoản
                A->>B: kiểm tra mật khẩu sau khi lấy được chỗ băm
            end
            alt Hết thời gian chờ chỗ băm
                A->>L: trả lại lượt theo email
                A-->>C: 503 và Retry-After
            else Email không tồn tại hoặc mật khẩu sai
                A-->>C: 401 với cùng thông báo
            else Mật khẩu đúng
                A->>L: đặt lại bộ đếm lỗi theo email
                A->>DB: lưu hash của refresh token trong họ mới
                A-->>C: 200 với cặp access token và refresh token
            end
        end
    end
```

- Địa chỉ client đã được xử lý bởi `TrustedProxyHeaderFilter`; header chuyển tiếp chỉ có hiệu lực từ proxy tin cậy. Đăng nhập và đăng ký dùng chung giới hạn theo địa chỉ, còn refresh dùng bộ đếm riêng.
- Email chưa đăng ký vẫn mất một lượt, giống mật khẩu sai. Nếu truy vấn hoặc kiểm tra mật khẩu không thực hiện được, service hoàn lại lượt theo email.
- Khi có Redis, các instance dùng chung bộ giới hạn. Nếu Redis không dùng được, mỗi instance vẫn áp dụng giới hạn trong JVM và vẫn giữ trần số phép băm chạy cùng lúc.

## 12. Cộng tác theo thao tác

Endpoint: `PATCH /diagrams/{id}/content` (sửa), `GET /diagrams/{id}/ops?since=` (bắt kịp), WebSocket STOMP tại `/ws` (theo dõi).

Thay vì PUT cả sơ đồ, client gửi một lô thao tác trên từng phần tử. Server là nơi duy nhất quyết định thứ tự: các PATCH cùng sơ đồ xếp hàng sau khóa dòng, mỗi lần áp lên bản mới nhất. Hai người sửa hai phần tử khác nhau vì vậy không bao giờ nhận 409 ([ADR-0010](adr/0010-cong-tac-theo-thao-tac.md)).

```mermaid
sequenceDiagram
    participant A as Người sửa
    participant B as Người xem
    participant S as API (instance 1)
    participant T as API (instance 2)
    participant DB as PostgreSQL
    participant R as Redis
    B->>T: CONNECT (JWT hoặc X-Share-Token)
    T-->>B: CONNECTED
    B->>T: SUBSCRIBE /topic/diagrams/{id}, receipt
    T->>DB: kiểm tra quyền VIEW
    T-->>B: RECEIPT (từ đây mọi sự kiện đều tới)
    A->>S: PATCH /diagrams/{id}/content {baseVersion: 41, ops}
    S->>DB: BEGIN; khóa dòng sơ đồ, kiểm tra quyền EDIT
    S->>DB: đọc nội dung mới nhất, áp lô
    S->>DB: UPDATE diagrams (version 42); INSERT diagram_ops; COMMIT
    S-->>A: 200 {version: 42, applied, rejected}
    S->>R: publish sự kiện (sau commit)
    R-->>T: sự kiện
    T-->>B: MESSAGE {type: ops, version: 42, ops}
```

- **Lô thao tác.**
  - Có sáu thao tác: `node.add`, `node.update`, `node.remove` và ba thao tác tương ứng cho `edge`. Một lô có 1 tới 1.000 thao tác, áp lần lượt; lô sai cú pháp thì 400.
  - Thao tác lên phần tử đã bị xóa hay không có thì chỉ thao tác đó bị từ chối (trả trong `rejected` kèm lý do), các thao tác khác vẫn được áp.
  - Xóa node thì xóa luôn các edge nối vào nó. `id` và đầu nối của edge không đổi được: muốn nối lại thì xóa rồi thêm edge mới.
  - Hai người sửa cùng một trường của một phần tử thì lần áp sau thắng.
- **Quyền và phiên bản.**
  - Quyền như PUT (`EDIT`): chủ sơ đồ, hoặc link quyền sửa.
  - `baseVersion` là version client đang thấy. Cũ hơn vẫn được áp; lớn hơn version hiện tại thì 409.
  - Không thao tác nào áp được thì không ghi gì, version giữ nguyên.
  - Nội dung sau khi áp vượt 2 MB thì 400.
- **Sự kiện.**
  - Người theo dõi nhận `ops` (kèm các thao tác, trừ lô lớn hơn 64 KB), `replaced` (PUT, khôi phục phiên bản: tải lại sơ đồ) hoặc `deleted`.
  - Version trong các sự kiện liên tiếp nhau. Client thấy hụt version thì gọi `GET /diagrams/{id}/ops?since=<version đang có>`; nhận 410 thì tải lại sơ đồ.
  - `clientId` gửi trong PATCH được trả lại trong sự kiện, để client nhận ra thay đổi của chính mình.
- **WebSocket.**
  - Xác thực trong khung CONNECT (không có thì ERROR 401). SUBSCRIBE chỉ nhận `/topic/diagrams/{id}` và cần quyền xem (404, 401, 403 như HTTP); tối đa 16 sơ đồ mỗi kết nối.
  - Client không gửi gì lên qua WebSocket (SEND bị từ chối): mọi lần sửa đi qua PATCH.
  - Khung bị từ chối nhận ERROR có header `status` (mã HTTP), rồi kết nối bị đóng.
- **Quyền của phiên mở lâu.**
  - Link bị thu hồi thì phiên dùng link đó bị đóng ngay (ERROR 401). Sơ đồ thôi công khai thì phiên của người khác chủ bị đóng (403). Link đổi từ sửa sang xem thì phiên vẫn mở.
  - Access token hết hạn thì phiên bị đóng; client nối lại bằng token mới.
  - Trước mỗi sự kiện, phiên kiểm tra quyền quá 5 giây được kiểm tra lại.
- **Nhiều instance.**
  - Sự kiện đi giữa các instance qua Redis pub/sub. Redis lỗi thì client ở instance khác lỡ sự kiện và tự bắt kịp bằng `ops?since=`.
  - Mỗi instance giao sự kiện của một sơ đồ theo thứ tự version, dù sự kiện của chính nó tới ngay còn của instance khác phải qua Redis: sự kiện tới sớm chờ version trước nó tối đa 100 ms (`diagramio.collab.reorder-wait`), quá hạn thì giao tiếp và client bắt kịp như trên.
  - Instance tắt thì đóng mọi phiên với mã 1001; client nối lại (qua Nginx sang instance khác) rồi bắt kịp.
- **Nhật ký thao tác.** Mỗi sơ đồ giữ 500 lô gần nhất trong `diagram_ops`. PUT và khôi phục không ghi nhật ký, nên bắt kịp qua version của chúng nhận 410.
