# Kết quả đo: 20261213-044756-b8

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C7: `v2.7.1` (commit `f26bb58f7b`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C8: `HEAD` (commit `b4ba29dbe6`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C8x3: `HEAD` (commit `b4ba29dbe6`), tham số `--diagramio.cache.mode=two-level`; 3 instance sau Nginx, mỗi instance heap 2048 MB, pool 4 kết nối
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

| Lần chạy | Vấn đề |
|---|---|
| `C7_w2_fixed400_r1` | 1148 iteration bị bỏ (thiếu VU sẵn sàng); 16 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C7_w4_closed20_r1` | k6 dùng tới 1.00 CPU (> 0.8): máy tạo tải có thể là nút thắt; 452 lần sửa hỏng trong pha đo (lỗi ngoài 409, hoặc PUT hết 10 lần thử lại; xem k6.log); 1806 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `C7_w4_closed20_r2` | k6 dùng tới 0.99 CPU (> 0.8): máy tạo tải có thể là nút thắt; 465 lần sửa hỏng trong pha đo (lỗi ngoài 409, hoặc PUT hết 10 lần thử lại; xem k6.log); 1829 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `C7_w4_closed50_r1` | k6 dùng tới 1.00 CPU (> 0.8): máy tạo tải có thể là nút thắt; 695 lần sửa hỏng trong pha đo (lỗi ngoài 409, hoặc PUT hết 10 lần thử lại; xem k6.log); 7794 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `C7_w4_closed50_r2` | k6 dùng tới 1.00 CPU (> 0.8): máy tạo tải có thể là nút thắt; 691 lần sửa hỏng trong pha đo (lỗi ngoài 409, hoặc PUT hết 10 lần thử lại; xem k6.log); 7812 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `C8_w2_fixed400_r2` | 3977 iteration bị bỏ (thiếu VU sẵn sàng); 34 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C8_w4_closed50_r1` | k6 dùng tới 0.97 CPU (> 0.8): máy tạo tải có thể là nút thắt; 21 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `C8_w4_closed50_r2` | k6 dùng tới 0.98 CPU (> 0.8): máy tạo tải có thể là nút thắt; 685 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `C8x3_w4_closed20_r1` | dòng sự kiện hụt 13 version, sai thứ tự 13 lần |
| `C8x3_w4_closed50_r1` | k6 dùng tới 0.98 CPU (> 0.8): máy tạo tải có thể là nút thắt; 228 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong; dòng sự kiện hụt 83 version, sai thứ tự 83 lần |
| `C8x3_w4_closed50_r2` | k6 dùng tới 0.96 CPU (> 0.8): máy tạo tải có thể là nút thắt; 109 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong; dòng sự kiện hụt 100 version, sai thứ tự 100 lần |

## W2

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C7 | 400 | 397 (397–398) | 5.9 (5.8–6.0) | 97.4 (90.2–104.7) | 316.6 (228.8–404.4) | 0.00% | 1.02 (0.99–1.05) | 0.55 (0.52–0.57) | 0.06 (0.06–0.06) | 0.16 (0.15–0.16) | 0.55 (0.53–0.57) | 7.69 (7.53–7.85) | 0.65 (0.64–0.65) | 1.9 (1.6–2.2) | L1 85%, L2 28%, token 80% | 3.1% (3.0–3.2) |
| C8 | 400 | 399 (398–400) | 5.1 (3.0–7.1) | 48.9 (20.0–77.8) | 154.2 (66.8–241.6) | 0.00% | 0.96 (0.82–1.09) | 0.53 (0.50–0.56) | 0.06 (0.05–0.06) | 0.15 (0.13–0.16) | 0.50 (0.45–0.55) | 6.41 (4.04–8.78) | 0.65 (0.64–0.66) | 1.9 (1.6–2.1) | L1 85%, L2 28%, token 80% | 3.0% (2.8–3.2) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C7 | 400 | 25.7 | 1.5 | 0 | 3.0/10 | 3.77 | 0.56 | 130.1 |
| C8 | 400 | 20.9 | 1.7 | 0 | 3.3/16 | 3.15 | 0.56 | 145.4 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C7 | C8 |
|---|---|---|
| put | 169.7 | 99.7 |
| restore | 135.5 | 65.4 |
| search_mine | 134.1 | 73.4 |
| list_public | 129.6 | 58.8 |
| share_create | 108.3 | 52.7 |
| snapshot | 104.0 | 61.2 |
| share_header | 93.8 | 40.4 |
| version_get | 90.7 | 40.3 |
| history | 88.7 | 40.2 |
| share_open | 88.2 | 40.5 |
| list_mine | 88.2 | 38.6 |
| open_owner | 85.3 | 38.0 |
| open_revisit | 77.9 | 32.4 |
| public_read | 72.1 | 40.7 |

![p95 w2](charts/fixed_w2.png)
![CPU w2](charts/cpu_w2.png)
![Thao tác w2](charts/ops_w2_400.png)

Câu SQL tốn thời gian nhất (`C7_w2_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 17.70 | 36% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 6.35 | 26% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), content_hash = $4, is_public = CASE WHEN $5 THEN $6 ELSE is_...` |
| 0.049 | 8.61 | 21% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.087 | 1.77 | 8% | `select … from diagrams WHERE id = $1` |
| 0.060 | 1.93 | 6% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.031 | 0.82 | 1% | `WITH d AS ( SELECT id, data, content_hash AS hash FROM diagrams WHERE id = $1 ), content AS ( INSERT INTO diagram_contents (diagram_id, h...` |

## W4

### Mô hình tải đóng (số VU cố định, không nghỉ)

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | VU | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C7 | 20 | 125 (125–125) | 87.6 (87.2–88.0) | 159.8 (156.5–163.0) | 203.7 (193.8–213.7) | 44.20% (44.14–44.26) | 0.39 (0.37–0.41) | 0.05 (0.05–0.05) | 0.03 (0.03–0.03) | 0.06 (0.06–0.06) | 0.99 (0.98–0.99) | 3.95 (3.74–4.16) | 0.08 (0.08–0.08) | 1.1 (1.1–1.1) | L1 100%, L2 100%, token 100% | 0.0% |
| C7 | 50 | 116 (115–117) | 327.4 (326.8–328.0) | 507.5 (504.8–510.1) | 637.2 (630.4–644.0) | 47.70% (47.68–47.71) | 0.34 (0.34–0.34) | 0.02 (0.02–0.02) | 0.02 (0.02–0.02) | 0.06 (0.06–0.06) | 0.99 (0.99–0.99) | 3.23 (3.14–3.31) | 0.03 (0.03–0.03) | 0.5 (0.5–0.5) | L1 100%, token 100% | 0.0% |
| C8 | 20 | 20 | 30.4 (26.4–34.4) | 69.4 (52.2–86.5) | 106.5 (76.4–136.5) | 0.00% | 0.36 (0.34–0.39) | 0.17 (0.16–0.18) | 0.03 (0.02–0.03) | 0.02 (0.02–0.03) | 0.21 (0.19–0.23) | 30.18 (25.15–35.21) | 4.00 (4.00–4.00) | 19.3 (19.3–19.3) | L1 100%, token 100% | 0.0% |
| C8 | 50 | 48 (46–50) | 178.0 (105.9–250.2) | 557.7 (322.1–793.3) | 812.0 (503.5–1120.5) | 0.00% | 0.65 (0.62–0.68) | 0.46 (0.45–0.48) | 0.05 (0.05–0.05) | 0.10 (0.10–0.10) | 0.94 (0.92–0.95) | 101.37 (58.53–144.22) | 4.00 (4.00–4.00) | 28.6 (28.5–28.6) | L1 100%, token 100% | 0.0% |
| C8x3 | 20 | 20 | 30.7 (28.8–32.6) | 62.5 (56.2–68.7) | 93.7 (89.2–98.1) | 0.00% | 0.56 (0.55–0.58) | 0.17 (0.16–0.17) | 0.03 (0.03–0.03) | 0.02 (0.02–0.02) | 0.21 (0.20–0.21) | 30.74 (28.55–32.93) | 4.01 (4.01–4.01) | 19.4 (19.3–19.5) | L1 35%, L2 100%, token 100% | 0.0% |
| C8x3 | 50 | 49 (49–49) | 189.8 (124.1–255.4) | 604.4 (536.2–672.5) | 910.4 (811.8–1008.9) | 0.00% | 1.07 (1.02–1.12) | 0.46 (0.43–0.49) | 0.05 (0.05–0.05) | 0.09 (0.09–0.10) | 0.93 (0.90–0.96) | 165.19 (125.07–205.30) | 4.00 (4.00–4.00) | 27.6 (26.4–28.7) | L1 34%, L2 100%, token 100% | 0.0% |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | VU | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C7 | 20 | 14.7 | 0.1 | 0 | 0.5/5 | 1.44 | 0.10 | 3.0 |
| C7 | 50 | 5.9 | 0.0 | 0 | 0.3/3 | 1.20 | 0.04 | 1.3 |
| C8 | 20 | 61.6 | 0.5 | 0 | 0.6/2 | 1.15 | 1.18 | 94.0 |
| C8 | 50 | 311.7 | 3.4 | 4 | 3.7/14 | 0.67 | 1.06 | 140.0 |
| C8x3 | 20 | 55.6 | 0.4 | 0 | 0.6/2 | 1.62 | 1.45 | 91.7 |
| C8x3 | 50 | 519.5 | 5.3 | 22 | 7.5/34 | 2.98 | 1.02 | 146.1 |

p95 theo thao tác ở mức 50 (ms, trung vị):

| Thao tác | C7 | C8 | C8x3 |
|---|---|---|---|
| put | 570.4 | – | – |
| get | 426.6 | – | – |
| patch | – | 557.7 | 604.4 |

![CPU w4](charts/cpu_w4.png)
![Thao tác w4](charts/ops_w4_50.png)

Câu SQL tốn thời gian nhất (`C7_w4_closed50_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.024 | 4.76 | 100% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), content_hash = $4, is_public = CASE WHEN $5 THEN $6 ELSE is_...` |
| 0.000 | 8.23 | 0% | `COPY ( SELECT c.relname, pg_total_relation_size ( c.oid ) AS total_bytes, pg_relation_size ( c.oid ) AS heap_bytes, COALESCE ( pg_total_r...` |
| 0.000 | 2.51 | 0% | `INSERT INTO diagrams (id, title, diagram_type, data, content_hash, version, is_public, owner_id, updated_by, created_at, updated_at) VALU...` |
| 0.001 | 0.07 | 0% | `select … from diagrams WHERE id = $1` |
| 0.000 | 1.80 | 0% | `insert into refresh_tokens (expires_at,family_id,revoked,token_hash,user_id,id) values ($1,$2,$3,$4,$5,$6)` |
| 0.000 | 0.92 | 0% | `INSERT INTO diagram_shares (id, diagram_id, share_token, role, created_at) VALUES ($1, $2, $3, $4, $5)` |

## Cộng tác (W4, B8)

Mỗi người sửa một node riêng của cùng một sơ đồ cỡ M, trung bình 1000 ms một lần (±50%, lịch sửa có seed 20261212, như nhau ở mọi cấu hình), mọi người dùng chung một link quyền sửa. **put** (cách trước B8): đọc sơ đồ mới nhất, đổi node của mình, PUT cả sơ đồ kèm version, 409 thì đọc lại và thử lại (tối đa 10 lần); người khác thấy thay đổi ở lần đọc kế tiếp của họ. **patch** (B8): một thao tác `node.update` qua `PATCH /diagrams/{id}/content`, thay đổi của người khác tới qua WebSocket STOMP (`/topic/diagrams/{id}`). Mỗi người có tối đa một lần sửa đang chạy: tới lượt mà lần trước chưa xong thì lượt đó bị bỏ.

Byte mỗi lần sửa: body client gửi để ghi (gồm lần thử lại) và body mọi client nhận để theo kịp (GET, response của lần ghi, tin WebSocket gửi tới mọi người theo dõi), chia cho số lần sửa xong. Xác nhận: từ lúc sửa tới khi server trả lời đã ghi (put: gồm GET và lần thử lại). Lan truyền: từ lúc sửa tới lúc một người khác thấy giá trị mới, mỗi cặp (lần sửa, người nhận) một mẫu. QA-C1: 409 dưới 0.1% số lần ghi và lan truyền p95 ≤ 200 ms. Trung vị (min–max) qua các lần lặp.

| Người sửa | Cấu hình | Cách sửa | Instance | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi lần sửa | Xác nhận p50 / p95 (ms) | Lan truyền p50 / p95 / p99 (ms) | QA-C1 |
|---|---|---|---|---|---|---|---|---|---|
| 20 | C7 | put | 1 | 7.2 (7.1–7.3) | 88.3% (88.2–88.5) | 417.0 KB (411.7–422.4) / 469.7 KB (464.0–475.4) | 889 (885–894) / 2402 (2393–2412) | 1114 (1113–1115) / 2685 (2680–2691) / 3652 (3194–4111) | không đạt |
| 20 | C8 | patch | 1 | 19.9 | 0.0% | 117 B / 7575 B (7574–7576) | 31 (27–35) / 71 (53–88) | 30 (26–34) / 68 (52–85) / 103 (74–132) | đạt |
| 20 | C8x3 | patch | 3 | 19.9 | 0.0% | 117 B / 7562 B (7562–7562) | 32 (30–33) / 64 (57–70) | 30 (29–32) / 62 (56–69) / 92 (87–97) | đạt |
| 50 | C7 | put | 1 | 2.7 (2.6–2.7) | 95.3% (95.2–95.3) | 1046.9 KB (1037.3–1056.4) / 1101.0 KB (1093.9–1108.1) | 4026 (4013–4039) / 8699 (8515–8883) | 4393 (4350–4436) / 9216 (9043–9388) / 10276 (9961–10591) | không đạt |
| 50 | C8 | patch | 1 | 47.9 (46.0–49.8) | 0.0% | 118 B (118–118) / 18.5 KB (18.5–18.5) | 186 (108–265) / 667 (337–996) | 140 (81–199) / 538 (279–796) / 1003 (456–1550) | không đạt |
| 50 | C8x3 | patch | 3 | 48.9 (48.6–49.3) | 0.0% | 118 B (118–118) / 18.5 KB (18.5–18.5) | 194 (126–261) / 609 (540–678) | 158 (100–216) / 579 (518–640) / 878 (785–971) | không đạt |

Phía server ở cùng các lần chạy (trung vị qua các lần lặp; CPU app là tổng các instance):

| Người sửa | Cấu hình | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | SQL/request | Transaction CSDL/request | Kết nối CSDL đang dùng | GC (ms/giây) |
|---|---|---|---|---|---|---|---|---|---|---|
| 20 | C7 | 0.39 (0.37–0.41) | 0.05 (0.05–0.05) | 0.03 (0.03–0.03) | 0.06 (0.06–0.06) | 0.99 (0.98–0.99) | 0.08 (0.08–0.08) | 0.10 (0.10–0.10) | 0.1 (0.0–0.1) | 1.44 (1.43–1.45) |
| 20 | C8 | 0.36 (0.34–0.39) | 0.17 (0.16–0.18) | 0.03 (0.02–0.03) | 0.02 (0.02–0.03) | 0.21 (0.19–0.23) | 4.00 (4.00–4.00) | 1.18 (1.16–1.20) | 0.5 (0.5–0.5) | 1.15 (1.01–1.30) |
| 20 | C8x3 | 0.56 (0.55–0.58) | 0.17 (0.16–0.17) | 0.03 (0.03–0.03) | 0.02 (0.02–0.02) | 0.21 (0.20–0.21) | 4.01 (4.01–4.01) | 1.45 (1.44–1.47) | 0.4 | 1.62 (1.58–1.66) |
| 50 | C7 | 0.34 (0.34–0.34) | 0.02 (0.02–0.02) | 0.02 (0.02–0.02) | 0.06 (0.06–0.06) | 0.99 (0.99–0.99) | 0.03 (0.03–0.03) | 0.04 (0.04–0.04) | 0.0 (0.0–0.1) | 1.20 (1.17–1.22) |
| 50 | C8 | 0.65 (0.62–0.68) | 0.46 (0.45–0.48) | 0.05 (0.05–0.05) | 0.10 (0.10–0.10) | 0.94 (0.92–0.95) | 4.00 (4.00–4.00) | 1.06 (1.05–1.07) | 3.4 (1.8–5.0) | 0.67 (0.66–0.67) |
| 50 | C8x3 | 1.07 (1.02–1.12) | 0.46 (0.43–0.49) | 0.05 (0.05–0.05) | 0.09 (0.09–0.10) | 0.93 (0.90–0.96) | 4.00 (4.00–4.00) | 1.02 (1.01–1.03) | 5.3 (4.1–6.5) | 2.98 (2.42–3.54) |

Toàn vẹn (cả lần chạy, mọi lần lặp): version của sơ đồ tăng đúng bằng số lần sửa xong, dòng sự kiện của mỗi phiên không hụt version và không sai thứ tự; lần chạy lệch được ghi ở phần kiểm tra tính hợp lệ.

9/12 lần chạy đạt mọi kiểm tra toàn vẹn.

Dòng sự kiện (cả lần chạy, cộng mọi phiên hoặc mọi instance, trung vị qua các lần lặp). Client: version hụt và lần sai thứ tự k6 thấy. Server (`diagramio.collab.events`): sự kiện tới sớm phải chờ version trước, version bị bỏ qua sau `reorder-wait`, sự kiện tới muộn hoặc trùng nên bị bỏ, sự kiện bỏ vì hàng đợi đầy, publish lên Redis lỗi. "–": bản đang đo chưa có bộ đếm đó (chờ, bỏ qua, tới muộn có từ v2.8.1).

| Người sửa | Cấu hình | Client: hụt / sai thứ tự | Server: chờ thứ tự | Bỏ qua sau khi chờ | Tới muộn hoặc trùng | Hàng đợi đầy | Publish Redis lỗi |
|---|---|---|---|---|---|---|---|
| 20 | C7 | 0 / 0 | – | – | – | – | – |
| 20 | C8 | 0 / 0 | – | – | – | 0 | 0 |
| 20 | C8x3 | 6 (0–13) / 6 (0–13) | – | – | – | 0 | 0 |
| 50 | C7 | 0 / 0 | – | – | – | – | – |
| 50 | C8 | 0 / 0 | – | – | – | 0 | 0 |
| 50 | C8x3 | 92 (83–100) / 92 (83–100) | – | – | – | 0 | 0 |

![W4](charts/collab_w4.png)

## Dung lượng phiên bản (B7, QA-ST1)

Dung lượng là phần tăng của `diagram_versions` cộng `diagram_contents` (gồm TOAST và index) từ ngay trước k6 tới sau khi app dừng; phiên bản, nội dung là số dòng thật sự thêm vào hai bảng đó (`pg_stat_user_tables`). Cột "so với C7" so byte cho mỗi phiên bản (W2, W3 chạy theo thời gian nên số phiên bản mỗi cấu hình hơi khác nhau). QA-ST1: WH thêm ít hơn C7 ít nhất 50% byte cho mỗi phiên bản. Trung vị (min–max) qua các lần lặp.

| Kịch bản | Cấu hình | Phiên bản thêm | Nội dung thêm | Tăng `diagram_versions` (MB) | Tăng `diagram_contents` (MB) | Tổng tăng (MB) | Trong đó TOAST (MB) | KB/phiên bản | So với C7 | QA-ST1 |
|---|---|---|---|---|---|---|---|---|---|---|
| W2 | C7 | 6316 (6237–6395) | 4417 (4296–4538) | 1.6 (1.6–1.6) | 36.2 (35.1–37.2) | 37.7 (36.6–38.9) | 32.0 (31.2–32.8) | 6.1 (6.0–6.2) | – | – |
| W2 | C8 | 6348 (6295–6402) | 4499 (4390–4608) | 1.6 (1.6–1.6) | 35.1 (33.8–36.4) | 36.7 (35.4–37.9) | 30.8 (29.7–31.9) | 5.9 (5.7–6.2) | -3% (-7–1) | – |

Migration trên CSDL mẫu: jar mới hơn chạy migration của nó một lần trên bản chép của CSDL mẫu chung (`bench/kaggle/migrate_template.sh`), thời gian khởi động gồm cả migration; bảng phiên bản là `diagram_versions` cộng `diagram_contents`, sau `VACUUM`.

- C8: Migrating schema "public" to version "9 - diagram ops"; Successfully applied 1 migration to schema "public", now at version v9 (execution time 00:00.063s); app sẵn sàng sau 20.7 s (gồm migration). Bảng phiên bản 633.4 MB → 633.4 MB, cả CSDL 1115.1 MB → 1115.1 MB.

