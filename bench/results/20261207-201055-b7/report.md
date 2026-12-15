# Kết quả đo: 20261207-201055-b7

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C6: `v2.6.1` (commit `e2f722fc0c`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C7: `HEAD` (commit `0a5cf4768a`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C7z: `HEAD` (commit `0a5cf4768a`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối; CSDL đặt `default_toast_compression=lz4`
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

| Lần chạy | Vấn đề |
|---|---|
| `C6_wh_closed16_r1` | k6 dùng tới 0.99 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C6_wh_closed16_r2` | k6 dùng tới 0.98 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C7_w2_fixed400_r2` | 1891 iteration bị bỏ (thiếu VU sẵn sàng); 30 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C7_wh_closed16_r1` | k6 dùng tới 0.99 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C7_wh_closed16_r2` | k6 dùng tới 0.99 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C7z_wh_closed16_r1` | k6 dùng tới 0.99 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C7z_wh_closed16_r2` | k6 dùng tới 0.99 CPU (> 0.8): máy tạo tải có thể là nút thắt |

## W2

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | 400 | 400 (399–400) | 2.8 (2.7–2.9) | 20.2 (17.9–22.5) | 65.1 (51.6–78.5) | 0.00% | 0.74 (0.71–0.76) | 0.45 (0.45–0.45) | 0.05 (0.05–0.05) | 0.13 (0.13–0.13) | 0.45 (0.44–0.45) | 3.60 (3.55–3.65) | 0.64 (0.64–0.64) | 2.3 (2.3–2.3) | L1 86%, L2 27%, token 79% | 3.0% (2.9–3.0) |
| C7 | 400 | 400 | 2.7 (2.6–2.7) | 16.5 (15.8–17.1) | 45.8 (41.5–50.2) | 0.00% | 0.73 (0.72–0.74) | 0.44 (0.44–0.45) | 0.05 (0.05–0.05) | 0.13 (0.12–0.13) | 0.43 (0.42–0.44) | 3.37 (3.35–3.39) | 0.65 (0.64–0.65) | 1.9 (1.6–2.1) | L1 85%, L2 26%, token 80% | 3.0% (3.0–3.0) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C6 | 400 | 10.8 | 0.8 | 0 | 1.4/6 | 3.42 | 0.56 | 128.0 |
| C7 | 400 | 10.3 | 0.8 | 0 | 1.3/4 | 2.00 | 0.56 | 136.8 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C6 | C7 |
|---|---|---|
| put | 45.5 | 28.9 |
| search_mine | 33.1 | 28.6 |
| snapshot | 29.3 | 24.7 |
| restore | 28.0 | 22.2 |
| share_create | 24.0 | 17.5 |
| list_public | 20.5 | 17.5 |
| share_header | 16.2 | 10.8 |
| share_open | 15.6 | 11.8 |
| list_mine | 15.1 | 10.7 |
| open_owner | 14.1 | 9.5 |
| version_get | 13.6 | 10.1 |
| history | 12.8 | 9.6 |
| public_read | 12.5 | 9.2 |
| open_revisit | 10.0 | 7.4 |

![p95 w2](charts/fixed_w2.png)
![CPU w2](charts/cpu_w2.png)
![Thao tác w2](charts/ops_w2_400.png)

Câu SQL tốn thời gian nhất (`C6_w2_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 9.29 | 36% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.079 | 4.06 | 31% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.051 | 3.54 | 17% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.087 | 0.98 | 8% | `select … from diagrams WHERE id = $1` |
| 0.060 | 0.88 | 5% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.029 | 0.36 | 1% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |

## W3

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | 20 | 20 | 5.6 (5.1–6.1) | 109.2 (105.0–113.3) | 147.7 (144.6–150.8) | 0.00% | 0.23 (0.22–0.24) | 0.16 (0.16–0.17) | 0.02 (0.02–0.02) | 0.05 (0.04–0.05) | 0.10 (0.10–0.11) | 15.96 (15.54–16.38) | 0.64 (0.64–0.65) | 57.8 (57.6–58.0) | L1 84%, L2 68%, token 84% | 2.6% (2.4–2.8) |
| C7 | 20 | 20 | 6.0 (5.9–6.1) | 117.5 (116.5–118.5) | 157.7 (155.6–159.9) | 0.00% | 0.25 (0.25–0.25) | 0.18 (0.18–0.18) | 0.02 (0.02–0.02) | 0.05 (0.05–0.05) | 0.11 (0.11–0.11) | 17.27 (17.17–17.36) | 0.64 (0.63–0.65) | 54.4 (53.6–55.3) | L1 85%, L2 67%, token 85% | 2.6% (2.6–2.7) |
| C7z | 20 | 20 | 6.2 (5.9–6.5) | 94.1 (89.5–98.7) | 138.7 (129.6–147.7) | 0.00% | 0.25 (0.25–0.26) | 0.13 (0.12–0.14) | 0.02 (0.02–0.02) | 0.05 (0.05–0.05) | 0.11 (0.10–0.11) | 15.18 (14.50–15.85) | 0.64 (0.64–0.65) | 58.2 (57.1–59.3) | L1 83%, L2 66%, token 83% | 2.4% (2.3–2.6) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C6 | 20 | 103.7 | 0.2 | 0 | 0.3/2 | 1.86 | 0.72 | 113.3 |
| C7 | 20 | 114.5 | 0.2 | 0 | 0.7/2 | 1.85 | 0.72 | 110.1 |
| C7z | 20 | 90.0 | 0.2 | 0 | 0.4/2 | 1.53 | 0.73 | 113.9 |

p95 theo thao tác ở mức 20 (ms, trung vị):

| Thao tác | C6 | C7 | C7z |
|---|---|---|---|
| put | 164.9 | 181.2 | 163.9 |
| restore | 73.0 | 71.9 | 77.2 |
| snapshot | 47.0 | 60.2 | 56.7 |
| version_get | 39.4 | 38.7 | 40.9 |
| open_owner | 29.3 | 32.3 | 34.2 |
| public_read | 24.8 | 23.7 | 29.5 |
| share_open | 21.1 | 16.7 | 18.6 |
| share_header | 17.4 | 16.3 | 24.4 |
| search_mine | 12.6 | 17.0 | 12.7 |
| share_create | 10.5 | 15.8 | 15.6 |
| open_revisit | 7.0 | 7.2 | 7.5 |
| list_public | 6.4 | 7.0 | 8.3 |
| list_mine | 5.6 | 6.1 | 6.6 |
| history | 5.0 | 5.8 | 5.8 |

![p95 w3](charts/fixed_w3.png)
![CPU w3](charts/cpu_w3.png)
![Thao tác w3](charts/ops_w3_20.png)

Câu SQL tốn thời gian nhất (`C6_w3_fixed20_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.078 | 64.45 | 76% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.065 | 17.21 | 17% | `select … from diagrams WHERE id = $1` |
| 0.009 | 17.31 | 2% | `select … from diagram_versions WHERE id = $1 AND diagram_id = $2` |
| 0.034 | 3.54 | 2% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.047 | 1.11 | 1% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.027 | 1.80 | 1% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |

## WH

### Mô hình tải đóng (số VU cố định, không nghỉ)

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | VU | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | 16 | 319 (312–325) | 36.2 (35.4–37.0) | 92.4 (89.7–95.0) | 176.6 (163.3–189.8) | 0.00% | 0.89 (0.88–0.90) | 0.89 (0.89–0.89) | 0.05 (0.05–0.05) | 0.10 (0.10–0.10) | 0.91 (0.90–0.92) | 16.84 (15.81–17.87) | 1.69 | 15.4 (15.2–15.6) | L1 100% | 0.0% |
| C7 | 16 | 319 (314–325) | 36.6 (35.9–37.3) | 91.8 (90.9–92.7) | 171.6 (165.7–177.4) | 0.00% | 0.96 (0.93–0.98) | 0.91 (0.91–0.92) | 0.05 (0.05–0.05) | 0.10 (0.10–0.10) | 0.91 (0.91–0.91) | 17.22 (16.91–17.53) | 1.69 | 14.3 (14.2–14.5) | L1 100% | 0.0% |
| C7z | 16 | 315 (305–325) | 37.2 (36.2–38.1) | 95.1 (92.3–98.0) | 173.5 (165.7–181.4) | 0.00% | 0.92 (0.92–0.92) | 0.75 (0.74–0.75) | 0.06 (0.06–0.06) | 0.10 (0.10–0.10) | 0.92 (0.91–0.92) | 16.27 (15.77–16.77) | 1.69 | 19.1 (19.0–19.1) | L1 100% | 0.0% |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | VU | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C6 | 16 | 31.8 | 3.7 | 2 | 5.1/16 | 3.58 | 1.00 | 53.2 |
| C7 | 16 | 32.6 | 4.1 | 4 | 5.4/16 | 4.96 | 1.00 | 61.2 |
| C7z | 16 | 31.2 | 3.6 | 4 | 4.6/16 | 3.35 | 1.00 | 70.7 |

p95 theo thao tác ở mức 16 (ms, trung vị):

| Thao tác | C6 | C7 | C7z |
|---|---|---|---|
| put | 102.3 | 100.8 | 104.5 |
| restore | 89.4 | 89.7 | 92.7 |
| snapshot | 85.2 | 84.5 | 88.3 |
| create | 85.2 | 83.8 | 89.1 |

![CPU wh](charts/cpu_wh.png)
![Thao tác wh](charts/ops_wh_16.png)

Câu SQL tốn thời gian nhất (`C6_wh_closed16_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.459 | 5.08 | 89% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.450 | 0.40 | 7% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |
| 0.081 | 0.41 | 1% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |
| 0.081 | 0.37 | 1% | `UPDATE diagrams d SET data = v.data, version = d.version + $5, updated_by = $1, updated_at = $2 FROM diagram_versions v WHERE d.id = $3 A...` |
| 0.531 | 0.05 | 1% | `select … from diagrams WHERE id = $1 FOR UPDATE` |
| 0.009 | 0.35 | 0% | `INSERT INTO diagrams (id, title, diagram_type, data, version, is_public, owner_id, updated_by, created_at, updated_at) VALUES ($1, $2, $3...` |

## Dung lượng phiên bản (B7, QA-ST1)

WH sinh lịch sử qua API: 1000 sơ đồ mới (80% S, 18% M, 2% L như dữ liệu chuẩn), mỗi sơ đồ 50 vòng "sửa khoảng 2% số node bằng PUT rồi lưu phiên bản", khôi phục một phiên bản cũ hơn sau mỗi 5 vòng (server tự lưu trạng thái ngay trước đó thành một phiên bản sao lưu). Mọi cấu hình nhận đúng cùng một chuỗi nội dung (seed 20261207).

Dung lượng là phần tăng của `diagram_versions` cộng `diagram_contents` (gồm TOAST và index) từ ngay trước k6 tới sau khi app dừng; phiên bản, nội dung là số dòng thật sự thêm vào hai bảng đó (`pg_stat_user_tables`). Cột "so với C6" so byte cho mỗi phiên bản (W2, W3 chạy theo thời gian nên số phiên bản mỗi cấu hình hơi khác nhau). QA-ST1: WH thêm ít hơn C6 ít nhất 50% byte cho mỗi phiên bản. Trung vị (min–max) qua các lần lặp.

| Kịch bản | Cấu hình | Phiên bản thêm | Nội dung thêm | Tăng `diagram_versions` (MB) | Tăng `diagram_contents` (MB) | Tổng tăng (MB) | Trong đó TOAST (MB) | KB/phiên bản | So với C6 | QA-ST1 |
|---|---|---|---|---|---|---|---|---|---|---|
| WH | C6 | 59000 | – | 550.7 (550.7–550.7) | – | 550.7 (550.7–550.7) | 499.0 (499.0–499.1) | 9.6 (9.6–9.6) | – | – |
| WH | C7 | 59000 | 50000 | 2.2 | 465.8 (465.7–465.8) | 468.0 (467.9–468.0) | 422.7 (422.7–422.7) | 8.1 (8.1–8.1) | -15% (-15–-15) | không đạt |
| WH | C7z | 59000 | 50000 | 2.2 (2.2–2.2) | 546.1 (546.0–546.3) | 548.3 (548.2–548.4) | 540.5 (540.4–540.6) | 9.5 (9.5–9.5) | -0% (-0–-0) | không đạt |
| W2 | C6 | 6380 (6343–6416) | – | 49.2 (48.6–49.8) | – | 49.2 (48.6–49.8) | 43.4 (42.9–44.0) | 7.9 (7.8–7.9) | – | – |
| W2 | C7 | 6374 (6302–6447) | 4466 (4273–4660) | 0.0 | 33.3 (32.1–34.5) | 33.3 (32.1–34.5) | 29.1 (28.3–30.0) | 5.4 (5.2–5.5) | -32% (-34–-31) | – |
| W3 | C6 | 344 (340–349) | – | 84.2 (81.7–86.7) | – | 84.2 (81.7–86.7) | 84.2 (81.7–86.7) | 250.2 (246.1–254.3) | – | – |
| W3 | C7 | 358 (357–358) | 232 (232–233) | 0.0 | 57.5 (57.0–58.0) | 57.5 (57.0–58.0) | 57.5 (56.9–58.0) | 164.7 (163.4–165.9) | -34% (-35–-34) | – |
| W3 | C7z | 356 (332–381) | 236 (218–253) | 0.0 | 64.0 (59.1–68.8) | 64.0 (59.1–68.8) | 63.9 (59.1–68.8) | 183.6 (182.3–184.9) | -27% (-27–-26) | – |

WH: công việc (sơ đồ xong / dừng giữa chừng, phiên bản người dùng lưu, phiên bản sao lưu khi khôi phục, data gửi lên bằng PUT), thời gian từ đầu kịch bản tới khi lần lặp cuối xong và throughput (sau warm-up).

| Cấu hình | Sơ đồ xong / dừng | Phiên bản lưu | Sao lưu khi khôi phục | Data PUT (MB) | Thời gian (s) | Throughput (req/s) | CPU app | CPU PostgreSQL |
|---|---|---|---|---|---|---|---|---|
| C6 | 1000 / 0 | 50000 | 9000 | 1640 | 360 (353–367) | 319 (312–325) | 0.89 (0.88–0.90) | 0.89 (0.89–0.89) |
| C7 | 1000 / 0 | 50000 | 9000 | 1640 | 361 (353–368) | 319 (314–325) | 0.96 (0.93–0.98) | 0.91 (0.91–0.92) |
| C7z | 1000 / 0 | 50000 | 9000 | 1640 | 362 (352–371) | 315 (305–325) | 0.92 (0.92–0.92) | 0.75 (0.74–0.75) |

WH: p50 / p95 theo thao tác và cỡ sơ đồ (ms, trung vị qua các lần lặp, sau warm-up). PUT gửi cả data; lưu phiên bản và khôi phục chép data trong CSDL, khôi phục trả data về. WH là tải đóng chạy hết tốc độ và k6 dựng lại JSON (tới 1 MB) ở mỗi vòng sửa, nên k6 có thể là nút thắt (xem kiểm tra tính hợp lệ); độ trễ chính để so giữa các cấu hình là W3.

| Thao tác | Cỡ | C6 | C7 | C7z |
|---|---|---|---|---|
| create | S | 32.1 / 76.3 | 30.8 / 78.9 | 31.7 / 79.6 |
| create | M | 54.5 / 102.9 | 52.8 / 108.6 | 54.1 / 127.7 |
| create | L | 34.4 / 75.2 | 45.0 / 69.6 | 30.8 / 80.1 |
| put | S | 31.3 / 74.9 | 31.5 / 74.6 | 31.8 / 78.5 |
| put | M | 65.0 / 121.3 | 66.3 / 120.5 | 61.7 / 121.9 |
| put | L | 241.6 / 407.3 | 254.9 / 416.8 | 201.3 / 357.1 |
| snapshot | S | 30.6 / 73.9 | 31.0 / 72.9 | 32.0 / 77.6 |
| snapshot | M | 53.8 / 97.3 | 54.0 / 97.9 | 54.3 / 101.4 |
| snapshot | L | 86.7 / 154.9 | 87.2 / 154.1 | 84.3 / 160.1 |
| restore | S | 35.2 / 76.4 | 35.2 / 75.5 | 35.9 / 79.9 |
| restore | M | 57.8 / 101.6 | 59.2 / 102.6 | 57.8 / 108.5 |
| restore | L | 103.5 / 182.2 | 97.8 / 177.4 | 94.5 / 180.3 |

![Dung lượng WH](charts/storage_wh.png)

Migration trên CSDL mẫu: jar mới hơn chạy migration của nó một lần trên bản chép của CSDL mẫu chung (`bench/kaggle/migrate_template.sh`), thời gian khởi động gồm cả migration; bảng phiên bản là `diagram_versions` cộng `diagram_contents`, sau `VACUUM`.

- C7: Migrating schema "public" to version "7 - version contents"; Successfully applied 1 migration to schema "public", now at version v7 (execution time 00:46.888s); app sẵn sàng sau 66.1 s (gồm migration). Bảng phiên bản 604.7 MB → 650.3 MB, cả CSDL 1086.5 MB → 1132.1 MB.
