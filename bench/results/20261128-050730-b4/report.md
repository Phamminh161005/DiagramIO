# Kết quả đo: 20261128-050730-b4

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C3: `v2.4-b4` (commit `3cc4ee29f2`), tham số `--diagramio.cache.mode=two-level --spring.datasource.hikari.maximum-pool-size=12`
- Cấu hình C4x1: `HEAD` (commit `3cc4ee29f2`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C4x2: `HEAD` (commit `3cc4ee29f2`), tham số `--diagramio.cache.mode=two-level`; 2 instance sau Nginx, mỗi instance heap 1024 MB, pool 6 kết nối
- Cấu hình C4x3: `HEAD` (commit `3cc4ee29f2`), tham số `--diagramio.cache.mode=two-level`; 3 instance sau Nginx, mỗi instance heap 682 MB, pool 4 kết nối
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

| Lần chạy | Vấn đề |
|---|---|
| `C3_w2_capacityauto_r1` | k6 dùng tới 0.89 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C3_w2_capacityauto_r2` | k6 dùng tới 0.94 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C4x1_w2_capacityauto_r1` | k6 dùng tới 0.89 CPU (> 0.8): máy tạo tải có thể là nút thắt; 11 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C4x1_w2_capacityauto_r2` | k6 dùng tới 0.84 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `C4x1_w2_fixed400_r2` | 912 iteration bị bỏ (thiếu VU sẵn sàng); 1 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C4x1_w2_fixed700_r1` | 14 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C4x2_w2_capacityauto_r2` | 16 lệnh Redis (L2) lỗi trong lần chạy, 16 trong pha đo |
| `C4x2_w2_fixed700_r1` | 1689 iteration bị bỏ (thiếu VU sẵn sàng); CPU app ở phần ba đầu pha đo cao hơn phần ba cuối 32%: JVM chưa ấm hết sau warm-up (tăng WARMUP); 12 lệnh Redis (L2) lỗi trong lần chạy, 4 trong pha đo |
| `C4x2_w2_fixed700_r2` | 2 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C4x3_w2_capacityauto_r1` | 1 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `C4x3_w2_fixed400_r2` | CPU app ở phần ba đầu pha đo cao hơn phần ba cuối 27%: JVM chưa ấm hết sau warm-up (tăng WARMUP) |
| `C4x3_w2_fixed700_r1` | k6 dùng tới 0.83 CPU (> 0.8): máy tạo tải có thể là nút thắt; vượt sức chứa: chỉ đạt 620/700 req/s; 133 lệnh Redis (L2) lỗi trong lần chạy, 52 trong pha đo |
| `C4x3_w2_fixed700_r2` | vượt sức chứa: chỉ đạt 590/700 req/s; 135 lệnh Redis (L2) lỗi trong lần chạy, 41 trong pha đo |
| `C4x3_w7_fixed400_r1` | 903 iteration bị bỏ (thiếu VU sẵn sàng); 45 lệnh Redis (L2) lỗi trong lần chạy, 3 trong pha đo |
| `C4x3_w7r_fixed400_r1` | 3846 iteration bị bỏ (thiếu VU sẵn sàng); 53 lệnh Redis (L2) lỗi trong lần chạy, 53 trong pha đo |
| `C4x3_w7r_fixed400_r2` | 5 lệnh Redis (L2) lỗi trong lần chạy, 4 trong pha đo |

## W2

### Sức chứa: throughput tối đa còn giữ p95 ≤ 100 ms, lỗi < 1%

| Cấu hình | Tốc độ tối đa đạt SLO (req/s) | Số lần lặp |
|---|---|---|
| C3 | 800 | 2 |
| C4x1 | 750 (700–800) | 2 |
| C4x2 | 500 (300–700) | 2 |
| C4x3 | 650 (600–700) | 2 |

Từng bậc tải (lần lặp đầu):

| Cấu hình | Mục tiêu | Đạt | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL |
|---|---|---|---|---|---|---|---|
| C3 | 100 | 100 | 7.2 | 11.2 | 0.00% | 0.24 | 0.08 |
| C3 | 200 | 200 | 7.6 | 13.3 | 0.00% | 0.38 | 0.19 |
| C3 | 300 | 300 | 9.3 | 24.2 | 0.00% | 0.53 | 0.27 |
| C3 | 400 | 400 | 13.2 | 32.7 | 0.00% | 0.80 | 0.47 |
| C3 | 500 | 500 | 16.3 | 38.1 | 0.00% | 0.77 | 0.53 |
| C3 | 600 | 596 | 33.3 | 86.8 | 0.00% | 0.91 | 0.59 |
| C3 | 700 | 696 | 56.0 | 98.2 | 0.00% | 0.98 | 0.71 |
| C3 | 800 | 786 | 95.3 | 146.5 | 0.00% | 1.04 | 0.66 |
| C3 | 900 ✗ | 871 | 161.5 | 264.8 | 0.00% | 1.13 | 0.94 |
| C3 | 1000 ✗ | 943 | 286.2 | 380.9 | 0.00% | 1.08 | 0.86 |
| C3 | 1100 ✗ | 946 | 688.2 | 919.5 | 0.00% | 1.20 | 1.16 |
| C3 | 1200 ✗ | 744 | 1012.5 | 1113.4 | 0.00% | 1.15 | 0.86 |
| C4x1 | 100 | 100 | 8.4 | 51.0 | 0.00% | 0.25 | 0.11 |
| C4x1 | 200 | 200 | 8.7 | 51.0 | 0.00% | 0.42 | 0.18 |
| C4x1 | 300 | 300 | 11.7 | 51.8 | 0.00% | 0.56 | 0.30 |
| C4x1 | 400 | 400 | 18.5 | 53.4 | 0.00% | 0.69 | 0.43 |
| C4x1 | 500 | 500 | 43.8 | 78.5 | 0.00% | 0.90 | 0.61 |
| C4x1 | 600 | 600 | 32.5 | 66.3 | 0.00% | 0.97 | 0.62 |
| C4x1 | 700 | 694 | 47.3 | 95.0 | 0.00% | 0.99 | 0.74 |
| C4x1 | 800 | 786 | 96.6 | 158.8 | 0.00% | 1.17 | 0.71 |
| C4x1 | 900 ✗ | 860 | 192.0 | 329.9 | 0.00% | 1.12 | 0.88 |
| C4x1 | 1000 ✗ | 930 | 370.2 | 557.2 | 0.00% | 1.18 | 1.01 |
| C4x1 | 1100 ✗ | 925 | 967.4 | 1693.9 | 0.56% | 1.30 | 1.06 |
| C4x1 | 1200 ✗ | 115 | 1354.8 | 1851.7 | 0.00% | 1.50 | 1.14 |
| C4x2 | 100 | 100 | 8.3 | 50.2 | 0.00% | 0.37 | 0.08 |
| C4x2 | 200 | 200 | 10.0 | 52.1 | 0.00% | 0.67 | 0.18 |
| C4x2 | 300 | 300 | 12.3 | 52.4 | 0.00% | 0.76 | 0.31 |
| C4x2 | 400 | 400 | 14.9 | 52.6 | 0.00% | 0.96 | 0.41 |
| C4x2 | 500 | 500 | 26.8 | 63.1 | 0.00% | 1.11 | 0.59 |
| C4x2 | 600 | 600 | 39.6 | 77.7 | 0.00% | 1.25 | 0.52 |
| C4x2 | 700 | 691 | 64.1 | 137.8 | 0.00% | 1.41 | 0.74 |
| C4x2 | 800 ✗ | 756 | 265.5 | 458.6 | 0.00% | 1.58 | 0.94 |
| C4x2 | 900 ✗ | 142 | 1179.6 | 1706.9 | 0.00% | 1.68 | 1.05 |
| C4x3 | 100 | 100 | 10.7 | 52.6 | 0.00% | 0.69 | 0.11 |
| C4x3 | 200 | 200 | 11.6 | 52.0 | 0.00% | 0.91 | 0.18 |
| C4x3 | 300 | 300 | 17.5 | 53.6 | 0.00% | 1.22 | 0.30 |
| C4x3 | 400 | 400 | 28.1 | 58.4 | 0.00% | 1.27 | 0.44 |
| C4x3 | 500 | 500 | 51.4 | 96.8 | 0.00% | 1.38 | 0.58 |
| C4x3 | 600 | 598 | 90.1 | 164.8 | 0.00% | 1.66 | 0.72 |
| C4x3 | 700 ✗ | 686 | 191.2 | 406.7 | 0.00% | 1.82 | 0.67 |
| C4x3 | 800 ✗ | 679 | 899.8 | 2168.0 | 0.00% | 1.91 | 0.78 |
| C4x3 | 900 ✗ | 80 | 1366.2 | 1967.0 | 0.00% | 1.98 | 0.78 |

![Sức chứa w2](charts/capacity_w2.png)

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C3 | 400 | 400 | 1.5 (1.4–1.6) | 11.9 (10.8–13.0) | 41.2 (34.5–47.9) | 0.00% | 0.58 (0.56–0.59) | 0.39 (0.37–0.41) | 0.04 (0.04–0.04) | – | 0.36 (0.35–0.37) | 2.70 (2.60–2.80) | 0.64 (0.64–0.65) | 2.3 (2.2–2.3) | L1 86%, L2 26%, token 80% | 2.9% (2.9–2.9) |
| C3 | 700 | 697 (696–699) | 2.9 (2.9–3.0) | 117.0 (96.4–137.6) | 264.0 (212.4–315.6) | 0.00% | 0.88 (0.87–0.89) | 0.70 (0.70–0.70) | 0.06 (0.06–0.06) | – | 0.58 (0.58–0.58) | 4.95 (3.56–6.35) | 0.61 (0.61–0.61) | 2.0 (2.0–2.0) | L1 85%, L2 47%, token 85% | 2.7% (2.7–2.8) |
| C4x1 | 400 | 400 | 1.8 (1.8–1.9) | 15.7 (15.5–15.8) | 53.9 (53.9–53.9) | 0.00% | 0.58 (0.57–0.60) | 0.40 (0.38–0.42) | 0.04 (0.04–0.04) | 0.10 (0.10–0.10) | 0.35 (0.35–0.36) | 3.28 (3.16–3.40) | 0.65 (0.64–0.65) | 2.2 (2.2–2.2) | L1 85%, L2 27%, token 80% | 3.0% (2.9–3.0) |
| C4x1 | 700 | 698 (698–699) | 3.8 (3.8–3.8) | 137.4 (133.8–141.1) | 261.4 (242.3–280.5) | 0.00% | 0.90 (0.89–0.91) | 0.69 (0.69–0.70) | 0.06 (0.06–0.06) | 0.16 (0.16–0.16) | 0.56 (0.56–0.57) | 4.70 (4.45–4.95) | 0.61 (0.61–0.61) | 2.0 (2.0–2.0) | L1 86%, L2 47%, token 85% | 2.7% (2.7–2.7) |
| C4x2 | 400 | 400 (400–400) | 2.2 (2.0–2.3) | 15.9 (15.2–16.5) | 53.6 (52.4–54.8) | 0.00% | 0.80 (0.78–0.83) | 0.37 (0.37–0.38) | 0.04 (0.04–0.04) | 0.10 (0.10–0.11) | 0.36 (0.34–0.37) | 3.60 (3.51–3.70) | 0.65 (0.65–0.65) | 2.2 (2.2–2.3) | L1 77%, L2 55%, token 80% | 2.9% (2.9–3.0) |
| C4x2 | 700 | 696 (696–697) | 7.7 (6.5–8.8) | 271.2 (195.8–346.5) | 420.9 (331.9–509.9) | 0.00% | 1.29 (1.28–1.30) | 0.77 (0.74–0.79) | 0.06 (0.06–0.06) | 0.16 (0.16–0.16) | 0.59 (0.58–0.60) | 8.43 (7.76–9.10) | 0.61 (0.61–0.61) | 2.1 (2.0–2.2) | L1 78%, L2 63%, token 85% | 2.8% (2.7–2.8) |
| C4x3 | 400 | 400 (400–400) | 2.8 (2.7–2.8) | 22.4 (20.4–24.5) | 79.5 (56.7–102.3) | 0.00% | 0.98 (0.97–0.98) | 0.38 (0.38–0.39) | 0.05 (0.05–0.05) | 0.11 (0.11–0.11) | 0.38 (0.38–0.38) | 4.31 (4.25–4.38) | 0.65 (0.64–0.65) | 2.0 (1.8–2.3) | L1 70%, L2 65%, token 80% | 3.0% (2.9–3.1) |
| C4x3 | 700 | 605 (590–620) | 749.5 (725.9–773.1) | 5065.3 (4959.0–5171.5) | 7212.3 (7079.0–7345.6) | 0.00% | 2.05 (2.04–2.06) | 0.72 (0.72–0.73) | 0.05 (0.05–0.05) | 0.12 (0.12–0.12) | 0.54 (0.53–0.55) | 987.24 (962.12–1012.36) | 0.64 (0.64–0.65) | 2.3 (2.3–2.4) | L1 71%, L2 66%, token 82% | 3.3% (3.2–3.3) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C3 | 400 | 8.5 | 0.6 | 0 | 1.1/4 | 2.33 | 0.56 | 142.5 |
| C3 | 700 | 12.8 | 1.8 | 48 | 4.7/70 | 3.49 | 0.52 | 170.9 |
| C4x1 | 400 | 9.0 | 0.7 | 0 | 1.4/4 | 2.57 | 0.56 | 153.5 |
| C4x1 | 700 | 15.6 | 1.3 | 0 | 2.7/8 | 3.37 | 0.52 | 171.5 |
| C4x2 | 400 | 9.7 | 0.7 | 0 | 1.7/6 | 5.65 | 0.56 | 134.1 |
| C4x2 | 700 | 32.4 | 3.1 | 12 | 6.3/26 | 27.40 | 0.52 | 183.7 |
| C4x3 | 400 | 11.8 | 0.9 | 0 | 2.0/6 | 12.90 | 0.56 | 131.5 |
| C4x3 | 700 | 4477.5 | 11.2 | 581 | 600.0/600 | 365.21 | 0.55 | 207.0 |

p95 theo thao tác ở mức 400 (ms, trung vị, mức cao nhất mà mọi cấu hình còn giữ SLO):

| Thao tác | C3 | C4x1 | C4x2 | C4x3 |
|---|---|---|---|---|
| search_mine | 24.3 | 24.4 | 27.1 | 30.9 |
| put | 23.3 | 56.6 | 57.9 | 66.3 |
| snapshot | 18.0 | 20.3 | 21.2 | 27.1 |
| restore | 16.4 | 19.6 | 20.4 | 29.6 |
| share_create | 11.5 | 14.4 | 15.2 | 21.3 |
| list_public | 10.5 | 14.7 | 13.8 | 18.5 |
| share_header | 7.3 | 9.0 | 9.7 | 15.0 |
| share_open | 7.0 | 8.6 | 9.2 | 14.4 |
| list_mine | 6.7 | 8.7 | 8.7 | 12.9 |
| version_get | 6.2 | 7.7 | 8.6 | 13.2 |
| open_owner | 6.2 | 7.3 | 8.0 | 12.0 |
| public_read | 6.1 | 6.6 | 7.0 | 11.6 |
| history | 6.0 | 7.4 | 8.0 | 11.6 |
| open_revisit | 4.5 | 5.5 | 6.1 | 9.0 |

![p95 w2](charts/fixed_w2.png)
![CPU w2](charts/cpu_w2.png)
![Thao tác w2](charts/ops_w2_400.png)

Câu SQL tốn thời gian nhất (`C3_w2_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.041 | 7.43 | 39% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 2.87 | 30% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.050 | 2.46 | 16% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.088 | 0.68 | 8% | `select … from diagrams WHERE id = $1` |
| 0.059 | 0.67 | 5% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.030 | 0.26 | 1% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |

## W7

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C4x3 | 400 | 400 (400–400) | 4.0 (3.8–4.2) | 30.8 (28.7–33.0) | 76.9 (74.6–79.3) | 0.00% (0.00–0.00) | 1.35 (1.34–1.36) | 0.40 (0.37–0.42) | 0.04 (0.04–0.05) | 0.11 (0.11–0.11) | 0.38 (0.38–0.39) | 5.84 (5.57–6.11) | 0.65 (0.64–0.66) | 1.9 (1.7–2.1) | L1 71%, L2 63%, token 80% | 2.9% (2.9–2.9) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C4x3 | 400 | 18.9 | 0.9 | 1 | 2.4/12 | 15.92 | 0.56 | 151.9 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C4x3 |
|---|---|
| put | 76.0 |
| search_mine | 48.8 |
| restore | 40.7 |
| snapshot | 37.4 |
| share_create | 33.9 |
| list_public | 29.6 |
| share_header | 22.9 |
| share_open | 21.7 |
| list_mine | 19.7 |
| history | 18.7 |
| version_get | 18.5 |
| open_owner | 17.6 |
| public_read | 16.4 |
| open_revisit | 14.6 |

![p95 w7](charts/fixed_w7.png)
![CPU w7](charts/cpu_w7.png)
![Thao tác w7](charts/ops_w7_400.png)

Câu SQL tốn thời gian nhất (`C4x3_w7_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 21.60 | 38% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 7.96 | 28% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.049 | 9.17 | 20% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.084 | 2.42 | 9% | `select … from diagrams WHERE id = $1` |
| 0.059 | 1.43 | 4% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.030 | 0.48 | 1% | `INSERT INTO diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at) SELECT $1, d.id, COALESCE((SELECT max(v...` |

## W7r

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C4x3 | 400 | 393 (387–400) | 14.6 (13.0–16.2) | 714.9 (83.5–1346.3) | 2550.7 (188.9–4912.5) | 0.01% (0.00–0.02) | 2.14 (2.10–2.17) | 0.41 (0.40–0.42) | 0.04 (0.04–0.04) | 0.10 (0.10–0.10) | 0.43 (0.42–0.44) | 95.91 (17.53–174.29) | 0.63 (0.63–0.64) | 2.2 (2.2–2.2) | L1 69%, L2 68%, token 79% | 3.9% (3.5–4.3) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C4x3 | 400 | 434.6 | 3.1 | 212 | 38.2/240 | 53.62 | 0.55 | 142.1 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C4x3 |
|---|---|
| put | 1687.6 |
| restore | 1683.5 |
| snapshot | 1681.2 |
| search_mine | 1628.1 |
| history | 1591.4 |
| share_create | 1564.5 |
| list_mine | 1542.0 |
| list_public | 1534.7 |
| version_get | 1112.4 |
| share_open | 563.2 |
| share_header | 563.2 |
| open_owner | 478.2 |
| open_revisit | 443.2 |
| public_read | 442.4 |

![p95 w7r](charts/fixed_w7r.png)
![CPU w7r](charts/cpu_w7r.png)
![Thao tác w7r](charts/ops_w7r_400.png)

Câu SQL tốn thời gian nhất (`C4x3_w7r_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 27.10 | 38% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 11.66 | 33% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.049 | 10.23 | 18% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.077 | 2.46 | 7% | `select … from diagrams WHERE id = $1` |
| 0.059 | 1.73 | 4% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.013 | 1.26 | 1% | `select … from diagram_versions WHERE id = $1 AND diagram_id = $2` |

## Sự cố: một instance chết, khởi động lại cuốn chiếu (W7, B4)

Số liệu phía Nginx từng giây (`timeline.csv`, từ log truy cập), chỉ trong pha đo. Cửa sổ sự cố: từ sự kiện đầu tới 10 giây sau sự kiện cuối. Giây xấu: Nginx trả 5xx, hoặc p99 của giây đó vượt cả SLO 100 ms lẫn 2 lần p99 trước sự cố. Ổn định lại: từ lúc `kill -9` (W7) hoặc lúc instance cuối nhận lại traffic (W7r) tới đầu đoạn 10 giây liền không có giây xấu nào. Khởi động: từ lúc bật lại tới lúc readiness báo sẵn sàng, từng instance. "Gửi lại": request Nginx chuyển sang instance khác khi instance đầu lỗi; POST và PATCH chỉ được chuyển khi chưa gửi được (lỗi lúc kết nối), đã gửi thì không bao giờ gửi lại. PUT đã ghi xong ở instance chết rồi được gửi lại thì nhận 409 (VU đọc lại version). Không phản hồi: request k6 hết 60 giây chờ.

| Lần chạy | Sự cố | Request | Lỗi 5xx (POST, PATCH) | Không phản hồi | 409 | Gửi lại | Lỗi trong cửa sổ sự cố | Giây xấu | Ổn định lại (s) | Khởi động (s) | p99 trước / lớn nhất trong / sau (ms) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `C4x3_w7_fixed400_r1` | kill -9 rồi bật lại | 71777 | 1 (1) | 0 | 0 | 33 | 0.00% (1/42396 trong 105 s) | 9 | 1 | 35 | 53.0 / 817.0 / 62.0 |
| `C4x3_w7_fixed400_r2` | kill -9 rồi bật lại | 71627 | 1 (1) | 0 | 0 | 30 | 0.00% (1/40399 trong 101 s) | 7 | 1 | 31 | 52.0 / 392.0 / 60.5 |
| `C4x3_w7r_fixed400_r1` | khởi động lại cuốn chiếu | 115836 | 0 (0) | 18 | 0 | 0 | 0.00% (0/96232 trong 256 s) | 151 | chưa | 31, 69, 125 | 52.0 / 12638.0 / – |
| `C4x3_w7r_fixed400_r2` | khởi động lại cuốn chiếu | 119896 | 0 (0) | 0 | 0 | 0 | 0.00% (0/85531 trong 214 s) | 81 | chưa | 37, 60, 87 | 55.0 / 1442.0 / 98.0 |

Sự kiện (giây kể từ đầu pha đo):

- `C4x3_w7_fixed400_r1`: 59.6 kill -9 1, 119.6 bật lại 1, 154.9 sẵn sàng 1
- `C4x3_w7_fixed400_r2`: 60.0 kill -9 1, 119.9 bật lại 1, 150.5 sẵn sàng 1
- `C4x3_w7r_fixed400_r1`: 49.8 Nginx thôi gửi 1, 50.3 tắt êm 1, 51.4 bật lại 1, 82.8 sẵn sàng 1, 82.8 nhận lại traffic 1, 88.3 Nginx thôi gửi 2, 88.9 tắt êm 2, 90.8 bật lại 2, 160.0 sẵn sàng 2, 160.0 nhận lại traffic 2, 166.8 Nginx thôi gửi 3, 168.2 tắt êm 3, 171.3 bật lại 3, 295.8 sẵn sàng 3, 295.8 nhận lại traffic 3
- `C4x3_w7r_fixed400_r2`: 49.1 Nginx thôi gửi 1, 49.7 tắt êm 1, 50.7 bật lại 1, 87.4 sẵn sàng 1, 87.4 nhận lại traffic 1, 93.0 Nginx thôi gửi 2, 93.7 tắt êm 2, 95.4 bật lại 2, 154.9 sẵn sàng 2, 154.9 nhận lại traffic 2, 160.6 Nginx thôi gửi 3, 162.7 tắt êm 3, 166.1 bật lại 3, 253.1 sẵn sàng 3, 253.1 nhận lại traffic 3

![incident_C4x3_w7_fixed400_r1.png](charts/incident_C4x3_w7_fixed400_r1.png)
![incident_C4x3_w7r_fixed400_r1.png](charts/incident_C4x3_w7r_fixed400_r1.png)

