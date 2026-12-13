# Kết quả đo: 20261213-135759-final

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C0: `v2.0-m0` (commit `15f2356934`), tham số `--spring.datasource.hikari.maximum-pool-size=12`
- Cấu hình Cf: `v2.8.1` (commit `62115a87c9`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình Cf3h: `v2.8.1` (commit `62115a87c9`), tham số `--diagramio.cache.mode=two-level`; 3 instance sau Nginx, mỗi instance heap 2048 MB, pool 4 kết nối
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

| Lần chạy | Vấn đề |
|---|---|
| `C0_w2_fixed400_r1` | vượt sức chứa: chỉ đạt 271/400 req/s |
| `C0_w2_fixed400_r2` | vượt sức chứa: chỉ đạt 256/400 req/s |
| `C0_w2_fixed400_rprof` | vượt sức chứa: chỉ đạt 230/400 req/s |
| `Cf3h_w2_fixed400_rprof` | 20719 iteration bị bỏ (thiếu VU sẵn sàng); 577 lệnh Redis (L2) lỗi trong lần chạy, 84 trong pha đo |
| `Cf3h_w3_fixed20_rprof` | CPU app ở phần ba đầu pha đo cao hơn phần ba cuối 28%: JVM chưa ấm hết sau warm-up (tăng WARMUP); 5 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `Cf3h_w4_closed50_r1` | k6 dùng tới 0.94 CPU (> 0.8): máy tạo tải có thể là nút thắt; 6 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `Cf3h_w4_closed50_r2` | k6 dùng tới 0.92 CPU (> 0.8): máy tạo tải có thể là nút thắt; 86 lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong |
| `Cf3h_w7_fixed400_r1` | 3 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `Cf3h_w7_fixed400_r2` | 49 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `Cf3h_w7r_fixed400_r1` | k6 dùng tới 0.81 CPU (> 0.8): máy tạo tải có thể là nút thắt; 40 lệnh Redis (L2) lỗi trong lần chạy, 37 trong pha đo |
| `Cf3h_w7r_fixed400_r2` | k6 dùng tới 0.89 CPU (> 0.8): máy tạo tải có thể là nút thắt; 89 lệnh Redis (L2) lỗi trong lần chạy, 79 trong pha đo |
| `Cf_w2_capacityauto_r1` | k6 dùng tới 0.90 CPU (> 0.8): máy tạo tải có thể là nút thắt |
| `Cf_w2_capacityauto_r2` | k6 dùng tới 0.86 CPU (> 0.8): máy tạo tải có thể là nút thắt; 14 lệnh Redis (L2) lỗi trong lần chạy, 14 trong pha đo |
| `Cf_w2_fixed400_rprof` | 5665 iteration bị bỏ (thiếu VU sẵn sàng); CPU app ở phần ba đầu pha đo cao hơn phần ba cuối 121%: JVM chưa ấm hết sau warm-up (tăng WARMUP); 346 lệnh Redis (L2) lỗi trong lần chạy, 0 trong pha đo |
| `Cf_w3_capacityauto_r1` | 3 lệnh Redis (L2) lỗi trong lần chạy, 3 trong pha đo |
| `Cf_w3_capacityauto_r2` | 3 lệnh Redis (L2) lỗi trong lần chạy, 3 trong pha đo |

## W1

### Mô hình tải đóng (số VU cố định, không nghỉ)

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | VU | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C0 | 50 | 909 (891–927) | 49.0 (48.0–50.0) | 127.7 (125.2–130.2) | 185.3 (183.6–187.1) | 0.00% | 1.77 (1.73–1.80) | 0.96 (0.95–0.96) | 0.00 (0.00–0.00) | – | 0.49 (0.48–0.49) | 51.70 (50.73–52.67) | 3.33 (3.33–3.33) | 0.0 | – | 0.0% |
| Cf | 50 | 929 (892–965) | 51.4 (50.6–52.2) | 119.5 (113.3–125.6) | 162.5 (144.7–180.3) | 0.00% | 1.72 (1.72–1.72) | 0.72 (0.71–0.73) | 0.09 (0.09–0.09) | 0.17 (0.17–0.18) | 0.47 (0.46–0.47) | 47.43 (45.74–49.13) | 1.50 (1.50–1.50) | 0.0 | L1 100%, token 100% | 0.0% |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | VU | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C0 | 50 | 125.5 | 11.5 | 38 | 47.9/50 | 1.60 | 1.67 | 25.5 |
| Cf | 50 | 113.6 | 11.6 | 36 | 45.2/50 | 4.57 | 0.83 | 31.7 |

p95 theo thao tác ở mức 50 (ms, trung vị):

| Thao tác | C0 | Cf |
|---|---|---|
| share_create | 162.5 | 119.3 |
| put | 129.8 | 124.7 |
| share_open | 119.7 | 20.6 |
| restore | 114.3 | 133.0 |
| snapshot | 109.8 | 121.6 |
| create | 105.7 | 118.3 |

![CPU w1](charts/cpu_w1.png)
![Thao tác w1](charts/ops_w1_50.png)

Câu SQL tốn thời gian nhất (`C0_w1_closed50_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.333 | 0.25 | 25% | `insert into diagram_versions (created_at,created_by,data,diagram_id,note,version_number,id) values ($1,$2,$3,$4,$5,$6,$7)` |
| 0.333 | 0.22 | 22% | `update diagrams set created_at=$1,data=$2,diagram_type=$3,is_public=$4,owner_id=$5,title=$6,updated_at=$7,updated_by=$8,version=$9 where ...` |
| 1.000 | 0.06 | 17% | `select … from diagrams de1_0 where de1_0.id=$1` |
| 0.167 | 0.23 | 12% | `insert into diagram_shares (created_at,diagram_id,role,share_token,id) values ($1,$2,$3,$4,$5)` |
| 0.167 | 0.23 | 11% | `insert into diagrams (created_at,data,diagram_type,is_public,owner_id,title,updated_at,updated_by,version,id) values ($1,$2,$3,$4,$5,$6,$...` |
| 0.333 | 0.05 | 5% | `select … from diagrams where id = $1 for update` |

## W2

### Sức chứa: throughput tối đa còn giữ p95 ≤ 100 ms, lỗi < 1%

| Cấu hình | Tốc độ tối đa đạt SLO (req/s) | Số lần lặp |
|---|---|---|
| C0 | 200 | 2 |
| Cf | 400 (200–600) | 2 |

Từng bậc tải (lần lặp đầu):

| Cấu hình | Mục tiêu | Đạt | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL |
|---|---|---|---|---|---|---|---|
| C0 | 100 | 100 | 47.8 | 77.0 | 0.00% | 0.37 | 0.56 |
| C0 | 200 | 200 | 72.7 | 193.5 | 0.00% | 0.74 | 1.29 |
| C0 | 300 ✗ | 266 | 1024.1 | 1609.3 | 0.00% | 1.00 | 1.96 |
| Cf | 100 | 100 | 10.3 | 15.1 | 0.00% | 0.31 | 0.10 |
| Cf | 200 | 200 | 13.0 | 25.5 | 0.00% | 0.61 | 0.21 |
| Cf | 300 | 300 | 14.7 | 42.3 | 0.00% | 0.73 | 0.33 |
| Cf | 400 | 400 | 19.1 | 42.5 | 0.00% | 1.03 | 0.48 |
| Cf | 500 | 494 | 51.6 | 132.9 | 0.00% | 1.16 | 0.68 |
| Cf | 600 | 592 | 91.3 | 162.8 | 0.00% | 1.42 | 0.64 |
| Cf | 700 ✗ | 682 | 135.1 | 233.0 | 0.00% | 1.36 | 0.89 |
| Cf | 800 ✗ | 756 | 270.8 | 353.5 | 0.00% | 1.35 | 1.03 |
| Cf | 900 ✗ | 755 | 885.4 | 1421.9 | 0.12% | 1.32 | 1.18 |
| Cf | 1000 ✗ | 109 | 1130.6 | 1557.1 | 0.00% | 1.28 | 0.87 |

![Sức chứa w2](charts/capacity_w2.png)

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C0 | 400 | 264 (256–271) | 3515.5 (3397.9–3633.2) | 5644.5 (5494.4–5794.6) | 6932.6 (6758.8–7106.5) | 0.00% | 1.09 (1.07–1.11) | 1.86 (1.84–1.89) | 0.00 (0.00–0.00) | – | 0.36 (0.35–0.37) | 758.16 (735.59–780.73) | 2.14 (2.14–2.15) | 6.5 (6.5–6.5) | – | 0.0% |
| Cf | 400 | 400 (400–400) | 3.2 (3.1–3.3) | 25.4 (19.7–31.1) | 75.6 (58.3–92.9) | 0.00% | 0.84 (0.82–0.86) | 0.44 (0.44–0.44) | 0.05 (0.05–0.05) | 0.14 (0.14–0.14) | 0.47 (0.47–0.47) | 3.89 (3.72–4.06) | 0.64 (0.64–0.65) | 2.2 (2.2–2.2) | L1 86%, L2 27%, token 80% | 3.0% (2.9–3.0) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C0 | 400 | 2588.6 | 11.8 | 190 | 200.0/200 | 12.24 | 1.85 | 863.8 |
| Cf | 400 | 12.0 | 1.1 | 0 | 2.0/6 | 2.68 | 0.56 | 113.1 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C0 | Cf |
|---|---|---|
| search_mine | 6958.0 | 38.7 |
| list_mine | 6886.1 | 17.7 |
| list_public | 6719.5 | 26.5 |
| share_create | 5756.3 | 28.4 |
| version_get | 5570.0 | 18.7 |
| put | 5569.7 | 52.6 |
| history | 5569.5 | 17.2 |
| share_header | 5455.3 | 20.8 |
| share_open | 5430.5 | 19.2 |
| snapshot | 5144.3 | 37.2 |
| restore | 5091.2 | 36.2 |
| open_revisit | 5063.6 | 16.4 |
| open_owner | 5053.0 | 19.1 |
| public_read | 4922.0 | 15.0 |

![p95 w2](charts/fixed_w2.png)
![CPU w2](charts/cpu_w2.png)
![Thao tác w2](charts/ops_w2_400.png)

Câu SQL tốn thời gian nhất (`C0_w2_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.099 | 123.41 | 46% | `select … from diagrams de1_0 where de1_0.is_public` |
| 0.119 | 36.87 | 16% | `select … from diagrams de1_0 where de1_0.owner_id=$1 fetch first $2 rows only` |
| 0.035 | 73.50 | 10% | `select … from diagrams de1_0 where de1_0.is_public offset $1 rows fetch first $2 rows only` |
| 0.082 | 30.94 | 10% | `select … from diagrams de1_0 where de1_0.owner_id=$1 and upper(de1_0.title) like upper($2) escape $4 fetch first $3 rows only` |
| 0.927 | 2.13 | 7% | `select … from diagrams de1_0 where de1_0.id=$1` |
| 0.060 | 21.54 | 5% | `select … from diagrams de1_0 where de1_0.owner_id=$1 and upper(de1_0.title) like upper($2) escape $3` |

## W3

### Sức chứa: throughput tối đa còn giữ p95 ≤ 100 ms, lỗi < 1%

| Cấu hình | Tốc độ tối đa đạt SLO (req/s) | Số lần lặp |
|---|---|---|
| C0 | – | 2 |
| Cf | 10 | 2 |

Từng bậc tải (lần lặp đầu):

| Cấu hình | Mục tiêu | Đạt | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL |
|---|---|---|---|---|---|---|---|
| C0 | 10 ✗ | 10 | 137.9 | 181.6 | 0.00% | 0.17 | 0.27 |
| C0 | 30 ✗ | 30 | 191.9 | 240.8 | 0.00% | 0.69 | 1.04 |
| C0 | 50 ✗ | 3 | 1734.6 | 2074.6 | 0.00% | 1.02 | 1.96 |
| Cf | 10 | 10 | 88.8 | 145.3 | 0.00% | 0.15 | 0.08 |
| Cf | 30 ✗ | 30 | 118.1 | 157.5 | 0.00% | 0.41 | 0.24 |
| Cf | 50 ✗ | 50 | 117.3 | 177.7 | 0.00% | 0.54 | 0.44 |
| Cf | 70 ✗ | 70 | 174.7 | 406.9 | 0.00% | 0.92 | 0.67 |
| Cf | 90 ✗ | 90 | 272.2 | 596.8 | 0.00% | 1.08 | 0.95 |
| Cf | 110 ✗ | 57 | 1113.6 | 2033.6 | 0.00% | 1.41 | 1.07 |

![Sức chứa w3](charts/capacity_w3.png)

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C0 | 20 | 20 | 28.9 (28.8–28.9) | 171.5 (167.8–175.2) | 230.4 (224.9–235.8) | 0.00% | 0.44 (0.44–0.44) | 0.70 (0.70–0.71) | 0.00 | – | 0.12 (0.12–0.12) | 49.49 (49.13–49.84) | 2.17 (2.16–2.18) | 89.1 (88.1–90.1) | – | 0.0% |
| Cf | 20 | 20 | 6.0 (6.0–6.1) | 117.9 (117.0–118.9) | 162.8 (162.6–163.1) | 0.00% | 0.26 (0.25–0.26) | 0.17 (0.17–0.18) | 0.02 (0.02–0.02) | 0.05 (0.05–0.05) | 0.11 (0.11–0.11) | 17.42 (17.25–17.59) | 0.65 (0.65–0.66) | 55.6 (55.5–55.6) | L1 84%, L2 66%, token 84% | 2.4% (2.4–2.4) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C0 | 20 | 170.1 | 1.3 | 0 | 1.3/3 | 2.99 | 2.40 | 895.7 |
| Cf | 20 | 115.7 | 0.2 | 0 | 0.4/2 | 1.82 | 0.73 | 109.3 |

p95 theo thao tác ở mức 20 (ms, trung vị):

| Thao tác | C0 | Cf |
|---|---|---|
| restore | 300.1 | 69.5 |
| put | 236.3 | 177.5 |
| snapshot | 161.7 | 50.9 |
| history | 146.0 | 5.8 |
| list_public | 107.2 | 7.0 |
| list_mine | 97.4 | 5.9 |
| version_get | 71.7 | 39.3 |
| search_mine | 67.3 | 12.1 |
| share_create | 45.6 | 12.8 |
| open_revisit | 42.0 | 7.7 |
| share_open | 41.0 | 23.1 |
| open_owner | 40.8 | 32.1 |
| share_header | 38.9 | 17.0 |
| public_read | 38.7 | 23.5 |

![p95 w3](charts/fixed_w3.png)
![CPU w3](charts/cpu_w3.png)
![Thao tác w3](charts/ops_w3_20.png)

Câu SQL tốn thời gian nhất (`C0_w3_fixed20_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.904 | 17.43 | 56% | `select … from diagrams de1_0 where de1_0.id=$1` |
| 0.095 | 37.05 | 12% | `update diagrams set created_at=$1,data=$2,diagram_type=$3,is_public=$4,owner_id=$5,title=$6,updated_at=$7,updated_by=$8,version=$9 where ...` |
| 0.103 | 25.19 | 9% | `select … from diagrams de1_0 where de1_0.is_public` |
| 0.061 | 39.29 | 8% | `select … from diagram_versions dve1_0 where dve1_0.diagram_id=$1 order by dve1_0.version_number desc` |
| 0.046 | 35.92 | 6% | `insert into diagram_versions (created_at,created_by,data,diagram_id,note,version_number,id) values ($1,$2,$3,$4,$5,$6,$7)` |
| 0.110 | 11.92 | 5% | `select … from diagrams de1_0 where de1_0.owner_id=$1 fetch first $2 rows only` |

## W4

### Mô hình tải đóng (số VU cố định, không nghỉ)

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | VU | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Cf3h | 20 | 20 | 24.6 (24.3–24.9) | 47.3 (45.4–49.1) | 68.5 (63.7–73.3) | 0.00% | 0.48 (0.47–0.48) | 0.14 (0.14–0.15) | 0.02 (0.02–0.02) | 0.02 (0.02–0.02) | 0.18 (0.18–0.18) | 23.70 (23.57–23.84) | 4.01 (4.01–4.01) | 19.5 (19.5–19.5) | L1 36%, L2 100%, token 100% | 0.0% |
| Cf3h | 50 | 50 (49–50) | 80.8 (78.7–83.0) | 262.1 (259.9–264.2) | 613.3 (449.8–776.8) | 0.00% | 0.98 (0.98–0.99) | 0.39 (0.39–0.39) | 0.05 (0.05–0.05) | 0.09 (0.09–0.09) | 0.87 (0.87–0.87) | 56.83 (54.46–59.21) | 4.00 (4.00–4.00) | 27.6 (26.3–28.8) | L1 35%, L2 100%, token 100% | 0.0% |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | VU | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| Cf3h | 20 | 40.7 | 0.4 | 0 | 0.5/2 | 1.61 | 1.48 | 96.9 |
| Cf3h | 50 | 161.8 | 2.8 | 0 | 3.0/11 | 3.27 | 1.05 | 130.9 |

p95 theo thao tác ở mức 50 (ms, trung vị):

| Thao tác | Cf3h |
|---|---|
| patch | 262.1 |

![CPU w4](charts/cpu_w4.png)
![Thao tác w4](charts/ops_w4_50.png)

Câu SQL tốn thời gian nhất (`Cf3h_w4_closed50_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 1.000 | 103.44 | 93% | `select … from diagrams WHERE id = $1 FOR UPDATE` |
| 1.000 | 5.44 | 5% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), content_hash = $4, is_public = CASE WHEN $5 THEN $6 ELSE is_...` |
| 1.000 | 1.92 | 2% | `select … from diagrams WHERE id = $1` |
| 1.000 | 0.34 | 0% | `WITH trimmed AS ( DELETE FROM diagram_ops WHERE diagram_id = $1 AND version <= $2 - $3 ) INSERT INTO diagram_ops (diagram_id, version, op...` |
| 0.000 | 11.11 | 0% | `COPY ( SELECT c.relname, pg_total_relation_size ( c.oid ) AS total_bytes, pg_relation_size ( c.oid ) AS heap_bytes, COALESCE ( pg_total_r...` |
| 0.000 | 2.98 | 0% | `INSERT INTO diagrams (id, title, diagram_type, data, content_hash, version, is_public, owner_id, updated_by, created_at, updated_at) VALU...` |

## W7

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Cf3h | 400 | 399 (399–400) | 14.4 (8.8–20.0) | 99.9 (57.3–142.5) | 242.5 (121.8–363.2) | 0.00% (0.00–0.00) | 1.95 (1.84–2.07) | 0.50 (0.48–0.53) | 0.06 (0.06–0.06) | 0.13 (0.13–0.13) | 0.50 (0.49–0.51) | 15.78 (9.48–22.07) | 0.65 (0.64–0.65) | 2.2 (2.2–2.2) | L1 73%, L2 61%, token 80% | 2.9% (2.9–3.0) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| Cf3h | 400 | 52.7 | 2.7 | 38 | 7.0/52 | 13.28 | 0.56 | 131.8 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | Cf3h |
|---|---|
| put | 179.8 |
| search_mine | 171.4 |
| restore | 147.0 |
| snapshot | 119.8 |
| share_create | 116.9 |
| list_public | 99.2 |
| list_mine | 91.5 |
| share_header | 87.2 |
| share_open | 83.0 |
| history | 78.4 |
| version_get | 77.3 |
| open_owner | 74.8 |
| public_read | 72.5 |
| open_revisit | 62.0 |

![p95 w7](charts/fixed_w7.png)
![CPU w7](charts/cpu_w7.png)
![Thao tác w7](charts/ops_w7_400.png)

Câu SQL tốn thời gian nhất (`Cf3h_w7_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 31.44 | 40% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.079 | 12.23 | 31% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), content_hash = $4, is_public = CASE WHEN $5 THEN $6 ELSE is_...` |
| 0.050 | 9.91 | 16% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.088 | 2.61 | 7% | `select … from diagrams WHERE id = $1` |
| 0.060 | 1.59 | 3% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.030 | 0.83 | 1% | `WITH d AS ( SELECT id, data, content_hash AS hash FROM diagrams WHERE id = $1 ), content AS ( INSERT INTO diagram_contents (diagram_id, h...` |

## W7r

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Cf3h | 400 | 390 (384–396) | 31.1 (21.8–40.4) | 657.8 (183.7–1131.8) | 2292.1 (773.2–3810.9) | 0.00% | 1.82 (1.48–2.15) | 0.52 (0.50–0.53) | 0.05 (0.05–0.05) | 0.12 (0.11–0.12) | 0.52 (0.50–0.54) | 107.75 (38.05–177.44) | 0.63 (0.62–0.63) | 2.1 (2.0–2.2) | L1 72%, L2 66%, token 79% | 4.2% (3.9–4.4) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| Cf3h | 400 | 525.3 | 4.9 | 296 | 45.2/312 | 34.13 | 0.53 | 142.6 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | Cf3h |
|---|---|
| snapshot | 1424.0 |
| put | 1391.7 |
| share_create | 1237.6 |
| list_public | 1215.0 |
| search_mine | 1185.4 |
| restore | 1143.5 |
| list_mine | 1089.5 |
| history | 1087.0 |
| version_get | 647.6 |
| share_header | 425.4 |
| share_open | 389.1 |
| open_owner | 294.3 |
| public_read | 278.8 |
| open_revisit | 232.0 |

![p95 w7r](charts/fixed_w7r.png)
![CPU w7r](charts/cpu_w7r.png)
![Thao tác w7r](charts/ops_w7r_400.png)

Câu SQL tốn thời gian nhất (`Cf3h_w7r_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 50.34 | 45% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 15.13 | 27% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), content_hash = $4, is_public = CASE WHEN $5 THEN $6 ELSE is_...` |
| 0.049 | 15.30 | 17% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.069 | 3.62 | 6% | `select … from diagrams WHERE id = $1` |
| 0.060 | 2.49 | 3% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.031 | 0.94 | 1% | `WITH d AS ( SELECT id, data, content_hash AS hash FROM diagrams WHERE id = $1 ), content AS ( INSERT INTO diagram_contents (diagram_id, h...` |

## Sự cố: một instance chết, khởi động lại cuốn chiếu (W7, B4)

Số liệu phía Nginx từng giây (`timeline.csv`, từ log truy cập), chỉ trong pha đo. Cửa sổ sự cố: từ sự kiện đầu tới 10 giây sau sự kiện cuối. Giây xấu: Nginx trả 5xx, hoặc p99 của giây đó vượt cả SLO 100 ms lẫn 2 lần p99 trước sự cố. Ổn định lại: từ lúc `kill -9` (W7) hoặc lúc instance cuối nhận lại traffic (W7r) tới đầu đoạn 10 giây liền không có giây xấu nào. Khởi động: từ lúc bật lại tới lúc readiness báo sẵn sàng, từng instance. "Gửi lại": request Nginx chuyển sang instance khác khi instance đầu lỗi; POST và PATCH chỉ được chuyển khi chưa gửi được (lỗi lúc kết nối), đã gửi thì không bao giờ gửi lại. PUT đã ghi xong ở instance chết rồi được gửi lại thì nhận 409 (VU đọc lại version). Không phản hồi: request k6 hết 60 giây chờ.

| Lần chạy | Sự cố | Request | Lỗi 5xx (POST, PATCH) | Không phản hồi | 409 | Gửi lại | Lỗi trong cửa sổ sự cố | Giây xấu | Ổn định lại (s) | Khởi động (s) | p99 trước / lớn nhất trong / sau (ms) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `Cf3h_w7_fixed400_r1` | kill -9 rồi bật lại | 71803 | 1 (1) | 0 | 0 | 41 | 0.00% (1/48205 trong 129 s) | 6 | 1 | 59 | 79.0 / 266.0 / – |
| `Cf3h_w7_fixed400_r2` | kill -9 rồi bật lại | 71560 | 2 (2) | 0 | 0 | 52 | 0.00% (2/47947 trong 135 s) | 10 | 4 | 65 | 148.0 / 1339.0 / – |
| `Cf3h_w7r_fixed400_r1` | khởi động lại cuốn chiếu, chờ 60 s | 166172 | 0 (0) | 0 | 0 | 0 | 0.00% (0/138562 trong 377 s) | 123 | chưa | 66, 82, 86 | 83.0 / 5023.0 / – |
| `Cf3h_w7r_fixed400_r2` | khởi động lại cuốn chiếu, chờ 60 s | 161145 | 0 (0) | 0 | 0 | 0 | 0.00% (0/133883 trong 450 s) | 153 | chưa | 166, 120, 20 | 163.0 / 12994.0 / – |

Sự kiện (giây kể từ đầu pha đo):

- `Cf3h_w7_fixed400_r1`: 59.5 kill -9 1, 119.4 bật lại 1, 178.2 sẵn sàng 1
- `Cf3h_w7_fixed400_r2`: 59.5 kill -9 1, 119.5 bật lại 1, 185.0 sẵn sàng 1
- `Cf3h_w7r_fixed400_r1`: 69.1 Nginx thôi gửi 1, 69.7 tắt êm 1, 71.6 bật lại 1, 137.9 sẵn sàng 1, 137.9 nhận lại traffic 1, 198.5 Nginx thôi gửi 2, 199.4 tắt êm 2, 201.4 bật lại 2, 283.8 sẵn sàng 2, 283.8 nhận lại traffic 2, 344.5 Nginx thôi gửi 3, 345.9 tắt êm 3, 349.5 bật lại 3, 435.8 sẵn sàng 3, 435.8 nhận lại traffic 3
- `Cf3h_w7r_fixed400_r2`: 69.8 Nginx thôi gửi 1, 70.7 tắt êm 1, 73.1 bật lại 1, 239.6 sẵn sàng 1, 239.6 nhận lại traffic 1, 301.7 Nginx thôi gửi 2, 305.0 tắt êm 2, 309.3 bật lại 2, 429.0 sẵn sàng 2, 429.0 nhận lại traffic 2, 489.3 Nginx thôi gửi 3, 489.4 tắt êm 3, 490.4 bật lại 3, 510.0 sẵn sàng 3, 510.0 nhận lại traffic 3

![incident_Cf3h_w7_fixed400_r1.png](charts/incident_Cf3h_w7_fixed400_r1.png)
![incident_Cf3h_w7r_fixed400_r1.png](charts/incident_Cf3h_w7r_fixed400_r1.png)

## Cộng tác (W4, B8)

Mỗi người sửa một node riêng của cùng một sơ đồ cỡ M, trung bình 1000 ms một lần (±50%, lịch sửa có seed 20261212, như nhau ở mọi cấu hình), mọi người dùng chung một link quyền sửa. **put** (cách trước B8): đọc sơ đồ mới nhất, đổi node của mình, PUT cả sơ đồ kèm version, 409 thì đọc lại và thử lại (tối đa 10 lần); người khác thấy thay đổi ở lần đọc kế tiếp của họ. **patch** (B8): một thao tác `node.update` qua `PATCH /diagrams/{id}/content`, thay đổi của người khác tới qua WebSocket STOMP (`/topic/diagrams/{id}`). Mỗi người có tối đa một lần sửa đang chạy: tới lượt mà lần trước chưa xong thì lượt đó bị bỏ.

Byte mỗi lần sửa: body client gửi để ghi (gồm lần thử lại) và body mọi client nhận để theo kịp (GET, response của lần ghi, tin WebSocket gửi tới mọi người theo dõi), chia cho số lần sửa xong. Xác nhận: từ lúc sửa tới khi server trả lời đã ghi (put: gồm GET và lần thử lại). Lan truyền: từ lúc sửa tới lúc một người khác thấy giá trị mới, mỗi cặp (lần sửa, người nhận) một mẫu. QA-C1: 409 dưới 0.1% số lần ghi và lan truyền p95 ≤ 200 ms. Trung vị (min–max) qua các lần lặp.

| Người sửa | Cấu hình | Cách sửa | Instance | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi lần sửa | Xác nhận p50 / p95 (ms) | Lan truyền p50 / p95 / p99 (ms) | QA-C1 |
|---|---|---|---|---|---|---|---|---|---|
| 20 | Cf3h | patch | 3 | 19.9 | 0.0% | 117 B / 7564 B (7563–7564) | 26 (25–26) / 48 (46–50) | 24 (24–25) / 47 (45–49) / 68 (63–73) | đạt |
| 50 | Cf3h | patch | 3 | 49.6 (49.4–49.8) | 0.0% | 118 B (118–118) / 18.5 KB (18.5–18.5) | 82 (80–84) / 270 (268–272) | 66 (64–67) / 232 (230–233) / 564 (411–718) | không đạt |

Phía server ở cùng các lần chạy (trung vị qua các lần lặp; CPU app là tổng các instance):

| Người sửa | Cấu hình | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | SQL/request | Transaction CSDL/request | Kết nối CSDL đang dùng | GC (ms/giây) |
|---|---|---|---|---|---|---|---|---|---|---|
| 20 | Cf3h | 0.48 (0.47–0.48) | 0.14 (0.14–0.15) | 0.02 (0.02–0.02) | 0.02 (0.02–0.02) | 0.18 (0.18–0.18) | 4.01 (4.01–4.01) | 1.48 (1.47–1.48) | 0.4 | 1.61 (1.47–1.75) |
| 50 | Cf3h | 0.98 (0.98–0.99) | 0.39 (0.39–0.39) | 0.05 (0.05–0.05) | 0.09 (0.09–0.09) | 0.87 (0.87–0.87) | 4.00 (4.00–4.00) | 1.05 (1.04–1.05) | 2.8 (2.8–2.9) | 3.27 (2.04–4.50) |

Toàn vẹn (cả lần chạy, mọi lần lặp): version của sơ đồ tăng đúng bằng số lần sửa xong, dòng sự kiện của mỗi phiên không hụt version và không sai thứ tự; lần chạy lệch được ghi ở phần kiểm tra tính hợp lệ.

4/4 lần chạy đạt mọi kiểm tra toàn vẹn.

Dòng sự kiện (cả lần chạy, cộng mọi phiên hoặc mọi instance, trung vị qua các lần lặp). Client: version hụt và lần sai thứ tự k6 thấy. Server (`diagramio.collab.events`): sự kiện tới sớm phải chờ version trước, version bị bỏ qua sau `reorder-wait`, sự kiện tới muộn hoặc trùng nên bị bỏ, sự kiện bỏ vì hàng đợi đầy, publish lên Redis lỗi. "–": bản đang đo chưa có bộ đếm đó (chờ, bỏ qua, tới muộn có từ v2.8.1).

| Người sửa | Cấu hình | Client: hụt / sai thứ tự | Server: chờ thứ tự | Bỏ qua sau khi chờ | Tới muộn hoặc trùng | Hàng đợi đầy | Publish Redis lỗi |
|---|---|---|---|---|---|---|---|
| 20 | Cf3h | 0 / 0 | 0 | 0 | 0 | 0 | 0 |
| 50 | Cf3h | 0 / 0 | 14 (12–17) | 0 | 0 | 0 | 0 |

![W4](charts/collab_w4.png)

## Dung lượng phiên bản (B7, QA-ST1)

Dung lượng là phần tăng của `diagram_versions` cộng `diagram_contents` (gồm TOAST và index) từ ngay trước k6 tới sau khi app dừng; phiên bản, nội dung là số dòng thật sự thêm vào hai bảng đó (`pg_stat_user_tables`). Cột "so với C0" so byte cho mỗi phiên bản (W2, W3 chạy theo thời gian nên số phiên bản mỗi cấu hình hơi khác nhau). QA-ST1: WH thêm ít hơn C0 ít nhất 50% byte cho mỗi phiên bản. Trung vị (min–max) qua các lần lặp.

| Kịch bản | Cấu hình | Phiên bản thêm | Nội dung thêm | Tăng `diagram_versions` (MB) | Tăng `diagram_contents` (MB) | Tổng tăng (MB) | Trong đó TOAST (MB) | KB/phiên bản | So với C0 | QA-ST1 |
|---|---|---|---|---|---|---|---|---|---|---|
| W1 | C0 | 78424 (76922–79926) | – | 90.1 (88.3–91.9) | – | 90.1 (88.3–91.9) | 0.0 | 1.2 (1.2–1.2) | – | – |
| W1 | Cf | 87087 (83420–90754) | 43544 (41710–45377) | 4.7 (3.9–5.6) | 50.4 (48.2–52.7) | 55.2 (52.1–58.3) | 0.0 | 0.6 (0.6–0.7) | -45% (-46–-44) | – |
| W2 | C0 | 3089 (1769–4522) | – | 25.8 (13.0–38.0) | – | 25.8 (13.0–38.0) | 22.9 (11.7–33.9) | 8.4 (7.5–8.8) | – | – |
| W2 | Cf | 6470 (6272–7694) | 4508 (4262–5424) | 0.0 | 37.8 (35.1–41.3) | 37.8 (35.1–41.3) | 33.5 (31.2–36.0) | 5.7 (5.5–6.2) | -31% (-34–-26) | – |
| W3 | C0 | 252 (147–358) | – | 61.2 (35.7–89.7) | – | 61.2 (35.7–89.7) | 61.2 (35.7–89.7) | 249.2 (247.7–256.7) | – | – |
| W3 | Cf | 377 (300–569) | 238 (183–340) | 0.0 | 57.9 (44.5–82.2) | 57.9 (44.5–82.2) | 57.8 (44.5–82.2) | 152.8 (148.0–161.3) | -39% (-41–-35) | – |
| W7 | Cf3h | 6385 (6383–6387) | 4460 (4277–4643) | 0.0 | 36.4 (36.2–36.7) | 36.4 (36.2–36.7) | 32.3 (32.3–32.3) | 5.8 (5.8–5.9) | – | – |
| W7r | Cf3h | 11216 (11103–11328) | 7954 (7602–8306) | 0.0 | 64.7 (61.2–68.3) | 64.7 (61.2–68.3) | 57.3 (54.2–60.4) | 5.9 (5.5–6.3) | – | – |

Migration trên CSDL mẫu: jar mới hơn chạy migration của nó một lần trên bản chép của CSDL mẫu chung (`bench/kaggle/migrate_template.sh`), thời gian khởi động gồm cả migration; bảng phiên bản là `diagram_versions` cộng `diagram_contents`, sau `VACUUM`.

- Cf: Migrating schema "public" to version "4 - phase2 indexes"; Migrating schema "public" to version "5 - refresh token family"; Migrating schema "public" to version "6 - export jobs"; Migrating schema "public" to version "7 - version contents"; Migrating schema "public" to version "8 - diagram content hash not null"; Migrating schema "public" to version "9 - diagram ops"; Successfully applied 6 migrations to schema "public", now at version v9 (execution time 01:21.113s); app sẵn sàng sau 101.7 s (gồm migration). Bảng phiên bản 604.7 MB → 650.3 MB, cả CSDL 1074.0 MB → 1183.2 MB.

## Flame graph CPU

Lấy ở giữa pha đo, lần chạy riêng không tính vào số liệu ở trên.

- `C0_w2_fixed400_rprof`: [flame.html](C0_w2_fixed400_rprof/flame.html) (sự kiện `cpu`)
- `C0_w3_fixed20_rprof`: [flame.html](C0_w3_fixed20_rprof/flame.html) (sự kiện `cpu`)
- `Cf3h_w2_fixed400_rprof`: [flame.html](Cf3h_w2_fixed400_rprof/flame.html) (sự kiện `cpu`)
- `Cf3h_w3_fixed20_rprof`: [flame.html](Cf3h_w3_fixed20_rprof/flame.html) (sự kiện `cpu`)
- `Cf_w2_fixed400_rprof`: [flame.html](Cf_w2_fixed400_rprof/flame.html) (sự kiện `cpu`)
- `Cf_w3_fixed20_rprof`: [flame.html](Cf_w3_fixed20_rprof/flame.html) (sự kiện `cpu`)
