# Kết quả đo: 20261201-131556-b5

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C4x1: `HEAD` (commit `be7ad0d2d5`), tham số `--diagramio.cache.mode=two-level --diagramio.rate-limit.enabled=false --diagramio.auth.hashing.bulkhead=false`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C5: `HEAD` (commit `be7ad0d2d5`), tham số `--diagramio.cache.mode=two-level --diagramio.rate-limit.credentials-per-ip.capacity=20 --diagramio.rate-limit.refresh-per-ip.capacity=60`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C5n2: `HEAD` (commit `be7ad0d2d5`), tham số `--diagramio.cache.mode=two-level --diagramio.rate-limit.credentials-per-ip.capacity=20 --diagramio.rate-limit.refresh-per-ip.capacity=60 --diagramio.auth.hashing.max-concurrent=2`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

| Lần chạy | Vấn đề |
|---|---|
| `C4x1_w5_fixed400_r1` | 122 lệnh Redis (L2) lỗi trong lần chạy, 122 trong pha đo |
| `C4x1_w5_fixed400_r2` | k6 dùng tới 0.86 CPU (> 0.8): máy tạo tải có thể là nút thắt; 152 lệnh Redis (L2) lỗi trong lần chạy, 152 trong pha đo |
| `C5_w2_fixed400_r1` | 1025 iteration bị bỏ (thiếu VU sẵn sàng); CPU app ở phần ba đầu pha đo cao hơn phần ba cuối 29%: JVM chưa ấm hết sau warm-up (tăng WARMUP); 16 lệnh Redis (L2) lỗi trong lần chạy, 6 trong pha đo |
| `C5n2_w5_fixed400_r2` | 54 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |

## W2

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C4x1 | 400 | 400 (400–400) | 2.2 (2.1–2.2) | 13.5 (12.6–14.5) | 39.4 (34.6–44.3) | 0.00% | 0.66 (0.65–0.67) | 0.40 (0.39–0.40) | 0.04 (0.04–0.04) | 0.11 (0.11–0.11) | 0.39 (0.39–0.39) | 2.96 (2.93–2.99) | 0.65 (0.64–0.65) | 2.2 (2.2–2.2) | L1 86%, L2 27%, token 80% | 2.9% (2.9–2.9) |
| C5 | 400 | 399 (398–400) | 2.4 (2.2–2.6) | 22.9 (13.0–32.9) | 149.6 (39.3–259.8) | 0.00% | 0.71 (0.67–0.75) | 0.40 (0.38–0.42) | 0.04 (0.04–0.05) | 0.11 (0.11–0.12) | 0.40 (0.38–0.42) | 3.83 (2.91–4.75) | 0.65 (0.64–0.65) | 2.2 (2.2–2.3) | L1 85%, L2 28%, token 79% | 3.0% (3.0–3.1) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C4x1 | 400 | 9.0 | 0.9 | 0 | 1.8/6 | 2.49 | 0.56 | 138.6 |
| C5 | 400 | 10.3 | 0.9 | 6 | 2.0/22 | 2.18 | 0.56 | 135.0 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C4x1 | C5 |
|---|---|---|
| snapshot | 25.2 | 32.8 |
| search_mine | 24.6 | 38.0 |
| put | 23.2 | 54.3 |
| restore | 20.2 | 39.3 |
| share_create | 14.8 | 26.1 |
| list_public | 12.7 | 29.3 |
| share_open | 9.8 | 18.2 |
| list_mine | 9.1 | 17.4 |
| share_header | 9.0 | 16.6 |
| version_get | 8.0 | 19.9 |
| open_owner | 7.8 | 16.8 |
| history | 7.7 | 16.6 |
| public_read | 7.4 | 15.3 |
| open_revisit | 5.9 | 13.8 |

![p95 w2](charts/fixed_w2.png)
![CPU w2](charts/cpu_w2.png)
![Thao tác w2](charts/ops_w2_400.png)

