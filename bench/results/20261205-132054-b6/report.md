# Kết quả đo: 20261205-132054-b6

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C6s: `HEAD` (commit `dd84ae8716`), tham số `--diagramio.cache.mode=two-level --diagramio.export.mode=sync`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối
- Cấu hình C6: `HEAD` (commit `dd84ae8716`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối; 1 worker xuất sơ đồ (nice 10)
- Cấu hình C6w2: `HEAD` (commit `dd84ae8716`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối; 2 worker xuất sơ đồ (nice 10)
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

| Lần chạy | Vấn đề |
|---|---|
| `C6s_w6_fixed400_r1` | 6 lệnh Redis (L2) lỗi trong lần chạy, 6 trong pha đo |

## W6

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | 400 | 400 (400–400) | 1.8 (1.7–1.8) | 13.4 (12.1–14.6) | 40.4 (34.1–46.7) | 0.00% | 0.55 (0.55–0.56) | 0.38 (0.37–0.39) | 0.04 (0.04–0.04) | 0.09 (0.09–0.09) | 0.34 (0.34–0.35) | 2.67 (2.65–2.70) | 0.65 (0.65–0.65) | 2.1 (2.1–2.2) | L1 86%, L2 27%, token 80% | 2.9% (2.9–2.9) |
| C6s | 400 | 399 (398–400) | 2.6 (2.6–2.6) | 73.9 (59.8–88.0) | 344.6 (186.2–503.0) | 0.00% | 0.97 (0.96–0.98) | 0.36 (0.36–0.37) | 0.03 (0.03–0.04) | 0.09 (0.09–0.09) | 0.34 (0.34–0.34) | 20.27 (17.97–22.58) | 0.65 (0.65–0.65) | 2.2 (2.2–2.3) | L1 85%, L2 27%, token 80% | 3.1% (3.0–3.1) |
| C6w2 | 400 | 400 (400–400) | 1.9 (1.8–2.0) | 15.3 (13.9–16.7) | 58.7 (39.3–78.0) | 0.00% | 0.58 (0.55–0.62) | 0.37 (0.37–0.37) | 0.04 (0.04–0.04) | 0.09 (0.09–0.10) | 0.35 (0.35–0.36) | 2.84 (2.77–2.92) | 0.65 (0.65–0.65) | 2.6 (2.6–2.6) | L1 86%, L2 27%, token 80% | 2.9% (2.9–3.0) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C6 | 400 | 8.5 | 0.7 | 0 | 1.3/7 | 3.15 | 0.57 | 129.3 |
| C6s | 400 | 41.2 | 1.9 | 15 | 8.5/58 | 6.24 | 0.56 | 136.0 |
| C6w2 | 400 | 9.0 | 0.8 | 0 | 1.4/6 | 3.03 | 0.57 | 122.7 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C6 | C6s | C6w2 |
|---|---|---|---|
| put | 26.0 | 151.9 | 29.2 |
| search_mine | 24.9 | 151.6 | 29.0 |
| snapshot | 21.9 | 82.8 | 24.0 |
| restore | 20.7 | 126.3 | 22.4 |
| share_create | 16.1 | 103.2 | 16.1 |
| list_public | 14.3 | 86.4 | 16.1 |
| share_open | 9.6 | 62.2 | 11.4 |
| list_mine | 9.4 | 60.0 | 10.6 |
| share_header | 9.3 | 62.4 | 11.2 |
| history | 7.9 | 58.1 | 8.9 |
| open_owner | 7.8 | 47.8 | 9.2 |
| version_get | 7.7 | 52.9 | 9.0 |
| public_read | 7.6 | 40.9 | 9.1 |
| open_revisit | 6.1 | 34.5 | 7.2 |

![p95 w6](charts/fixed_w6.png)
![CPU w6](charts/cpu_w6.png)
![Thao tác w6](charts/ops_w6_400.png)

Câu SQL tốn thời gian nhất (`C6_w6_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 7.26 | 38% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 2.71 | 28% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.050 | 2.54 | 17% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.087 | 0.74 | 8% | `select … from diagrams WHERE id = $1` |
| 0.059 | 0.67 | 5% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.000 | 46.22 | 1% | `UPDATE export_jobs SET status = $4, result = $1, error = $5, locked_until = $6, finished_at = now() WHERE id = $2 AND attempts = $3 AND s...` |

## W6k

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C6w2 | 400 | 400 | 1.9 (1.7–2.1) | 14.9 (14.3–15.5) | 49.0 (48.8–49.1) | 0.00% | 0.58 (0.55–0.61) | 0.40 (0.38–0.43) | 0.04 (0.04–0.04) | 0.10 (0.09–0.10) | 0.36 (0.35–0.38) | 2.89 (2.71–3.08) | 0.65 (0.65–0.65) | 2.7 (2.7–2.7) | L1 86%, L2 28%, token 80% | 2.9% (2.8–2.9) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C6w2 | 400 | 9.2 | 0.6 | 0 | 1.2/4 | 2.57 | 0.57 | 133.1 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C6w2 |
|---|---|
| put | 28.6 |
| search_mine | 28.6 |
| snapshot | 25.3 |
| restore | 21.3 |
| share_create | 16.4 |
| list_public | 15.8 |
| share_open | 10.7 |
| share_header | 10.2 |
| list_mine | 9.8 |
| history | 8.8 |
| open_owner | 8.6 |
| public_read | 8.2 |
| version_get | 8.1 |
| open_revisit | 6.5 |

![p95 w6k](charts/fixed_w6k.png)
![CPU w6k](charts/cpu_w6k.png)
![Thao tác w6k](charts/ops_w6k_400.png)

Câu SQL tốn thời gian nhất (`C6w2_w6k_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 7.38 | 36% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.080 | 3.43 | 33% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.050 | 2.60 | 16% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.087 | 0.76 | 8% | `select … from diagrams WHERE id = $1` |
| 0.060 | 0.69 | 5% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.000 | 44.21 | 1% | `UPDATE export_jobs SET status = $4, result = $1, error = $5, locked_until = $6, finished_at = now() WHERE id = $2 AND attempts = $3 AND s...` |

## Xuất sơ đồ (W6, B6)

W2 ở tốc độ cố định, cộng 30 yêu cầu xuất PNG các sơ đồ cỡ L (mỗi yêu cầu một sơ đồ, do chủ sơ đồ xuất) rải đều trong 10 giây từ giây 60 của pha đo. Cửa sổ "trong" kéo 60 giây để gồm cả lúc worker còn vẽ. Bản đồng bộ vẽ ngay trong request (`GET /diagrams/{id}/export`, cách làm trước B6); bản bất đồng bộ tạo job (202), hỏi trạng thái theo `Retry-After` rồi tải file, worker là tiến trình riêng chạy với độ ưu tiên thấp trên cùng CPU. W6k: worker 1 bị `kill -9` giữa đợt xuất; job nó đang vẽ phải được worker còn lại lấy lại khi hết hạn giữ việc. Trung vị (min–max) qua các lần lặp.

QA-P4: p95 của các endpoint khác trong đợt xuất tăng không quá 20% so với trước đợt xuất, và mọi yêu cầu xuất đều có file.

| Cấu hình | Kịch bản | p95 trước (ms) | p95 trong (ms) | p95 sau (ms) | Tăng | Theo ô 10 giây: trước / trong (ms) | Tăng (theo ô) | Lỗi W2 trong đợt | Iteration W2 bị bỏ | Có file | QA-P4 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | W6 | 11.0 (9.5–12.5) | 17.9 (17.3–18.5) | 10.8 (10.2–11.3) | 64% (48–81) | 10.4 (9.6–11.2) / 17.5 (16.2–18.8) | 69% (69–69) | 0.00% | 0 | 30/30 | không đạt |
| C6s | W6 | 11.4 (10.9–11.9) | 238.3 (131.9–344.7) | 10.8 (10.5–11.1) | 2040% (1011–3069) | 10.9 (10.3–11.5) / 123.2 (82.7–163.7) | 1054% (617–1492) | 0.00% | 174 (73–274) | 20 (17–24)/30 | không đạt |
| C6w2 | W6 | 12.2 (10.9–13.4) | 24.5 (20.4–28.6) | 9.9 (9.7–10.0) | 100% (86–114) | 10.3 (9.8–10.8) / 21.3 (20.9–21.7) | 107% (94–121) | 0.00% | 162 (76–248) | 30/30 | không đạt |
| C6w2 | W6k | 12.0 (10.7–13.2) | 19.2 (17.6–20.7) | 12.8 (10.7–15.0) | 63% (33–93) | 12.7 (10.8–14.5) / 19.1 (18.5–19.7) | 55% (28–82) | 0.00% | 0 | 30/30 | không đạt |

Phía client (k6): thời gian từ lúc gửi yêu cầu tới lúc tải xong file, kết quả mỗi yêu cầu (có file, job lỗi hay 4xx/5xx, 429 do giới hạn số job đang chờ, quá 150 giây), p95 của request gửi yêu cầu (POST, hay GET của bản đồng bộ, gồm cả lúc vẽ), số lần hỏi trạng thái mỗi yêu cầu và p95 của request tải file.

| Cấu hình | Kịch bản | Cách xuất | Có file / lỗi / 429 / quá giờ | Tới khi có file p50 / p95 / max (s) | p95 gửi yêu cầu (ms) | Lần hỏi mỗi yêu cầu | p95 tải file (ms) |
|---|---|---|---|---|---|---|---|
| C6 | W6 | bất đồng bộ | 30 / 0 / 0 / 0 | 18.7 (17.7–19.7) / 28.0 (26.7–29.2) / 28.7 (27.2–30.2) | 45 (43–47) | 17.4 (16.7–18.0) | 77 (66–88) |
| C6s | W6 | đồng bộ | 20 (17–24) / 10 (6–13) / 0 / 0 | 27.6 (27.1–28.2) / 29.3 (28.7–29.8) / 29.5 (29.1–29.8) | 30007 (30005–30008) | – | – |
| C6w2 | W6 | bất đồng bộ | 30 / 0 / 0 / 0 | 19.6 (18.4–20.7) / 27.0 (25.9–28.2) / 27.3 (26.5–28.2) | 62 (50–75) | 18.1 (17.1–19.0) | 107 (97–117) |
| C6w2 | W6k | bất đồng bộ | 30 / 0 / 0 / 0 | 20.5 (19.2–21.8) / 29.5 (28.2–30.8) / 62.0 (61.5–62.5) | 31 (30–33) | 20.2 (19.4–21.1) | 61 (61–61) |

Phía server: job theo đồng hồ của CSDL (`export_jobs.csv`, chỉ bản bất đồng bộ): chờ trong hàng đợi (tạo job tới lần lấy việc cuối), vẽ (lần lấy việc cuối tới lúc xong), job phải thử lại (worker chết giữa chừng hay lỗi), số job xong mỗi phút (từ lúc bắt đầu job đầu tới lúc xong job cuối; không vượt được tốc độ đến 180 job/phút của đợt xuất). CPU và luồng Tomcat trong cửa sổ đợt xuất.

| Cấu hình | Kịch bản | Job xong / lỗi / còn dở | Chờ hàng đợi p50 / max (s) | Vẽ p50 / max (s) | Job thử lại | Job/phút | CPU worker tb / max (nhân) | CPU app trước / trong (nhân) | CPU bận trước / trong | Luồng Tomcat bận max trước / trong | Kết nối chờ max trong |
|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | W6 | 30 / 0 / 0 | 16.5 (15.7–17.3) / 27.4 (26.1–28.6) | 1.05 (1.01–1.08) / 2.96 (2.72–3.20) | 0 | 48 (46–49) | 0.65 (0.64–0.66) / 1.23 (1.22–1.23) | 0.54 (0.54–0.55) / 0.62 (0.61–0.62) | 38% (38–39) / 64% (64–65) | 7 (5–9) / 4 (3–4) | 0 |
| C6s | W6 | – | – / – | – / – | – | – | – / – | 0.53 (0.52–0.55) / 1.85 (1.85–1.86) | 38% (37–39) / 80% (80–80) | 9 (4–14) / 58 (46–71) | 15 (1–29) |
| C6w2 | W6 | 30 / 0 / 0 | 16.0 (14.8–17.2) / 25.5 (24.5–26.5) | 2.03 (1.98–2.07) / 5.94 (5.10–6.78) | 0 | 49 (48–51) | 0.89 (0.89–0.89) / 1.61 (1.54–1.67) | 0.57 (0.55–0.59) / 0.66 (0.62–0.70) | 39% (38–39) / 74% (73–75) | 4 (3–5) / 4 (3–6) | 0 |
| C6w2 | W6k | 30 / 0 / 0 | 18.6 (17.5–19.7) / 60.5 (60.2–60.8) | 1.10 (1.10–1.10) / 5.12 (4.91–5.34) | 1 | 29 (29–29) | 0.67 (0.65–0.68) / 1.21 (1.15–1.28) | 0.58 (0.55–0.62) / 0.63 (0.61–0.66) | 40% (39–41) / 67% (65–69) | 2 (2–3) / 4 (4–5) | 0 |

Worker bị giết (W6k):

- `C6w2_w6k_fixed400_r1`: worker 1 bị `kill -9` ở giây 64.5 của pha đo; 1 job được lấy lại (1 xong), 30/30 job xong, 0 còn dở khi lần chạy kết thúc.
- `C6w2_w6k_fixed400_r2`: worker 1 bị `kill -9` ở giây 65.0 của pha đo; 1 job được lấy lại (1 xong), 30/30 job xong, 0 còn dở khi lần chạy kết thúc.

Sơ đồ được xuất: trung vị 1.07 MB (0.95–1.09) JSON; file kết quả trung vị 1291 KB (1239–1307).

![W6](charts/exports_w6.png)

