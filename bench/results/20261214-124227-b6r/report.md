# Kết quả đo: 20261214-124227-b6r

Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: [ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).

## Môi trường

- Máy: Intel(R) Xeon(R) CPU @ 2.20GHz, 4 vCPU (2 luồng/nhân), RAM 31Gi
- Hệ điều hành: Ubuntu 24.04.5 LTS
- Bố trí CPU: hệ thống được đo 0,1,2, tạo tải 3
- Phần mềm: openjdk version "21.0.13.1" 2026-11-17 LTS; k6 v2.3.0; PostgreSQL 16.16
- Cấu hình C6: `HEAD` (commit `e2f722fc0c`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối; 1 worker xuất sơ đồ (nice 10)
- Cấu hình C6i: `HEAD` (commit `e2f722fc0c`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối; 1 worker xuất sơ đồ (SCHED_IDLE)
- Cấu hình C6w2i: `HEAD` (commit `e2f722fc0c`), tham số `--diagramio.cache.mode=two-level`; 1 instance sau Nginx, mỗi instance heap 2048 MB, pool 12 kết nối; 2 worker xuất sơ đồ (SCHED_IDLE)
- Dữ liệu: scale 1.0, seed 20261123: 2000 user, 50000 sơ đồ (1582 MB data), 148345 phiên bản, 20000 link

## Kiểm tra tính hợp lệ của phép đo

Cả 6 lần chạy đều hợp lệ: k6 không bão hòa CPU, không có steal đáng kể, đạt tốc độ đến yêu cầu, không có 409 giả tạo, không checkpoint giữa lần đo.

## W6

### Độ trễ ở tốc độ đến cố định

Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.

| Cấu hình | Tốc độ đến | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | Server trung bình (ms) | SQL/request | Khối TOAST/request | Trúng cache | 304 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | 400 | 400 | 2.9 (2.8–3.0) | 19.8 (19.6–20.0) | 59.4 (56.6–62.1) | 0.00% | 0.74 (0.72–0.77) | 0.45 (0.45–0.45) | 0.05 (0.05–0.05) | 0.12 (0.12–0.12) | 0.44 (0.43–0.45) | 3.70 (3.64–3.76) | 0.65 (0.65–0.65) | 2.7 (2.6–2.8) | L1 86%, L2 29%, token 80% | 2.9% (2.9–3.0) |
| C6i | 400 | 400 | 2.9 (2.7–3.1) | 20.1 (17.4–22.8) | 56.9 (46.6–67.1) | 0.00% | 0.75 (0.71–0.79) | 0.47 (0.44–0.50) | 0.05 (0.05–0.05) | 0.12 (0.12–0.12) | 0.45 (0.44–0.47) | 3.79 (3.50–4.07) | 0.66 (0.65–0.66) | 2.1 (2.1–2.2) | L1 85%, L2 30%, token 80% | 3.0% (3.0–3.0) |
| C6w2i | 400 | 400 (399–400) | 3.0 (2.8–3.3) | 30.6 (21.4–39.8) | 112.2 (70.2–154.3) | 0.00% | 0.76 (0.73–0.80) | 0.49 (0.44–0.53) | 0.05 (0.05–0.05) | 0.12 (0.12–0.13) | 0.47 (0.45–0.49) | 4.36 (3.60–5.12) | 0.65 (0.65–0.65) | 2.7 (2.7–2.7) | L1 85%, L2 30%, token 80% | 2.9% (2.9–2.9) |

Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, mỗi câu như vậy là một transaction riêng ở PostgreSQL:

| Cấu hình | Tốc độ đến | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |
|---|---|---|---|---|---|---|---|---|
| C6 | 400 | 11.4 | 0.7 | 0 | 1.5/6 | 2.47 | 0.57 | 124.0 |
| C6i | 400 | 12.0 | 0.9 | 0 | 1.5/6 | 3.09 | 0.57 | 147.1 |
| C6w2i | 400 | 13.2 | 0.8 | 0 | 1.3/4 | 2.67 | 0.57 | 132.6 |

p95 theo thao tác ở mức 400 (ms, trung vị):

| Thao tác | C6 | C6i | C6w2i |
|---|---|---|---|
| search_mine | 37.0 | 34.9 | 57.5 |
| put | 36.2 | 37.0 | 68.7 |
| snapshot | 29.5 | 29.2 | 46.7 |
| restore | 26.9 | 27.3 | 41.2 |
| list_public | 20.7 | 26.2 | 31.7 |
| share_create | 20.3 | 22.2 | 29.5 |
| share_header | 13.9 | 14.0 | 26.4 |
| list_mine | 13.7 | 13.7 | 22.3 |
| share_open | 13.4 | 14.6 | 25.8 |
| open_owner | 12.4 | 13.1 | 21.2 |
| version_get | 12.1 | 11.7 | 23.3 |
| history | 11.5 | 12.8 | 19.3 |
| public_read | 11.0 | 12.0 | 22.0 |
| open_revisit | 9.5 | 9.4 | 16.4 |

![p95 w6](charts/fixed_w6.png)
![CPU w6](charts/cpu_w6.png)
![Thao tác w6](charts/ops_w6_400.png)

Câu SQL tốn thời gian nhất (`C6_w6_fixed400_r1`):

| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |
|---|---|---|---|
| 0.040 | 9.44 | 37% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1 AND title ILIKE $2 ESCAPE $7) t LEFT JOIN LATERAL (SELECT id, t...` |
| 0.079 | 3.97 | 31% | `UPDATE diagrams SET title = $1, diagram_type = $2, data = CAST($3 AS jsonb), is_public = CASE WHEN $4 THEN $5 ELSE is_public END, updated...` |
| 0.050 | 3.49 | 17% | `select … from (SELECT count(*) AS total FROM diagrams WHERE is_public) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, is_p...` |
| 0.087 | 0.86 | 7% | `select … from diagrams WHERE id = $1` |
| 0.059 | 0.87 | 5% | `select … from (SELECT count(*) AS total FROM diagrams WHERE owner_id = $1) t LEFT JOIN LATERAL (SELECT id, title, diagram_type, version, ...` |
| 0.000 | 53.94 | 1% | `UPDATE export_jobs SET status = $4, result = $1, error = $5, locked_until = $6, finished_at = now() WHERE id = $2 AND attempts = $3 AND s...` |

## Xuất sơ đồ (W6, B6)

W2 ở tốc độ cố định, cộng 30 yêu cầu xuất PNG các sơ đồ cỡ L (mỗi yêu cầu một sơ đồ, do chủ sơ đồ xuất) rải đều trong 10 giây từ giây 60 của pha đo. Cửa sổ "trong" kéo 60 giây để gồm cả lúc worker còn vẽ. Bản đồng bộ vẽ ngay trong request (`GET /diagrams/{id}/export`, cách làm trước B6); bản bất đồng bộ tạo job (202), hỏi trạng thái theo `Retry-After` rồi tải file, worker là tiến trình riêng chạy với độ ưu tiên thấp trên cùng CPU. W6k: worker 1 bị `kill -9` giữa đợt xuất; job nó đang vẽ phải được worker còn lại lấy lại khi hết hạn giữ việc. Trung vị (min–max) qua các lần lặp.

QA-P4: p95 của các endpoint khác trong đợt xuất tăng không quá 20% so với trước đợt xuất, và mọi yêu cầu xuất đều có file.

| Cấu hình | Kịch bản | p95 trước (ms) | p95 trong (ms) | p95 sau (ms) | Tăng | Theo ô 10 giây: trước / trong (ms) | Tăng (theo ô) | Lỗi W2 trong đợt | Iteration W2 bị bỏ | Có file | QA-P4 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | W6 | 13.7 (13.3–14.1) | 26.5 (25.6–27.4) | 16.7 (16.3–17.2) | 94% (82–106) | 13.4 (13.4–13.4) / 23.8 (23.5–24.1) | 78% (75–80) | 0.00% | 0 | 30/30 | không đạt |
| C6i | W6 | 18.4 (16.9–20.0) | 23.2 (19.1–27.2) | 17.9 (12.8–23.0) | 29% (-4–61) | 17.0 (16.8–17.1) / 21.4 (18.9–23.8) | 26% (10–42) | 0.00% | 826 (0–1652) | 30/30 | đạt 1/2 lần |
| C6w2i | W6 | 16.7 (15.3–18.0) | 30.3 (27.8–32.8) | 50.6 (15.7–85.5) | 84% (54–115) | 16.5 (15.8–17.2) / 31.7 (25.5–37.8) | 94% (49–140) | 0.00% | 158 (144–173) | 30/30 | không đạt |

Phía client (k6): thời gian từ lúc gửi yêu cầu tới lúc tải xong file, kết quả mỗi yêu cầu (có file, job lỗi hay 4xx/5xx, 429 do giới hạn số job đang chờ, quá 150 giây), p95 của request gửi yêu cầu (POST, hay GET của bản đồng bộ, gồm cả lúc vẽ), số lần hỏi trạng thái mỗi yêu cầu và p95 của request tải file.

| Cấu hình | Kịch bản | Cách xuất | Có file / lỗi / 429 / quá giờ | Tới khi có file p50 / p95 / max (s) | p95 gửi yêu cầu (ms) | Lần hỏi mỗi yêu cầu | p95 tải file (ms) |
|---|---|---|---|---|---|---|---|
| C6 | W6 | bất đồng bộ | 30 / 0 / 0 / 0 | 26.6 (26.3–26.8) / 39.2 (38.9–39.5) / 39.9 (39.3–40.4) | 72 (44–100) | 24.9 (24.7–25.1) | 104 (95–113) |
| C6i | W6 | bất đồng bộ | 30 / 0 / 0 / 0 | 28.5 (27.8–29.3) / 44.7 (42.9–46.6) / 46.4 (44.3–48.4) | 53 (38–68) | 27.5 (26.4–28.7) | 75 (69–82) |
| C6w2i | W6 | bất đồng bộ | 30 / 0 / 0 / 0 | 28.7 (27.3–30.0) / 38.7 (38.0–39.4) / 39.4 (38.4–40.4) | 45 (36–55) | 26.2 (25.2–27.1) | 104 (85–124) |

Phía server: job theo đồng hồ của CSDL (`export_jobs.csv`, chỉ bản bất đồng bộ): chờ trong hàng đợi (tạo job tới lần lấy việc cuối), vẽ (lần lấy việc cuối tới lúc xong), job phải thử lại (worker chết giữa chừng hay lỗi), số job xong mỗi phút (từ lúc bắt đầu job đầu tới lúc xong job cuối; không vượt được tốc độ đến 180 job/phút của đợt xuất). CPU và luồng Tomcat trong cửa sổ đợt xuất.

| Cấu hình | Kịch bản | Job xong / lỗi / còn dở | Chờ hàng đợi p50 / max (s) | Vẽ p50 / max (s) | Job thử lại | Job/phút | CPU worker tb / max (nhân) | CPU app trước / trong (nhân) | CPU bận trước / trong | Luồng Tomcat bận max trước / trong | Kết nối chờ max trong |
|---|---|---|---|---|---|---|---|---|---|---|---|
| C6 | W6 | 30 / 0 / 0 | 24.2 (23.9–24.5) / 38.5 (38.0–39.0) | 1.38 (1.31–1.46) / 4.71 (4.32–5.10) | 0 | 37 (36–37) | 0.76 (0.76–0.76) / 1.06 (1.03–1.08) | 0.71 (0.69–0.73) / 0.81 (0.78–0.84) | 47% (47–48) / 79% (77–80) | 4 (4–5) / 6 (5–8) | 0 |
| C6i | W6 | 30 / 0 / 0 | 26.3 (25.6–27.1) / 44.3 (42.4–46.1) | 1.63 (1.63–1.63) / 4.03 (3.84–4.21) | 0 | 33 (31–34) | 0.73 (0.73–0.74) / 0.98 (0.86–1.09) | 0.74 (0.73–0.75) / 0.79 (0.77–0.81) | 50% (50–50) / 78% (76–81) | 4 (3–6) / 6 (5–6) | 0 |
| C6w2i | W6 | 30 / 0 / 0 | 24.6 (22.9–26.2) / 37.0 (35.8–38.2) | 2.53 (2.47–2.60) / 7.87 (7.49–8.26) | 0 | 37 (37–38) | 0.99 (0.98–1.00) / 1.38 (1.37–1.39) | 0.74 (0.73–0.75) / 0.80 (0.80–0.81) | 49% (48–50) / 87% (86–88) | 4 (3–4) / 4 (2–5) | 0 |

Sơ đồ được xuất: trung vị 1.09 MB (1.00–1.10) JSON; file kết quả trung vị 1307 KB (1291–1332).

![W6](charts/exports_w6.png)