Câu SQL tốn thời gian nhất (`C4x1_w2_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 7.97 | 38% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.081 | 3.12 | 30% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.050 | 2.81 | 16% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.086 | 0.82 | 8% | `select … from diagrams WHERE id = $1` |
| 0.059 | 0.77 | 5% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.030 | 0.33 | 1% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |

## W5

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C4x1 | 400 | 288 (287–288) | 3.5 (3.2–3.8) | 9624.5 (9543.7–9705.3) | 10494.1 (10350.3–10637.9) | 0.35% (0.32–0.37) | 1.56 (1.55–1.57) | 0.31 (0.31–0.32) | 0.03 (0.03–0.03) | 0.08 (0.08–0.08) | 0.34 (0.32–0.37) | 280.82 (279.65–281.99) | 0.68 (0.68–0.68) | 1.7 (1.7–1.8) | L1 83%, L2 21%, token 77% | 3.1% (3.1–3.2) |
| C5 | 400 | 399 (399–400) | 2.9 (2.8–3.0) | 23.5 (19.9–27.2) | 87.7 (56.1–119.2) | 0.00% | 1.05 (1.05–1.06) | 0.42 (0.41–0.43) | 0.05 (0.05–0.05) | 0.12 (0.12–0.12) | 0.44 (0.42–0.45) | 39.93 (38.64–41.21) | 0.64 (0.64–0.64) | 2.1 (2.1–2.2) | L1 86%, L2 28%, token 80% | 2.8% (2.8–2.8) |
| C5n2 | 400 | 399 (399–400) | 3.5 (3.2–3.7) | 27.2 (23.2–31.2) | 83.8 (71.6–96.0) | 0.00% | 1.18 (1.16–1.19) | 0.43 (0.42–0.43) | 0.05 (0.05–0.05) | 0.12 (0.12–0.12) | 0.44 (0.43–0.45) | 37.31 (36.16–38.47) | 0.64 (0.64–0.65) | 2.2 (2.1–2.2) | L1 85%, L2 27%, token 79% | 2.9% (2.9–3.0) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C4x1 | 400 | 908.7 | 4.7 | 134 | 81.4/200 | 3.13 | 0.60 | 143.9 |
| C5 | 400 | 23.3 | 1.1 | 0 | 17.2/92 | 3.97 | 0.55 | 127.1 |
| C5n2 | 400 | 24.0 | 1.1 | 0 | 14.8/66 | 3.13 | 0.56 | 140.8 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C4x1 | C5 | C5n2 |
|---|---|---|---|
| restore | 9952.6 | 34.3 | 39.2 |
| put | 9915.3 | 47.3 | 50.2 |
| list_public | 9857.9 | 28.2 | 30.2 |
| search_mine | 9838.2 | 41.9 | 46.3 |
| snapshot | 9832.8 | 34.1 | 36.9 |
| share_create | 9694.3 | 27.2 | 31.3 |
| history | 9685.9 | 17.1 | 18.4 |
| share_header | 9670.7 | 18.2 | 21.3 |
| share_open | 9645.5 | 18.3 | 20.6 |
| list_mine | 9611.7 | 17.2 | 20.7 |
| open_owner | 9501.7 | 15.3 | 18.0 |
| version_get | 9457.0 | 14.9 | 16.5 |
| public_read | 9455.9 | 16.1 | 18.0 |
| open_revisit | 9442.7 | 12.0 | 12.9 |

![p95 w5](charts/fixed_w5.png)
![CPU w5](charts/cpu_w5.png)
![Thao tác w5](charts/ops_w5_400.png)

Câu SQL tốn thời gian nhất (`C4x1_w5_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.039 | 25.66 | 38% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.077 | 8.75 | 26% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.050 | 12.23 | 23% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.092 | 2.13 | 8% | `select … from diagrams WHERE id = $1` |
| 0.060 | 1.77 | 4% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.029 | 0.28 | 0% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |

## Bão đăng nhập (W5, B5)

W2 ở tốc độ cố định, cộng 100 lần đăng nhập mỗi giây trong 60 giây, từ giây 60 của pha đo. Cơn bão gồm ba loại client: dò mật khẩu bằng danh sách email lộ ra từ nơi khác từ 4 địa chỉ (40%, giới hạn theo địa chỉ phải chặn), dò mật khẩu của 20 tài khoản, mỗi lần từ một địa chỉ khác (30%, giới hạn số lần sai theo email phải chặn), và người dùng thật cùng đăng nhập một lúc, đúng mật khẩu (30%, chỉ bulkhead của BCrypt giữ CPU lại). Trung vị (min–max) qua các lần lặp.

QA-R1: p95 của các endpoint khác trong lúc bão tăng không quá 20% so với trước bão; mỗi tài khoản bị chặn sau 5 lần sai.

Cột "theo ô 10 giây" là trung vị p95 của các ô 10 giây trong cửa sổ, ít nhạy với một đỉnh ngắn.

| Cấu hình | p95 trước bão (ms) | p95 trong bão (ms) | p95 sau bão (ms) | Tăng trong bão | QA-R1 | Theo ô 10 giây: trước / trong (ms) | Tăng (theo ô) | Lỗi W2 trong bão | Iteration W2 bị bỏ |
|---|---|---|---|---|---|---|---|---|---|
| C4x1 | 20.4 (14.2–26.5) | 10679.4 (10510.7–10848.1) | 3821.7 (3737.6–3905.8) | 57322% (40840–73804) | không đạt | 14.6 (14.3–15.0) / 10478.4 (10398.2–10558.5) | 71578% (70378–72778) | 0.51% (0.49–0.52) | 20386 (20339–20433) |
| C5 | 27.2 (13.4–41.1) | 33.5 (31.9–35.1) | 12.2 (12.0–12.4) | 62% (-14–138) | không đạt | 15.7 (12.6–18.9) / 31.3 (30.4–32.3) | 106% (71–142) | 0.00% | 128 (0–256) |
| C5n2 | 14.6 (13.9–15.3) | 46.7 (30.1–63.4) | 19.8 (18.1–21.6) | 215% (117–314) | không đạt | 14.2 (13.7–14.8) / 45.4 (29.4–61.5) | 215% (114–316) | 0.00% | 636 (209–1062) |

Kết quả các lần đăng nhập của cơn bão (tổng mỗi lần chạy, trung vị): 200 thành công, 401 mật khẩu đã được kiểm tra (tốn một phép băm), 429 bị giới hạn tần suất chặn trước khi băm, 503 bulkhead đầy (chờ quá 1 giây), lỗi là 5xx khác hoặc hết giờ.

| Cấu hình | Loại | Số lần | 200 | 401 | 429 | 503 | Lỗi | p95 (ms) |
|---|---|---|---|---|---|---|---|---|
| C4x1 | dò từ ít địa chỉ | 734 (706–762) | 0 | 732 (703–762) | 0 | 0 | 2 (0–3) | 17301.8 (17115.9–17487.6) |
| C4x1 | dò ít tài khoản | 536 (502–569) | 0 | 536 (502–569) | 0 | 0 | 0 | 17204.4 (17029.7–17379.1) |
| C4x1 | đăng nhập thật | 560 (557–562) | 559 (556–562) | 0 | 0 | 0 | 0 (0–1) | 17843.6 (17553.1–18134.1) |
| C5 | dò từ ít địa chỉ | 2396 (2349–2444) | 0 | 22 (21–22) | 2240 (2193–2288) | 134 (134–135) | 0 | 1008.0 (1007.6–1008.4) |
| C5 | dò ít tài khoản | 1804 (1802–1805) | 0 | 100 | 1076 (995–1156) | 628 (549–707) | 0 | 1089.8 (1086.6–1093.1) |
| C5 | đăng nhập thật | 1791 (1748–1834) | 384 (381–388) | 0 | 0 | 1406 (1367–1446) | 0 | 1136.4 (1135.9–1137.0) |
| C5n2 | dò từ ít địa chỉ | 2381 (2363–2399) | 0 | 40 (36–44) | 2225 (2207–2243) | 116 (112–120) | 0 | 1011.8 (1010.5–1013.0) |
| C5n2 | dò ít tài khoản | 1818 (1804–1833) | 0 | 100 | 1394 (1347–1441) | 324 (263–386) | 0 | 1105.7 (1102.3–1109.0) |
| C5n2 | đăng nhập thật | 1798 (1795–1802) | 634 (601–666) | 0 | 0 | 1165 (1129–1201) | 0 | 1203.8 (1188.1–1219.4) |

| Cấu hình | Lần sai được kiểm tra mỗi tài khoản bị dò | Đăng nhập thật thành công | p95 đăng nhập thật thành công (ms) | CPU app trước/trong bão (nhân) | CPU bận trước/trong bão | Phép băm cùng lúc (tb/max) | 503 của bulkhead | 429 theo địa chỉ / theo email | Đăng nhập bị bỏ (thiếu VU) |
|---|---|---|---|---|---|---|---|---|---|
| C4x1 | 26.8 (25.1–28.4) | 100% (100–100) | 17844.1 (17553.1–18135.1) | 0.67 / 2.70 | 46% / 97% | 147.0 / 172 | 0 | – / – | 4172 (4169–4175) |
| C5 | 5.0 | 21% (21–22) | 1192.5 (1184.6–1200.4) | 0.73 / 1.78 | 49% / 82% | 1.0 / 1 | 2169 (2050–2288) | 2232 / 1073 | 10 (4–16) |
| C5n2 | 5.0 | 35% (33–37) | 1253.2 (1225.0–1281.4) | 0.68 / 2.19 | 46% / 96% | 2.0 / 2 | 1606 (1504–1707) | 2106 / 1384 | 3 |

![W5](charts/storm_w5.png)

