#!/usr/bin/env python3
"""Tổng hợp một phiên đo thành report.md, summary.csv và biểu đồ trong charts/.

    python3 bench/analysis/report.py bench/results/<phiên>

Với mỗi lần chạy (thư mục có meta.json): lấy số liệu k6 của pha đo, cắt số liệu phía server (procstat.csv,
prom.csv) đúng cửa sổ đo nhờ thời điểm bắt đầu kịch bản mà k6 ghi lại, quy thống kê PostgreSQL ra trên mỗi
request. Các lần lặp của cùng một phép đo được gộp bằng trung vị kèm min-max; lần chạy có profiler hoặc bị lỗi
không được gộp. Báo cáo kèm phần kiểm tra tính hợp lệ của phép đo (máy tạo tải không bão hòa, máy ảo không bị
chiếm CPU, đạt tốc độ đến yêu cầu, không có 409 giả tạo...).
Chỉ dùng thư viện chuẩn; biểu đồ cần matplotlib (thiếu thì bỏ qua biểu đồ).
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import statistics
import sys
from collections import defaultdict
from pathlib import Path

SLO_ERROR_RATE = 0.01         # lỗi dưới 1%
SLO_ACHIEVED = 0.95           # đạt ít nhất 95% tốc độ đến yêu cầu
LOADGEN_CPU_LIMIT = 0.80      # k6 dùng dưới 80% CPU được cấp
STEAL_LIMIT_PCT = 5.0
DROPPED_LIMIT = 0.005         # bỏ dưới 0,5% iteration (thường là lúc k6 đang khởi tạo thêm VU) thì không đáng kể
WARM_DRIFT_LIMIT = 0.25       # CPU app đầu pha đo cao hơn cuối pha đo quá 25%: JVM chưa ấm
QA_R1_LIMIT = 0.20            # W5 (B5): p95 của W2 trong lúc bão tăng không quá 20% so với trước bão
STORM_KINDS = ("stuffing", "spray", "rush")
STORM_OUTCOMES = ("ok", "rejected", "limited", "busy", "error")
QA_P4_LIMIT = 0.20            # W6 (B6): p95 của W2 trong đợt xuất tăng không quá 20%, mọi yêu cầu xuất đều có file
QA_ST1_LIMIT = 0.50           # WH (B7): dung lượng thêm vào cho mỗi phiên bản giảm ít nhất 50% so với cấu hình gốc
EXPORT_OUTCOMES = ("done", "failed", "rejected", "timeout")
EXPORT_KINDS = ("request", "poll", "download")
RESTARTS = ("kill", "rolling")   # sự cố của W7 làm một instance khởi động lại (worker-kill của W6k thì không)
VERSION_TABLES = ("diagram_versions", "diagram_contents")   # nơi lưu phiên bản (diagram_contents có từ B7)
HISTORY_OPS = ("create", "put", "snapshot", "restore")
HISTORY_SIZES = ("S", "M", "L")
QA_C1_CONFLICT = 0.001        # W4 (B8): 409 ≈ 0 (dưới 0,1% số lần ghi) khi mỗi người sửa một phần tử khác nhau
QA_C1_PROPAGATION_MS = 200.0  # W4: p95 độ trễ lan truyền tới người sửa khác

# Bảng màu phân loại theo thứ tự cố định (đã kiểm tra mù màu cho 3 màu đầu), mực chữ và nền biểu đồ
SERIES = ["#2a78d6", "#eb6834", "#1baf7a", "#eda100", "#e87ba4", "#008300", "#6250d6", "#e34948"]
OTHER = "#898781"
SURFACE = "#fcfcfb"
INK = "#0b0b0b"
INK_2 = "#52514e"
MUTED = "#898781"
GRID = "#e1e0d9"
AXIS = "#c3c2b7"


# ----------------------------------------------------------------------------- đọc dữ liệu

def read_csv(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with path.open(newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def num(value, default=0.0) -> float:
    try:
        return float(value)
    except (TypeError, ValueError):
        return default


class Run:
    def __init__(self, directory: Path):
        self.dir = directory
        self.meta = json.loads((directory / "meta.json").read_text(encoding="utf-8"))
        summary_path = directory / "k6-summary.json"
        self.summary = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.exists() else {}
        self.metrics = self.summary.get("metrics", {})
        self.config = self.summary.get("config", {})
        self.mode = self.meta["mode"]
        self.workload = self.meta["workload"]
        self.level = self.meta["level"]
        self.cfg = self.meta["config"]
        self.rep = str(self.meta["rep"])
        start_ms = self.value("scenario_start_ms", "value")
        self.start = start_ms / 1000.0 if start_ms else None
        self.warmup = self.meta.get("warmup_s", 0)
        self.measure = self.meta.get("measure_s", 0)
        # WH (B7) chạy tới khi xong việc, không theo MEASURE: pha đo kéo từ hết warm-up tới lúc lần lặp cuối xong
        end_ms = self.value("history_end_ms", "max")
        if self.workload == "wh" and end_ms and self.start is not None:
            self.measure = max(0.0, end_ms / 1000.0 - self.start - self.warmup)
        self.proc = self._read_proc()
        self.prom = self._read_prom()

    # -- k6
    def value(self, metric: str, key: str, default=None):
        return self.metrics.get(metric, {}).get("values", {}).get(key, default)

    def ops(self) -> list[str]:
        found = []
        for name in self.metrics:
            m = re.match(r"http_req_duration\{phase:measure,op:([^}]+)\}", name)
            if m:
                found.append(m.group(1))
        return found

    # -- số liệu phía server
    def _read_proc(self):
        rows = []
        for r in read_csv(self.dir / "procstat.csv"):
            rows.append((num(r["ts"]), r["metric"], r["key"], num(r["value"])))
        return rows

    def _read_prom(self):
        series = defaultdict(list)
        for r in read_csv(self.dir / "prom.csv"):
            series[(r["metric"], r["labels"])].append((num(r["ts"]), num(r["value"])))
        return series

    @property
    def window(self):
        if self.start is None:
            return None
        return self.start + self.warmup, self.start + self.warmup + self.measure

    def proc_mean(self, metric: str, key: str, window) -> float | None:
        values = [v for ts, m, k, v in self.proc if m == metric and k == key and window[0] < ts <= window[1] + 0.5]
        return statistics.fmean(values) if values else None

    def proc_max(self, metric: str, key: str, window) -> float | None:
        values = [v for ts, m, k, v in self.proc if m == metric and k == key and window[0] < ts <= window[1] + 0.5]
        return max(values) if values else None

    def gauge(self, metric: str, window, agg=statistics.fmean) -> float | None:
        """Gộp mọi mẫu của mọi chuỗi (với nhiều instance: giá trị của từng instance, ví dụ heap lớn nhất)."""
        values = [v for (m, _), points in self.prom.items() if m == metric
                  for ts, v in points if window[0] <= ts <= window[1]]
        return agg(values) if values else None

    def gauge_total(self, metric: str, window, agg=statistics.fmean) -> float | None:
        """Cộng các chuỗi của cùng một vòng cào (mọi instance, cùng ts) rồi gộp theo thời gian: tổng số kết nối
        CSDL, luồng Tomcat của cả hệ thống. Một instance thì như gauge()."""
        per_round: dict[float, float] = defaultdict(float)
        for (m, _), points in self.prom.items():
            if m == metric:
                for ts, v in points:
                    if window[0] <= ts <= window[1]:
                        per_round[ts] += v
        return agg(per_round.values()) if per_round else None

    def counter_delta(self, metric: str, window, label_filter=lambda labels: True) -> float | None:
        """Phần tăng của bộ đếm cộng dồn trong cửa sổ, cộng qua các chuỗi nhãn (và các instance). Giá trị giảm
        nghĩa là instance đã khởi động lại và đếm lại từ 0 (W7): phần tăng từ đó là chính giá trị mới."""
        total, found = 0.0, False
        for (m, labels), points in self.prom.items():
            if m != metric or not label_filter(labels):
                continue
            inside = [v for ts, v in points if window[0] <= ts <= window[1]]
            if len(inside) >= 2:
                total += sum(b - a if b >= a else b for a, b in zip(inside, inside[1:]))
                found = True
        return total if found else None

    def prom_span(self, window) -> float | None:
        stamps = sorted({ts for points in self.prom.values() for ts, _ in points if window[0] <= ts <= window[1]})
        return stamps[-1] - stamps[0] if len(stamps) >= 2 else None

    def server_latency(self, window):
        """Thời gian xử lý trung bình và p95 phía server (ms) từ histogram http.server.requests."""
        not_actuator = lambda labels: "uri=/actuator" not in labels   # noqa: E731
        count = self.counter_delta("http_server_requests_seconds_count", window, not_actuator)
        total = self.counter_delta("http_server_requests_seconds_sum", window, not_actuator)
        mean = 1000.0 * total / count if count else None
        buckets = defaultdict(float)
        for (m, labels), points in self.prom.items():
            if m != "http_server_requests_seconds_bucket" or not not_actuator(labels):
                continue
            le = re.search(r"le=([^;]+)", labels)
            inside = [v for ts, v in points if window[0] <= ts <= window[1]]
            if le and len(inside) >= 2:
                buckets[le.group(1)] += sum(b - a if b >= a else b for a, b in zip(inside, inside[1:]))
        return mean, histogram_quantile(buckets, 0.95)


def histogram_quantile(buckets: dict[str, float], q: float) -> float | None:
    """Phân vị từ bucket cộng dồn kiểu Prometheus (nội suy tuyến tính trong bucket), đơn vị ms."""
    if not buckets:
        return None
    bounds = sorted(((float("inf") if le == "+Inf" else float(le)), c) for le, c in buckets.items())
    total = bounds[-1][1]
    if total <= 0:
        return None
    rank = q * total
    prev_le, prev_c = 0.0, 0.0
    for le, c in bounds:
        if c >= rank:
            if le == float("inf"):
                return 1000.0 * prev_le
            if c == prev_c:
                return 1000.0 * le
            return 1000.0 * (prev_le + (le - prev_le) * (rank - prev_c) / (c - prev_c))
        prev_le, prev_c = le, c
    return None


# ----------------------------------------------------------------------------- tính số liệu một lần chạy

def pg_totals(run: Run) -> dict:
    db = (read_csv(run.dir / "pg_stat_database.csv") or [{}])[0]
    statements = read_csv(run.dir / "pg_stat_statements.csv")
    statio = read_csv(run.dir / "pg_statio_user_tables.csv")
    bgwriter = (read_csv(run.dir / "pg_stat_bgwriter.csv") or [{}])[0]
    return {
        "calls": sum(num(s["calls"]) for s in statements),
        "exec_ms": sum(num(s["total_exec_ms"]) for s in statements),
        "commits": num(db.get("xact_commit")),
        "blocks": num(db.get("blks_hit")) + num(db.get("blks_read")),
        "blocks_read": num(db.get("blks_read")),
        "toast": sum(num(r.get("toast_blks_hit")) + num(r.get("toast_blks_read")) for r in statio),
        "checkpoints": num(bgwriter.get("checkpoints_timed")) + num(bgwriter.get("checkpoints_req")),
        "statements": statements,
    }


def run_metrics(run: Run) -> dict:
    m: dict = {"run": run.meta["run"], "config": run.cfg, "workload": run.workload, "mode": run.mode,
               "level": run.level, "rep": run.rep, "status": run.meta["status"], "profiled": run.meta["profiled"],
               "k6_exit": run.meta["k6_exit"], "git_sha": run.meta.get("git_sha"),
               # B4: số instance sau Nginx (0: một app nghe thẳng), sự cố của W7 (kill, rolling)
               "instances": run.meta.get("instances") or 0, "incident": run.meta.get("incident"),
               "heap_mb_per_instance": run.meta.get("heap_mb_per_instance"),
               "pool_per_instance": run.meta.get("pool_per_instance"),
               # B6: số worker xuất sơ đồ và cách hạ ưu tiên của chúng. Phiên b6 chưa ghi worker_sched: khi đó worker
               # luôn chạy với nice WORKER_NICE, mặc định 10 (notebook không đổi)
               "workers": run.meta.get("workers") or 0,
               "worker_sched": run.meta.get("worker_sched", "nice 10" if run.meta.get("workers") else None),
               # B7: cấu hình riêng của CSDL (ALTER DATABASE, ví dụ nén LZ4) và CSDL mẫu đã chép
               "db_settings": run.meta.get("db_settings"), "template": run.meta.get("template")}
    d = "http_req_duration{phase:measure}"
    count = run.value("http_reqs{phase:measure}", "count", 0) or 0
    m.update(count=count, p50=run.value(d, "med"), p95=run.value(d, "p(95)"), p99=run.value(d, "p(99)"),
             avg=run.value(d, "avg"), err=run.value("http_req_failed{phase:measure}", "rate", 0.0))
    m["rps"] = count / run.measure if run.mode != "capacity" and run.measure else None
    m["measure_s"] = run.warmup + run.measure   # iteration bị bỏ được đếm trên cả lần chạy
    m["target"] = num(run.level) if run.mode == "fixed" else None
    for key, metric in (("r304", "resp_304"), ("r409", "resp_409"), ("r4xx", "resp_4xx_other"),
                        ("r5xx", "resp_5xx"), ("rnone", "resp_no_response"), ("conflicts", "write_conflicts"),
                        ("fallbacks", "op_fallbacks"), ("dropped", "dropped_iterations")):
        m[key] = run.value(metric, "count", 0) or 0
    m["vus_max"] = run.value("vus_max", "value")
    # Thao tác không có request nào trong pha đo (ví dụ đăng nhập của W1, chỉ xảy ra lúc warm-up) bị bỏ qua
    m["ops"] = {op: {"count": run.value(f"http_reqs{{phase:measure,op:{op}}}", "count", 0),
                     "p95": run.value(f"http_req_duration{{phase:measure,op:{op}}}", "p(95)"),
                     "p99": run.value(f"http_req_duration{{phase:measure,op:{op}}}", "p(99)"),
                     "err": run.value(f"http_req_failed{{phase:measure,op:{op}}}", "rate", 0.0)}
                for op in run.ops() if run.value(f"http_reqs{{phase:measure,op:{op}}}", "count", 0)}

    window = run.window
    if window and run.mode != "capacity":
        sut = [f"cpu{c}" for c in str(run.meta.get("sut_cpus", "")).split(",") if c != ""]
        # app: tổng các instance; lb: Nginx (B4)
        for group in ("app", "db", "cache", "loadgen", "lb"):
            m[f"cpu_{group}"] = run.proc_mean("cpu_cores", group, window)
        m["loadgen_max"] = run.proc_max("cpu_cores", "loadgen", window)
        m["steal"] = run.proc_mean("system_pct", "steal", window)
        busy = [run.proc_mean("cpu_busy_pct", c, window) for c in sut]
        busy = [b for b in busy if b is not None]
        m["sut_busy"] = statistics.fmean(busy) if busy else None
        m["srv_mean"], m["srv_p95"] = run.server_latency(window)
        # Tổng của mọi instance ở cùng một thời điểm
        m["hikari_active"] = run.gauge_total("hikaricp_connections_active", window)
        m["hikari_pending_max"] = run.gauge_total("hikaricp_connections_pending", window, max)
        m["tomcat_busy"] = run.gauge_total("tomcat_threads_busy_threads", window)
        m["tomcat_busy_max"] = run.gauge_total("tomcat_threads_busy_threads", window, max)
        gc = run.counter_delta("jvm_gc_pause_seconds_sum", window)
        span = run.prom_span(window)
        m["gc_ms_per_s"] = 1000.0 * gc / span if gc is not None and span else None
        heap = run.gauge("jvm_heap_used_bytes", window, max)
        m["heap_max_mb"] = heap / 2**20 if heap else None
        # Tỉ lệ trúng cache sơ đồ (B2): Caffeine (L1) và Redis (L2), None nếu cấu hình không có cache
        for level, metric in (("l1", "cache_gets_total"), ("l2", "diagramio_cache_l2_total")):
            hits = run.counter_delta(metric, window, lambda labels: "cache=diagrams" in labels and "result=hit" in labels)
            misses = run.counter_delta(metric, window, lambda labels: "cache=diagrams" in labels and "result=miss" in labels)
            m[f"hit_{level}"] = hits / (hits + misses) if hits is not None and misses is not None and hits + misses else None
        # Cache token chia sẻ (B3): trúng gồm cả cache âm; "bypass" (link đang được đổi) tính là trượt
        token = {r: run.counter_delta("diagramio_cache_share_tokens_total", window,
                                      lambda labels, r=r: f"result={r}" in labels)
                 for r in ("hit", "absent", "miss", "bypass")}
        if all(v is not None for v in token.values()) and sum(token.values()):
            m["hit_token"] = (token["hit"] + token["absent"]) / sum(token.values())
        # JVM chưa ấm hết sau warm-up (JIT còn biên dịch): ở cùng tốc độ đến, CPU app của phần ba đầu pha đo cao hơn
        # hẳn phần ba cuối (phiên b12: C1 ở 400 req/s dùng 0,93 rồi 0,56 nhân)
        third = (window[1] - window[0]) / 3
        first = run.proc_mean("cpu_cores", "app", (window[0], window[0] + third))
        last = run.proc_mean("cpu_cores", "app", (window[1] - third, window[1]))
        m["cpu_app_drift"] = first / last - 1 if first and last else None
    if run.start is not None:
        # Lệnh Redis (L2) lỗi trong cả lần chạy, kể cả warm-up (lỗi lúc warm-up vẫn có thể để lại hậu quả)
        whole = (run.start - 30, run.start + run.warmup + run.measure + 30)
        is_error = lambda labels: "cache=diagrams" in labels and "result=error" in labels   # noqa: E731
        m["l2_errors"] = run.counter_delta("diagramio_cache_l2_total", whole, is_error)
        m["l2_errors_measure"] = run.counter_delta("diagramio_cache_l2_total", window, is_error) if window else None

    pg = pg_totals(run)
    total_requests = run.value("http_reqs", "count", 0) or 0
    if total_requests:
        m["sql_per_req"] = pg["calls"] / total_requests
        m["commits_per_req"] = pg["commits"] / total_requests
        m["blocks_per_req"] = pg["blocks"] / total_requests
        m["toast_per_req"] = pg["toast"] / total_requests
        m["db_ms_per_req"] = pg["exec_ms"] / total_requests
    m["blocks_read"] = pg["blocks_read"]
    m["checkpoints"] = pg["checkpoints"]
    m["top_sql"] = pg["statements"][:8]
    m["total_requests"] = total_requests
    # resp_304 đếm cả warm-up, nên chia cho tổng request của cả lần chạy (cùng phạm vi)
    m["share_304"] = 100.0 * m["r304"] / total_requests if total_requests else None

    m["storm"] = storm_metrics(run)
    if m["storm"]:
        # Vài số chính của W5 thành cột của summary.csv
        st = m["storm"]
        m.update(w5_p95_before=st["windows"]["before"]["p95"], w5_p95_during=st["windows"]["during"]["p95"],
                 w5_p95_after=st["windows"]["after"]["p95"], w5_increase=st["increase"],
                 w5_rush_ok=st["rush_ok_share"], w5_checked_per_victim=st["checked_per_victim"],
                 w5_hash_rejected=st.get("hash_rejected"), w5_hash_active_max=st.get("hash_active_max"),
                 w5_slot_before=st.get("slot_median_before"), w5_slot_during=st.get("slot_median_during"),
                 w5_slot_increase=st.get("slot_increase"), w5_sut_busy_during=st.get("sut_busy_during"))
    m["exports"] = export_metrics(run)
    if m["exports"]:
        ex = m["exports"]
        m.update(w6_p95_before=ex["windows"]["before"]["p95"], w6_p95_during=ex["windows"]["during"]["p95"],
                 w6_p95_after=ex["windows"]["after"]["p95"], w6_increase=ex["increase"],
                 w6_slot_increase=ex.get("slot_increase"), w6_done=ex["outcomes"]["done"],
                 w6_requested=ex["config"]["count"], w6_duration_p50=ex["duration"]["p50"],
                 w6_duration_p95=ex["duration"]["p95"], w6_duration_max=ex["duration"]["max"],
                 w6_queued_max=ex["queued_s"]["max"], w6_render_p50=ex["render_s"]["p50"],
                 w6_retried_jobs=ex.get("retried_jobs"), w6_jobs_per_min=ex.get("jobs_per_min"),
                 w6_cpu_worker=ex.get("cpu_worker_during"), w6_tomcat_busy_max=ex.get("tomcat_busy_max_during"))

    m["storage"] = storage_metrics(run)
    if m["storage"]:
        st = m["storage"]
        m.update(st_versions=st["versions"], st_contents=st["contents"], st_growth_mb=st["growth"] / 2**20,
                 st_toast_mb=st["toast_growth"] / 2**20, st_bytes_per_version=st["bytes_per_version"])
    m["collab"] = collab_metrics(run)
    if m["collab"]:
        c = m["collab"]
        m.update(w4_mode=c["config"]["mode"], w4_edits_per_s=c["edits_per_s"], w4_failed=c["failed"],
                 w4_skipped=c["skipped"], w4_conflict_rate=c["conflict_rate"], w4_sent_per_edit=c["sent_per_edit"],
                 w4_received_per_edit=c["received_per_edit"], w4_edit_p95=c["edit_p95"], w4_prop_p50=c["prop_p50"],
                 w4_prop_p95=c["prop_p95"], w4_prop_p99=c["prop_p99"])
    m["history"] = history_metrics(run)
    if m["history"]:
        h = m["history"]
        m.update(wh_diagrams=h["diagrams"], wh_failed=h["failed_diagrams"], wh_versions=h["versions"],
                 wh_backups=h["backups"], wh_duration_s=h["duration_s"])

    if run.mode == "capacity":
        m["steps"] = capacity_steps(run)
        slo = num(run.config.get("sloP95Ms"), 100.0)
        m["slo_p95"] = slo
        m["capacity"] = capacity_of(m["steps"], slo)
    return m


def table_sizes(path: Path) -> dict[str, dict]:
    return {r["relname"]: {k: num(r[k]) for k in ("total_bytes", "heap_bytes", "toast_bytes")} for r in read_csv(path)}


def storage_metrics(run: Run) -> dict | None:
    """B7: phần tăng dung lượng của bảng phiên bản và bảng nội dung trong lần chạy, từ kích thước ngay trước k6 tới
    sau khi app dừng (gồm TOAST và index), và số dòng thêm vào (pg_stat_user_tables, đặt về 0 ngay trước k6). None với
    lần chạy chưa ghi kích thước trước (trước B7) hay không lưu phiên bản nào."""
    before = table_sizes(run.dir / "pg_table_sizes_before.csv")
    after = table_sizes(run.dir / "pg_table_sizes.csv")
    inserted = {r["relname"]: num(r["n_tup_ins"]) for r in read_csv(run.dir / "pg_stat_user_tables.csv")}
    versions = inserted.get("diagram_versions", 0)
    if not before or not after or not versions:
        return None
    tables = {t: {k: after[t][k] - before.get(t, {}).get(k, 0) for k in after[t]} for t in VERSION_TABLES if t in after}
    growth = sum(t["total_bytes"] for t in tables.values())
    return {"versions": versions,
            # Dòng thật sự thêm vào: INSERT ... ON CONFLICT DO NOTHING bỏ qua nội dung đã có không được đếm
            "contents": inserted.get("diagram_contents", 0) if "diagram_contents" in after else None,
            "tables": tables, "growth": growth, "toast_growth": sum(t["toast_bytes"] for t in tables.values()),
            "bytes_per_version": growth / versions,
            "size_before": sum(before.get(t, {}).get("total_bytes", 0) for t in VERSION_TABLES),
            "size_after": sum(after[t]["total_bytes"] for t in tables)}


def history_metrics(run: Run) -> dict | None:
    """WH (B7): công việc đã làm (sơ đồ xong, hỏng, phiên bản lưu, sao lưu khi khôi phục, byte data gửi lên) và độ
    trễ theo thao tác và cỡ sơ đồ trong pha đo."""
    cfg = run.config.get("history")
    if not cfg:
        return None
    h = {"config": cfg, "duration_s": run.warmup + run.measure}
    for key in ("diagrams", "failed_diagrams", "versions", "backups", "put_bytes"):
        h[key] = run.value(f"history_{key}", "count", 0) or 0
    h["ops"] = {}
    for op in HISTORY_OPS:
        for size in HISTORY_SIZES:
            name = f"http_req_duration{{phase:measure,op:{op},size:{size}}}"
            if run.value(name, "count"):
                h["ops"][(op, size)] = {"count": run.value(name, "count"), "p50": run.value(name, "med"),
                                        "p95": run.value(name, "p(95)")}
    return h


def collab_metrics(run: Run) -> dict | None:
    """W4 (B8): lần sửa (xong, hỏng, bỏ lượt), tỉ lệ 409 trên số lần ghi, byte mỗi lần sửa, thời gian tới khi server
    xác nhận, độ trễ lan truyền tới người sửa khác, và các kiểm tra toàn vẹn (version tăng đúng bằng số lần sửa xong,
    dòng sự kiện không hụt, không sai thứ tự)."""
    cfg = run.config.get("collab")
    if not cfg:
        return None
    count = lambda name: run.value(name, "count", 0) or 0   # noqa: E731
    c = {"config": cfg, "editors": int(num(run.config.get("vus")))}
    for outcome in ("ok", "failed", "skipped"):
        c[outcome] = count(f"collab_edits{{phase:measure,outcome:{outcome}}}")
    c["edits_per_s"] = c["ok"] / run.measure if run.measure else None
    c["conflict_rate"] = run.value("collab_conflict{phase:measure}", "rate")
    for key, metric in (("sent_per_edit", "collab_sent_bytes"), ("received_per_edit", "collab_received_bytes")):
        c[key] = count(f"{metric}{{phase:measure}}") / c["ok"] if c["ok"] else None
    d, p = "collab_edit_duration{phase:measure}", "collab_propagation{phase:measure}"
    c.update(edit_p50=run.value(d, "med"), edit_p95=run.value(d, "p(95)"), prop_p50=run.value(p, "med"),
             prop_p95=run.value(p, "p(95)"), prop_p99=run.value(p, "p(99)"), prop_samples=run.value(p, "count", 0))
    c.update(gaps=count("collab_gaps"), reordered=count("collab_reordered"), ws_errors=count("collab_ws_errors"),
             ok_total=count("collab_edits{outcome:ok}"), version_advance=run.value("collab_version_advance", "value"))
    c["qa_c1"] = (None if c["conflict_rate"] is None or c["prop_p95"] is None
                  else c["conflict_rate"] < QA_C1_CONFLICT and c["prop_p95"] <= QA_C1_PROPAGATION_MS)
    # Sự kiện ở server, cả lần chạy, mọi instance: held = tới sớm phải chờ version trước (EventSequencer, v2.8.1),
    # missed = version được bỏ qua sau reorder-wait, late = tới muộn hoặc trùng nên bị bỏ, dropped = hàng đợi đầy,
    # remote_failed = publish lên Redis lỗi. None khi bản đang đo chưa có bộ đếm đó (held/late/missed trước v2.8.1).
    for result in ("held", "missed", "late", "dropped", "remote_failed"):
        c[f"events_{result}"] = None
    if run.start is not None:
        whole = (run.start - 30, run.start + run.warmup + run.measure + 30)
        for result in ("held", "missed", "late", "dropped", "remote_failed"):
            c[f"events_{result}"] = run.counter_delta("diagramio_collab_events_total", whole,
                                                      lambda labels, r=result: f"result={r};" in labels + ";")
    return c


def event_windows(run: Run, at: float, duration: float, slot: int) -> dict:
    """W5, W6: request của W2 trước, trong, sau sự kiện (từ giây at tới at + duration của pha đo), p95 theo từng ô slot
    giây, CPU app và CPU bận của hệ thống được đo trước và trong sự kiện."""
    ev: dict = {"windows": {}}
    for w in ("before", "during", "after"):
        d = f"http_req_duration{{phase:measure,window:{w}}}"
        ev["windows"][w] = {"p50": run.value(d, "med"), "p95": run.value(d, "p(95)"), "p99": run.value(d, "p(99)"),
                            "count": run.value(f"http_reqs{{phase:measure,window:{w}}}", "count", 0) or 0,
                            "err": run.value(f"http_req_failed{{phase:measure,window:{w}}}", "rate", 0.0) or 0.0}
    before, during = ev["windows"]["before"]["p95"], ev["windows"]["during"]["p95"]
    ev["increase"] = during / before - 1 if before and during is not None else None
    ev["dropped_main"] = run.value("dropped_iterations{scenario:main}", "count", 0) or 0
    n = -(-run.measure // slot) if run.measure else 0
    ev["slot_s"] = slot
    ev["slots"] = [run.value(f"http_req_duration{{phase:measure,slot:t{k:02d}}}", "p(95)") for k in range(n)]
    # Trung vị p95 của các ô 10 giây trong mỗi cửa sổ: một đỉnh ngắn không liên quan tới sự kiện (phiên b5: một ô 272 ms
    # trước bão ở C5 r1, cùng lúc CPU app và PostgreSQL vọt lên khi chưa có lần đăng nhập nào) không đổi được kết luận
    windows = {"before": (0, at), "during": (at, at + duration), "after": (at + duration, run.measure)}
    for name, (lo, hi) in windows.items():
        inside = [v for k, v in enumerate(ev["slots"]) if v is not None and lo <= k * slot < hi]
        ev[f"slot_median_{name}"] = statistics.median(inside) if inside else None
    b, d = ev["slot_median_before"], ev["slot_median_during"]
    ev["slot_increase"] = d / b - 1 if b and d is not None else None
    window = run.window
    if window:
        spans = {"before": (window[0], window[0] + at), "during": (window[0] + at, window[0] + at + duration)}
        sut = [c for c in str(run.meta.get("sut_cpus", "")).split(",") if c != ""]
        for name, span in spans.items():
            ev[f"cpu_app_{name}"] = run.proc_mean("cpu_cores", "app", span)
            busy = [v for v in (run.proc_mean("cpu_busy_pct", f"cpu{c}", span) for c in sut) if v is not None]
            ev[f"sut_busy_{name}"] = statistics.fmean(busy) if busy else None
    return ev


def storm_metrics(run: Run) -> dict | None:
    """W5 (B5): W2 trước, trong, sau cơn bão đăng nhập; kết quả từng loại đăng nhập của cơn bão; phía server trong
    lúc bão (CPU app, số phép băm chạy cùng lúc, số lần bulkhead và giới hạn tần suất từ chối)."""
    cfg = run.config.get("storm")
    if not cfg:
        return None
    st = event_windows(run, cfg["at"], cfg["duration"], cfg.get("slot") or 10)
    st.update(config=cfg, kinds={})
    for kind in STORM_KINDS:
        k = {o: run.value(f"storm_responses{{kind:{kind},outcome:{o}}}", "count", 0) or 0 for o in STORM_OUTCOMES}
        k["total"] = sum(k[o] for o in STORM_OUTCOMES)
        k["p95"] = run.value(f"http_req_duration{{phase:storm,kind:{kind}}}", "p(95)")
        st["kinds"][kind] = k
    rush = st["kinds"]["rush"]
    st["rush_ok_share"] = rush["ok"] / rush["total"] if rush["total"] else None
    st["rush_ok_p95"] = run.value("http_req_duration{phase:storm,kind:rush,status:200}", "p(95)")
    # Số lần mật khẩu sai thật sự được kiểm tra (401) trên mỗi tài khoản bị dò: QA-R1 muốn chặn sau 5 lần
    st["checked_per_victim"] = st["kinds"]["spray"]["rejected"] / cfg["victims"] if cfg.get("victims") else None
    st["dropped"] = run.value("dropped_iterations{scenario:storm}", "count", 0) or 0
    window = run.window
    if window:
        at, end = window[0] + cfg["at"], window[0] + cfg["at"] + cfg["duration"]
        storm_window = (at, end)
        st["hash_active_mean"] = run.gauge_total("diagramio_password_hashing_active", storm_window)
        st["hash_active_max"] = run.gauge_total("diagramio_password_hashing_active", storm_window, max)
        # Lần đăng nhập cuối của cơn bão có thể kết thúc tới 30 giây sau (hết giờ của k6)
        tail = (at - 5, end + 35)
        st["hash_rejected"] = run.counter_delta("diagramio_password_hashing_rejected_total", tail)
        for limit in ("ip-credentials", "login-email"):
            st[f"limited_{limit}"] = run.counter_delta(
                "diagramio_rate_limit_total", tail,
                lambda labels, limit=limit: f"limit={limit}" in labels and "result=rejected" in labels)
    return st


def quantiles(values) -> dict:
    """p50, p95 (hạng gần nhất) và lớn nhất của một danh sách nhỏ, như vài chục job của một đợt xuất."""
    values = sorted(v for v in values if v is not None)
    if not values:
        return {"p50": None, "p95": None, "max": None}
    return {"p50": statistics.median(values), "p95": values[max(0, -(-95 * len(values) // 100) - 1)],
            "max": values[-1]}


def export_metrics(run: Run) -> dict | None:
    """W6 (B6): W2 trước, trong, sau đợt xuất; kết quả và thời gian của từng yêu cầu xuất phía k6; thời gian chờ trong
    hàng đợi, thời gian vẽ và số lần thử của từng job theo đồng hồ của CSDL (export_jobs.csv, chỉ bản bất đồng bộ);
    CPU của worker, luồng Tomcat bận và kết nối CSDL phải chờ trong đợt xuất."""
    cfg = run.config.get("exports")
    if not cfg:
        return None
    ex = event_windows(run, cfg["at"], cfg["duration"], cfg.get("slot") or 10)
    ex["config"] = cfg
    ex["outcomes"] = {o: run.value(f"export_jobs{{outcome:{o}}}", "count", 0) or 0 for o in EXPORT_OUTCOMES}
    ex["duration"] = {"p50": run.value("export_duration", "med"), "p95": run.value("export_duration", "p(95)"),
                      "max": run.value("export_duration", "max")}
    ex["kinds"] = {kind: {"count": run.value(f"http_reqs{{phase:export,kind:{kind}}}", "count", 0) or 0,
                          "p95": run.value(f"http_req_duration{{phase:export,kind:{kind}}}", "p(95)")}
                   for kind in EXPORT_KINDS}
    sent = ex["kinds"]["request"]["count"]
    ex["polls_per_export"] = ex["kinds"]["poll"]["count"] / sent if sent and cfg["mode"] == "async" else None
    ex["dropped"] = run.value("dropped_iterations{scenario:exports}", "count", 0) or 0
    # QA-P4: so với số yêu cầu dự định, nên yêu cầu k6 không gửi được (thiếu VU) cũng tính là không xong
    ex["qa_p4"] = None if ex["increase"] is None else (ex["increase"] <= QA_P4_LIMIT
                                                       and ex["outcomes"]["done"] >= cfg["count"])
    jobs = read_csv(run.dir / "export_jobs.csv")
    done = [j for j in jobs if j["status"] == "done"]
    ex["jobs"] = len(jobs)
    ex["jobs_done"] = len(done)
    ex["jobs_failed"] = sum(1 for j in jobs if j["status"] == "failed")
    ex["jobs_pending"] = len(jobs) - len(done) - ex["jobs_failed"]
    # Lần lấy việc cuối ghi đè started_at: job bị lấy lại sau khi worker chết có thời gian chờ gồm cả hạn giữ việc
    ex["queued_s"] = quantiles([num(j["queued_s"], None) for j in jobs])
    ex["render_s"] = quantiles([num(j["render_s"], None) for j in done])
    ex["total_s"] = quantiles([num(j["total_s"], None) for j in done])
    ex["retried_jobs"] = sum(1 for j in jobs if num(j["attempts"]) > 1) if jobs else None
    ex["retried_done"] = sum(1 for j in done if num(j["attempts"]) > 1) if jobs else None
    starts = [num(j["created_s"]) + num(j["queued_s"]) for j in done if j["queued_s"]]
    ends = [num(j["created_s"]) + num(j["total_s"]) for j in done if j["total_s"]]
    span = max(ends) - min(starts) if starts and ends else 0
    # Số job xong mỗi phút từ lúc worker bắt đầu job đầu tới lúc xong job cuối. Không vượt được tốc độ đến của đợt xuất
    # (count/spread): worker vẽ nhanh hơn tốc độ đến thì con số này chỉ là tốc độ đến
    ex["jobs_per_min"] = 60.0 * len(done) / span if span > 0 else None
    ex["arrival_per_min"] = 60.0 * cfg["count"] / cfg["spread"] if cfg.get("spread") else None
    ex["source_mb"] = statistics.median(num(j["source_bytes"]) for j in jobs) / 2**20 if jobs else None
    ex["result_kb"] = statistics.median(num(j["result_bytes"]) for j in done) / 1024 if done else None
    window = run.window
    if window:
        before = (window[0], window[0] + cfg["at"])
        during = (window[0] + cfg["at"], window[0] + cfg["at"] + cfg["duration"])
        ex["cpu_worker_during"] = run.proc_mean("cpu_cores", "worker", during)
        ex["cpu_worker_max"] = run.proc_max("cpu_cores", "worker", during)
        for name, span_ in (("before", before), ("during", during)):
            ex[f"tomcat_busy_max_{name}"] = run.gauge_total("tomcat_threads_busy_threads", span_, max)
        ex["hikari_pending_max_during"] = run.gauge_total("hikaricp_connections_pending", during, max)
        kills = [num(r["ts"]) - window[0] for r in read_csv(run.dir / "incidents.csv") if r["event"] == "kill-worker"]
        ex["worker_killed_at"] = kills[0] if kills else None
    return ex


def capacity_steps(run: Run) -> list[dict]:
    steps = []
    step = run.config.get("step", 30)
    settle = run.config.get("settle", 5)
    seconds = step - 1 - settle
    for s in run.summary.get("steps", []):
        tags = f"stage:{s['stage']},phase:measure"
        count = run.value(f"http_reqs{{{tags}}}", "count", 0) or 0
        if count == 0:
            continue
        row = {"stage": s["stage"], "target": s["rate"], "count": count, "achieved": count / seconds,
               "p95": run.value(f"http_req_duration{{{tags}}}", "p(95)"),
               "p99": run.value(f"http_req_duration{{{tags}}}", "p(99)"),
               "err": run.value(f"http_req_failed{{{tags}}}", "rate", 0.0)}
        if run.start is not None:
            window = (run.start + s["start"] + 1 + settle, run.start + s["end"])
            row["cpu_app"] = run.proc_mean("cpu_cores", "app", window)
            row["cpu_db"] = run.proc_mean("cpu_cores", "db", window)
            row["loadgen_max"] = run.proc_max("cpu_cores", "loadgen", window)
        steps.append(row)
    return steps


def step_passes(step: dict, slo: float) -> bool:
    return (step["p95"] is not None and step["p95"] <= slo and step["err"] < SLO_ERROR_RATE
            and step["achieved"] >= SLO_ACHIEVED * step["target"])


def level_passes(ms: list[dict], slo: float = 100.0) -> bool:
    """Các lần lặp của một mức tải cố định: trung vị p95 giữ SLO và đạt tốc độ đến yêu cầu."""
    p95 = spread([m.get("p95") for m in ms])
    rps = spread([m.get("rps") for m in ms])
    target = ms[0].get("target") if ms else None
    return (p95 is not None and p95[0] <= slo
            and (target is None or (rps is not None and rps[0] >= SLO_ACHIEVED * target)))


def capacity_of(steps: list[dict], slo: float) -> float | None:
    """Tốc độ của bậc cuối cùng còn đạt SLO, tính liên tục từ bậc đầu (bậc lỗi đầu tiên chặn các bậc sau)."""
    best = None
    for step in steps:
        if not step_passes(step, slo):
            break
        best = step["target"]
    return best


# ----------------------------------------------------------------------------- kiểm tra hợp lệ

def validity(m: dict) -> list[str]:
    issues = []
    if m["status"] != "ok":
        issues.append("không chạy xong (app hoặc bộ đo lỗi, xem app.log và k6.log)" if m["k6_exit"] == -1
                      else f"k6 thoát với mã {m['k6_exit']}")
    loadgen = m.get("loadgen_max")
    if loadgen is None and m.get("steps"):
        maxima = [s.get("loadgen_max") for s in m["steps"] if s.get("loadgen_max") is not None]
        loadgen = max(maxima) if maxima else None
    if loadgen is not None and loadgen > LOADGEN_CPU_LIMIT:
        issues.append(f"k6 dùng tới {loadgen:.2f} CPU (> {LOADGEN_CPU_LIMIT}): máy tạo tải có thể là nút thắt")
    if m.get("steal") is not None and m["steal"] > STEAL_LIMIT_PCT:
        issues.append(f"steal {m['steal']:.1f}% (máy ảo bị chiếm CPU)")
    # W7 (sự cố), W5 (bão đăng nhập) và W6 (đợt xuất): quá tải, lỗi, iteration bị bỏ trong lúc có sự cố là kết quả của
    # phép đo (mục riêng của báo cáo), không phải lỗi bộ đo
    restarted = m.get("incident") in RESTARTS
    # W4 (put): 409 là kết quả của phép đo (mục riêng), không phải lỗi; lỗi thật của W4 kiểm tra riêng ở dưới
    disturbed = (bool(m.get("incident")) or bool(m.get("storm")) or bool(m.get("exports"))
                 or bool(m.get("collab")))
    overloaded = (m["mode"] == "fixed" and not disturbed and m.get("rps") and m["target"]
                  and m["rps"] < SLO_ACHIEVED * m["target"])
    if overloaded:
        # Mức tải cao hơn sức chứa: hệ thống không phục vụ kịp nên k6 phải bỏ iteration. Đây là kết quả
        # (điểm bão hòa) chứ không phải lỗi bộ đo, nhưng độ trễ của lần chạy này không so được với lần khác.
        issues.append(f"vượt sức chứa: chỉ đạt {m['rps']:.0f}/{m['target']:.0f} req/s")
    elif (m["mode"] == "fixed" and not disturbed and m["target"]
          and m["dropped"] > DROPPED_LIMIT * m["target"] * (m["measure_s"] or 1)):
        issues.append(f"{m['dropped']:.0f} iteration bị bỏ (thiếu VU sẵn sàng)")
    # W7: instance bật lại giữa pha đo ấm lại từ đầu, CPU đầu và cuối pha đo không so được. W5, W6 thì so được: phần ba
    # đầu là trước sự kiện, phần ba cuối là sau sự kiện (W6k chỉ giết worker, app không khởi động lại)
    if (m["mode"] == "fixed" and not restarted and m.get("cpu_app_drift") is not None
            and m["cpu_app_drift"] > WARM_DRIFT_LIMIT):
        issues.append(f"CPU app ở phần ba đầu pha đo cao hơn phần ba cuối {100 * m['cpu_app_drift']:.0f}%: "
                      "JVM chưa ấm hết sau warm-up (tăng WARMUP)")
    if m.get("l2_errors"):
        issues.append(f"{m['l2_errors']:.0f} lệnh Redis (L2) lỗi trong lần chạy, "
                      f"{m.get('l2_errors_measure') or 0:.0f} trong pha đo")
    if m["workload"] in ("w2", "w3", "w6", "w6k") and m["conflicts"]:
        # Mỗi VU chỉ sửa sơ đồ của mình và tự đếm version, nên 409 nghĩa là server coi version đúng là cũ: VU nhớ
        # sai (lỗi bộ đo) hoặc server so với một bản cũ trong cache (lỗi của hệ thống, như phiên b12 ở C3)
        issues.append(f"{m['conflicts']:.0f} lần 409 ngoài dự kiến (VU nhớ sai version, hoặc server so với bản cũ "
                      "trong cache)")
    if m["fallbacks"]:
        issues.append(f"{m['fallbacks']:.0f} thao tác phải đổi sang đọc vì phân vùng của VU không có dữ liệu phù hợp (giảm MAX_VUS hoặc tăng SCALE)")
    if m.get("checkpoints"):
        issues.append(f"{m['checkpoints']:.0f} checkpoint giữa lần đo")
    if m["mode"] != "capacity" and not disturbed and m["err"] and m["err"] >= SLO_ERROR_RATE:
        issues.append(f"lỗi {100 * m['err']:.2f}%")
    storm = m.get("storm")
    if storm and storm["windows"]["before"]["err"] >= SLO_ERROR_RATE:
        issues.append(f"lỗi {100 * storm['windows']['before']['err']:.2f}% ngay trước bão (hệ thống chưa ổn định)")
    exports = m.get("exports")
    if exports and exports["windows"]["before"]["err"] >= SLO_ERROR_RATE:
        issues.append(f"lỗi {100 * exports['windows']['before']['err']:.2f}% ngay trước đợt xuất "
                      "(hệ thống chưa ổn định)")
    # So số yêu cầu đã gửi với số dự định, không dùng dropped_iterations: k6 có thể bắt đầu thêm một lần lặp ở cuối
    # đợt (không gửi gì), lần đó bị bỏ khi mọi VU đang bận mà không thiếu yêu cầu nào (phiên b6, bản đồng bộ)
    missing = exports["config"]["count"] - exports["kinds"]["request"]["count"] if exports else 0
    if missing > 0:
        issues.append(f"{missing:.0f} yêu cầu xuất không gửi được (thiếu VU)")
    collab = m.get("collab")
    if collab:
        if collab["failed"]:
            issues.append(f"{collab['failed']:.0f} lần sửa hỏng trong pha đo (lỗi ngoài 409, hoặc PUT hết "
                          f"{collab['config']['maxRetries']} lần thử lại; xem k6.log)")
        if collab["skipped"]:
            issues.append(f"{collab['skipped']:.0f} lượt sửa bị bỏ vì lần sửa trước của cùng người chưa xong")
        if collab["ws_errors"]:
            issues.append(f"{collab['ws_errors']:.0f} lỗi WebSocket (ERROR, phiên bị đóng, không đăng ký được)")
        if collab["gaps"] or collab["reordered"]:
            issues.append(f"dòng sự kiện hụt {collab['gaps']:.0f} version, sai thứ tự {collab['reordered']:.0f} lần")
        # Ở server: version bị bỏ qua sau reorder-wait (sự kiện mất hoặc tới quá muộn), sự kiện bỏ vì hàng đợi đầy,
        # publish lên Redis lỗi. Client bắt kịp qua ops?since nên dữ liệu không sai, nhưng phiên phải tải thêm
        for key, text in (("events_missed", "version server bỏ qua sau khi chờ"),
                          ("events_dropped", "sự kiện bỏ vì hàng đợi đầy"),
                          ("events_remote_failed", "lần publish sự kiện lên Redis lỗi")):
            if collab.get(key):
                issues.append(f"{collab[key]:.0f} {text}")
        if collab["version_advance"] is None:
            issues.append("không đọc được version cuối của sơ đồ (teardown)")
        elif collab["version_advance"] != collab["ok_total"]:
            # Mỗi lần sửa xong tăng đúng một version: lệch nghĩa là mất hoặc ghi trùng (hay một request bị k6 bỏ
            # chờ mà server vẫn ghi)
            issues.append(f"version tăng {collab['version_advance']:.0f} nhưng có {collab['ok_total']:.0f} lần sửa "
                          "xong")
    # WH: dung lượng chỉ so được khi mọi cấu hình làm đúng cùng một việc (mọi sơ đồ đi hết lịch sử)
    history = m.get("history")
    if history:
        if history["failed_diagrams"]:
            issues.append(f"{history['failed_diagrams']:.0f} sơ đồ dừng giữa chừng vì request lỗi (xem k6.log)")
        elif history["diagrams"] < history["config"]["diagrams"]:
            issues.append(f"chỉ xong {history['diagrams']:.0f}/{history['config']['diagrams']} sơ đồ "
                          "(hết HISTORY_MAX_DURATION?)")
        if not history["ops"]:
            # Dung lượng vẫn đúng (tính cả lần chạy), chỉ thiếu độ trễ
            issues.append("xong trước khi hết warm-up, không có độ trễ (tăng HISTORY_DIAGRAMS hoặc giảm WARMUP)")
    return issues


# ----------------------------------------------------------------------------- gộp các lần lặp

def spread(values) -> tuple[float, float, float] | None:
    values = [v for v in values if v is not None]
    if not values:
        return None
    return statistics.median(values), min(values), max(values)


def fmt(stat, digits=1, unit="") -> str:
    if stat is None:
        return "–"
    if isinstance(stat, tuple):
        med, lo, hi = stat
        if lo == hi:
            return f"{med:.{digits}f}{unit}"
        return f"{med:.{digits}f}{unit} ({lo:.{digits}f}–{hi:.{digits}f})"
    return f"{stat:.{digits}f}{unit}"


def hit_ratio(ms: list[dict]) -> str:
    """Tỉ lệ trúng cache L1, L2 và cache token (nếu có), trung vị qua các lần lặp; "–" khi không có cache."""
    parts = []
    for level, name in (("l1", "L1"), ("l2", "L2"), ("token", "token")):
        s = spread([m.get(f"hit_{level}") for m in ms])
        if s:
            parts.append(f"{name} {100 * s[0]:.0f}%")
    return ", ".join(parts) or "–"


def level_key(level: str):
    try:
        return (0, float(level))
    except ValueError:
        return (1, level)


def workload_name(workload: str) -> str:
    """Tên kịch bản như trong tài liệu: W2, W7, W7r."""
    return workload[:2].upper() + workload[2:]


# ----------------------------------------------------------------------------- biểu đồ

def charts_available():
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
        plt.rcParams.update({
            "figure.facecolor": SURFACE, "axes.facecolor": SURFACE, "savefig.facecolor": SURFACE,
            "axes.edgecolor": AXIS, "axes.labelcolor": INK_2, "axes.titlecolor": INK, "text.color": INK,
            "xtick.color": MUTED, "ytick.color": MUTED, "axes.grid": True, "grid.color": GRID,
            "grid.linewidth": 0.8, "grid.linestyle": "-", "axes.spines.top": False, "axes.spines.right": False,
            "axes.titlesize": 12, "axes.titleweight": "bold", "font.size": 10, "legend.frameon": False,
            "axes.axisbelow": True,
            "lines.linewidth": 2, "lines.solid_capstyle": "round", "lines.solid_joinstyle": "round",
        })
        return plt
    except Exception:   # noqa: BLE001 - thiếu matplotlib thì chỉ bỏ biểu đồ
        return None


def color_of(configs: list[str], cfg: str) -> str:
    return SERIES[configs.index(cfg) % len(SERIES)]


def chart_capacity(plt, out: Path, workload: str, runs: list[dict], configs: list[str], slo: float) -> str:
    fig, ax = plt.subplots(figsize=(7.5, 4.2))
    top = slo * 2
    for cfg in configs:
        stages = defaultdict(lambda: {"achieved": [], "p95": []})
        for m in runs:
            if m["config"] == cfg:
                for s in m["steps"]:
                    stages[s["target"]]["achieved"].append(s["achieved"])
                    stages[s["target"]]["p95"].append(s["p95"])
        if not stages:
            continue
        xs = [statistics.median(stages[t]["achieved"]) for t in sorted(stages)]
        ys = [statistics.median([p for p in stages[t]["p95"] if p is not None] or [0]) for t in sorted(stages)]
        top = max(top, min(max(ys), slo * 10))
        ax.plot(xs, ys, color=color_of(configs, cfg), marker="o", markersize=6, markeredgecolor=SURFACE,
                markeredgewidth=2, label=cfg)
    ax.axhline(slo, color=INK_2, linewidth=1)
    ax.annotate(f"SLO p95 {slo:.0f} ms", xy=(0.01, slo), xycoords=("axes fraction", "data"),
                xytext=(0, 4), textcoords="offset points", color=INK_2, fontsize=9)
    ax.set_ylim(0, top * 1.05)
    ax.set_xlim(left=0)
    ax.set_xlabel("Throughput đạt được (request/giây)")
    ax.set_ylabel("p95 (ms)")
    ax.set_title(f"{workload_name(workload)}: độ trễ p95 theo tải (trung vị các lần lặp)", loc="left")
    if len(configs) > 1:
        ax.legend(loc="upper left")
    name = f"capacity_{workload}.png"
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


def chart_fixed(plt, out: Path, workload: str, groups: dict, configs: list[str], slo: float) -> str:
    fig, ax = plt.subplots(figsize=(7.5, 4.2))
    for cfg in configs:
        points = sorted(((num(level), spread([m["p95"] for m in ms])) for (c, level), ms in groups.items()
                         if c == cfg), key=lambda p: p[0])
        points = [(x, s) for x, s in points if s]
        if not points:
            continue
        xs = [x for x, _ in points]
        med = [s[0] for _, s in points]
        err = [[s[0] - s[1] for _, s in points], [s[2] - s[0] for _, s in points]]
        ax.errorbar(xs, med, yerr=err, color=color_of(configs, cfg), marker="o", markersize=6,
                    markeredgecolor=SURFACE, markeredgewidth=2, capsize=3, elinewidth=1, label=cfg)
    ax.axhline(slo, color=INK_2, linewidth=1)
    ax.annotate(f"SLO p95 {slo:.0f} ms", xy=(0.01, slo), xycoords=("axes fraction", "data"),
                xytext=(0, 4), textcoords="offset points", color=INK_2, fontsize=9)
    ax.set_ylim(bottom=0)
    ax.set_xlabel("Tốc độ đến (request/giây)")
    ax.set_ylabel("p95 (ms), vạch: min–max các lần lặp")
    ax.set_title(f"{workload_name(workload)}: p95 ở tải cố định", loc="left")
    if len(configs) > 1:
        ax.legend(loc="upper left")
    name = f"fixed_{workload}.png"
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


def chart_ops(plt, out: Path, workload: str, level: str, per_config: dict, configs: list[str]) -> str:
    # Màu theo vị trí trong mọi cấu hình của phiên (cùng màu ở mọi biểu đồ), chỉ vẽ cấu hình có số liệu
    shown = [c for c in configs if per_config.get(c)]
    ops = sorted({op for d in per_config.values() for op in d},
                 key=lambda op: -(per_config.get(shown[0], {}).get(op) or 0))
    fig, ax = plt.subplots(figsize=(7.5, 0.42 * len(ops) * max(1, len(shown)) + 1.2))
    height = 0.8 / max(1, len(shown))
    for k, cfg in enumerate(shown):
        values = [per_config.get(cfg, {}).get(op) or 0 for op in ops]
        ys = [i + k * height for i in range(len(ops))]
        ax.barh(ys, values, height=height, color=color_of(configs, cfg), edgecolor=SURFACE, linewidth=2,
                label=cfg)
    ax.set_yticks([i + height * (len(shown) - 1) / 2 for i in range(len(ops))])
    ax.set_yticklabels(ops)
    ax.invert_yaxis()
    ax.grid(axis="y", visible=False)
    ax.set_xlabel("p95 (ms)")
    ax.set_title(f"{workload_name(workload)} ở {level} req/s: p95 theo thao tác", loc="left")
    if len(shown) > 1:
        ax.legend(loc="lower right")
    name = f"ops_{workload}_{level}.png"
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


def chart_cpu(plt, out: Path, workload: str, groups: dict, configs: list[str]) -> str:
    labels, parts = [], {"app": [], "db": [], "cache": [], "lb": [], "loadgen": []}
    for (cfg, level) in sorted(groups, key=lambda k: (configs.index(k[0]), level_key(k[1]))):
        ms = groups[(cfg, level)]
        labels.append(f"{cfg}\n{level}" if len(configs) > 1 else str(level))
        for g in parts:
            s = spread([m.get(f"cpu_{g}") for m in ms])
            parts[g].append(s[0] if s else 0)
    if not any(parts["lb"]):
        del parts["lb"]   # phiên không có Nginx: giữ màu và chú thích như các phiên trước
    fig, ax = plt.subplots(figsize=(max(7.5, 0.9 * len(labels) + 1.5), 4.2))
    bottom = [0.0] * len(labels)
    names = {"app": "app (JVM, mọi instance)", "db": "PostgreSQL", "cache": "Redis", "lb": "Nginx", "loadgen": "k6"}
    for k, g in enumerate(parts):
        ax.bar(range(len(labels)), parts[g], bottom=bottom, color=SERIES[k], edgecolor=SURFACE, linewidth=2,
               label=names[g], width=0.6)
        bottom = [b + v for b, v in zip(bottom, parts[g])]
    ax.set_xticks(range(len(labels)))
    ax.set_xticklabels(labels)
    ax.grid(axis="x", visible=False)
    ax.set_xlabel("Mức tải" if workload != "w1" else "Số VU")
    ax.set_ylabel("CPU (số nhân, trung bình pha đo)")
    ax.set_title(f"{workload_name(workload)}: CPU theo tiến trình", loc="left")
    ax.legend(loc="upper left")
    name = f"cpu_{workload}.png"
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


# ----------------------------------------------------------------------------- sự cố (W7, B4)

INCIDENT_TAIL_S = 10   # cửa sổ sự cố kéo dài thêm 10 giây sau sự kiện cuối (instance vừa nhận lại traffic)
STABLE_RUN_S = 10      # "ổn định lại": 10 giây liền không giây xấu nào
EVENT_NAMES = {"kill": "kill -9", "start": "bật lại", "ready": "sẵn sàng", "drain": "Nginx thôi gửi",
               "stop": "tắt êm", "undrain": "nhận lại traffic"}


def incident_metrics(run_dir: Path, window) -> dict | None:
    """Số liệu từng giây phía Nginx (timeline.csv) quanh các sự kiện của incidents.csv, chỉ trong pha đo, cùng CPU
    từng instance (procstat.csv, nhóm app_<cổng>)."""
    timeline = [{k: num(v) for k, v in r.items()} for r in read_csv(run_dir / "timeline.csv")]
    events = [(num(r["ts"]), r["event"], r["instance"]) for r in read_csv(run_dir / "incidents.csv")]
    if not timeline or not events or window is None:
        return None
    w0, w1 = window
    seconds = [r for r in timeline if w0 <= r["ts"] < w1]
    first, last = events[0][0], events[-1][0]
    before = [r for r in seconds if r["ts"] + 1 <= first]
    during = [r for r in seconds if first - 1 < r["ts"] <= last + INCIDENT_TAIL_S]
    after = [r for r in seconds if r["ts"] > last + INCIDENT_TAIL_S]
    baseline = statistics.median([r["p99_ms"] for r in before]) if before else None
    # Một giây "xấu": Nginx trả lỗi 5xx, hoặc p99 của giây đó vượt cả SLO lẫn 2 lần p99 bình thường
    threshold = max(100.0, 2 * baseline) if baseline else 100.0
    by_second = {int(r["ts"]): r for r in seconds}
    is_bad = lambda r: r["r5xx"] > 0 or r["p99_ms"] > threshold   # noqa: E731
    bad = [r for r in during if is_bad(r)]

    def settled_after(ts: float) -> float | None:
        """Giây từ ts tới đầu đoạn STABLE_RUN_S giây liền đều tốt (có số liệu và không xấu)."""
        for s in range(int(ts), int(w1) - STABLE_RUN_S + 1):
            if all(x in by_second and not is_bad(by_second[x]) for x in range(s, s + STABLE_RUN_S)):
                return max(0.0, s - ts)
        return None

    kill = next((ts for ts, event, _ in events if event == "kill"), None)
    undrains = [ts for ts, event, _ in events if event == "undrain"]
    starts = {i: ts for ts, event, i in events if event == "start"}
    startups = [(i, ts - starts[i]) for ts, event, i in events if event == "ready" and i in starts]
    # kill: hồi phục tính từ lúc instance chết; cuốn chiếu: từ lúc instance cuối nhận lại traffic
    settle_from = kill if kill is not None else (undrains[-1] if undrains else None)
    total = lambda rows, key: sum(r.get(key, 0) for r in rows)   # noqa: E731
    cpu = defaultdict(list)
    for r in read_csv(run_dir / "procstat.csv"):
        if r["metric"] == "cpu_cores" and r["key"].startswith("app_") and w0 <= num(r["ts"]) < w1:
            cpu[r["key"].removeprefix("app_")].append((num(r["ts"]) - w0, num(r["value"])))
    return {
        "events": events, "seconds": seconds, "w0": w0, "baseline_p99": baseline, "threshold": threshold,
        "requests": total(seconds, "requests"), "r5xx": total(seconds, "r5xx"),
        "post_5xx": total(seconds, "post_5xx"), "r409": total(seconds, "r409"), "retried": total(seconds, "retried"),
        "window_requests": total(during, "requests"), "window_5xx": total(during, "r5xx"),
        "window_s": (last + INCIDENT_TAIL_S) - first, "bad_seconds": len(bad),
        "settled_s": settled_after(settle_from) if settle_from is not None else None,
        "startups": startups, "cpu": dict(cpu),
        "p99_before": baseline,
        "p99_during_max": max((r["p99_ms"] for r in during), default=None),
        "p99_after": statistics.median([r["p99_ms"] for r in after]) if after else None,
    }


def chart_incident(plt, out: Path, name: str, inc: dict, slo: float) -> str:
    seconds, w0 = inc["seconds"], inc["w0"]
    xs = [r["ts"] + 0.5 - w0 for r in seconds]   # giữa giây của mỗi dòng (request kết thúc trong giây đó)
    ports = sorted({k.removeprefix("served_") for r in seconds for k in r if k.startswith("served_")}
                   | set(inc["cpu"]))
    color = {port: SERIES[(k + 1) % len(SERIES)] for k, port in enumerate(ports)}
    fig, (top, mid, bottom) = plt.subplots(3, 1, figsize=(8.5, 7.6), sharex=True,
                                           gridspec_kw={"height_ratios": [1, 1.1, 0.9]})
    top.plot(xs, [r["p99_ms"] for r in seconds], color=SERIES[0], linewidth=1.5, label="p99 từng giây")
    top.axhline(slo, color=INK_2, linewidth=1)
    top.annotate(f"SLO {slo:.0f} ms", xy=(0.01, slo), xycoords=("axes fraction", "data"), xytext=(0, 4),
                 textcoords="offset points", color=INK_2, fontsize=9)
    top.set_ylabel("p99 (ms, phía Nginx)")
    top.set_ylim(bottom=0)
    for port in ports:
        mid.plot(xs, [r.get(f"served_{port}", 0) for r in seconds], color=color[port], linewidth=1.5,
                 label=f"instance cổng {port}")
    # Request Nginx phải gửi sang instance khác (instance đầu lỗi kết nối) và lỗi 5xx client nhận, dạng cột
    retried = [(x, r["retried"]) for x, r in zip(xs, seconds) if r.get("retried")]
    if retried:
        mid.bar([x for x, _ in retried], [v for _, v in retried], width=1.0, color=SERIES[3], label="Nginx gửi lại")
    errors = [(x, r["r5xx"]) for x, r in zip(xs, seconds) if r["r5xx"]]
    if errors:
        mid.bar([x for x, _ in errors], [e for _, e in errors], width=1.0, color=SERIES[7], label="lỗi 5xx")
    mid.set_ylabel("request/giây")
    mid.set_ylim(bottom=0)
    mid.legend(loc="lower left", fontsize=8, ncol=4)
    # CPU từng instance: JVM vừa khởi động dùng nhiều CPU (biên dịch JIT) và tranh CPU với instance đang phục vụ
    for port in ports:
        points = sorted(inc["cpu"].get(port, []))
        if points:
            # Không có mẫu (instance đã chết, đang khởi động lại) thì ngắt đường, không nối thẳng qua khoảng trống
            gaps = sorted(b[0] - a[0] for a, b in zip(points, points[1:]))
            limit = 3 * gaps[len(gaps) // 2] if gaps else float("inf")
            xs_cpu, ys_cpu = [points[0][0]], [points[0][1]]
            for (t0, _), (t1, v1) in zip(points, points[1:]):
                if t1 - t0 > limit:
                    xs_cpu.append((t0 + t1) / 2)
                    ys_cpu.append(float("nan"))
                xs_cpu.append(t1)
                ys_cpu.append(v1)
            bottom.plot(xs_cpu, ys_cpu, color=color[port], linewidth=1.5)
    bottom.set_ylabel("CPU (nhân)")
    bottom.set_xlabel("giây kể từ đầu pha đo")
    bottom.set_ylim(bottom=0)
    drains = {i: ts for ts, event, i in inc["events"] if event == "drain"}
    if drains:
        # Khởi động lại cuốn chiếu: các sự kiện của một instance cách nhau vài giây, nên tô cả khoảng instance đó nằm
        # ngoài Nginx (từ lúc thôi gửi tới lúc nhận lại traffic) thay vì vẽ từng vạch
        undrains = {i: ts for ts, event, i in inc["events"] if event == "undrain"}
        for k, (i, start) in enumerate(drains.items()):
            end = undrains.get(i, start)
            for ax in (top, mid, bottom):
                ax.axvspan(start - w0, end - w0, color=GRID, alpha=0.6, linewidth=0)
            # Nhãn so le hai hàng: khoảng ngắn nằm sát nhau thì nhãn không đè lên nhau
            top.annotate(f"instance {i} ngoài Nginx", xy=(start - w0, 1), xycoords=("data", "axes fraction"),
                         xytext=(3, -3 - 11 * (k % 2)), textcoords="offset points", va="top", fontsize=8,
                         color=INK_2)
    else:
        for ts, event, instance in inc["events"]:
            for ax in (top, mid, bottom):
                ax.axvline(ts - w0, color=MUTED, linewidth=1, linestyle="--")
            top.annotate(f"{EVENT_NAMES.get(event, event)} {instance}", xy=(ts - w0, 1),
                         xycoords=("data", "axes fraction"), xytext=(2, -2), textcoords="offset points", rotation=90,
                         va="top", fontsize=8, color=INK_2)
    top.set_title(f"{name}: độ trễ, phân phối request và CPU quanh sự cố", loc="left")
    file = f"incident_{name}.png"
    fig.tight_layout()
    fig.savefig(out / file, dpi=130)
    plt.close(fig)
    return file


def incident_section(session: Path, runs: list[dict], plt, charts_dir: Path) -> list[str]:
    lines = ["## Sự cố: một instance chết, khởi động lại cuốn chiếu (W7, B4)", "",
             "Số liệu phía Nginx từng giây (`timeline.csv`, từ log truy cập), chỉ trong pha đo. Cửa sổ sự cố: từ sự "
             f"kiện đầu tới {INCIDENT_TAIL_S} giây sau sự kiện cuối. Giây xấu: Nginx trả 5xx, hoặc p99 của giây đó "
             "vượt cả SLO 100 ms lẫn 2 lần p99 trước sự cố. Ổn định lại: từ lúc `kill -9` (W7) hoặc lúc instance "
             f"cuối nhận lại traffic (W7r) tới đầu đoạn {STABLE_RUN_S} giây liền không có giây xấu nào. Khởi động: "
             "từ lúc bật lại tới lúc readiness báo sẵn sàng, từng instance. \"Gửi lại\": request Nginx chuyển sang "
             "instance khác khi instance đầu lỗi; POST và PATCH chỉ được chuyển khi chưa gửi được (lỗi lúc kết nối), "
             "đã gửi thì không bao giờ gửi lại. PUT đã ghi xong ở instance chết rồi được gửi lại thì nhận 409 (VU đọc "
             "lại version). Không phản hồi: request k6 hết 60 giây chờ.", "",
             "| Lần chạy | Sự cố | Request | Lỗi 5xx (POST, PATCH) | Không phản hồi | 409 | Gửi lại | "
             "Lỗi trong cửa sổ sự cố | Giây xấu | Ổn định lại (s) | Khởi động (s) | "
             "p99 trước / lớn nhất trong / sau (ms) |",
             "|---|---|---|---|---|---|---|---|---|---|---|---|"]
    charts = []
    for m in sorted(runs, key=lambda m: (m["config"], m["workload"], m["rep"])):
        run = Run(session / m["run"])
        inc = incident_metrics(run.dir, run.window)
        if inc is None:
            lines.append(f"| `{m['run']}` | {m['incident']} | thiếu timeline.csv hoặc incidents.csv |"
                         " | | | | | | | | |")
            continue
        kind = "kill -9 rồi bật lại" if m["incident"] == "kill" else "khởi động lại cuốn chiếu"
        if m["incident"] != "kill" and run.meta.get("roll_settle_s") is not None:
            kind += f", chờ {run.meta['roll_settle_s']} s"
        rate = 100.0 * inc["window_5xx"] / inc["window_requests"] if inc["window_requests"] else 0.0
        settled = fmt(inc["settled_s"], 0) if inc["settled_s"] is not None else "chưa"
        startups = ", ".join(f"{s:.0f}" for _, s in inc["startups"]) or "–"
        lines.append(
            f"| `{m['run']}` | {kind} | {inc['requests']:.0f} | {inc['r5xx']:.0f} ({inc['post_5xx']:.0f}) | "
            f"{m['rnone']:.0f} | {inc['r409']:.0f} | {inc['retried']:.0f} | "
            f"{rate:.2f}% ({inc['window_5xx']:.0f}/{inc['window_requests']:.0f} trong {inc['window_s']:.0f} s) | "
            f"{inc['bad_seconds']} | {settled} | {startups} | "
            f"{fmt(inc['p99_before'])} / {fmt(inc['p99_during_max'])} / {fmt(inc['p99_after'])} |")
        if plt and m["rep"] == min(r["rep"] for r in runs if r["config"] == m["config"] and r["workload"] == m["workload"]):
            charts.append(chart_incident(plt, charts_dir, m["run"], inc, 100.0))
    lines.append("")
    lines += ["Sự kiện (giây kể từ đầu pha đo):", ""]
    for m in sorted(runs, key=lambda m: (m["config"], m["workload"], m["rep"])):
        run = Run(session / m["run"])
        events = [(num(r["ts"]), r["event"], r["instance"]) for r in read_csv(run.dir / "incidents.csv")]
        if events and run.window:
            text = ", ".join(f"{ts - run.window[0]:.1f} {EVENT_NAMES.get(e, e)} {i}" for ts, e, i in events)
            lines.append(f"- `{m['run']}`: {text}")
    lines.append("")
    lines += [f"![{c}](charts/{c})" for c in charts]
    if charts:
        lines.append("")
    return lines


# ----------------------------------------------------------------------------- bão đăng nhập (W5, B5)

KIND_NAMES = {"stuffing": "dò từ ít địa chỉ", "spray": "dò ít tài khoản", "rush": "đăng nhập thật"}


def chart_slots(plt, out: Path, runs: list[dict], configs: list[str], key: str, spans: list[tuple],
                title: str, name: str) -> str:
    """p95 của W2 theo từng ô thời gian của pha đo (trung vị qua các lần lặp của mỗi cấu hình), các vùng của sự kiện
    (W5: cơn bão; W6: lúc gửi yêu cầu xuất và cửa sổ đợt xuất) tô nền."""
    fig, ax = plt.subplots(figsize=(7.5, 4.2))
    slot = runs[0][key]["slot_s"]
    for lo, hi, alpha, label in spans:
        ax.axvspan(lo, hi, color=GRID, alpha=alpha, linewidth=0, label=label)
    top, low = 0.0, float("inf")
    for cfg in configs:
        ms = [m for m in runs if m["config"] == cfg]
        if not ms:
            continue
        n = max(len(m[key]["slots"]) for m in ms)
        xs, ys = [], []
        for k in range(n):
            s = spread([m[key]["slots"][k] for m in ms if k < len(m[key]["slots"])])
            if s:
                xs.append(k * slot + slot / 2)
                ys.append(s[0])
        if ys:
            top, low = max(top, max(ys)), min(low, min(ys))
            ax.plot(xs, ys, color=color_of(configs, cfg), marker="o", markersize=4, label=cfg)
    # Thang log khi các cấu hình chênh nhau hơn 10 lần (bão làm hệ thống không có B5 chậm hàng giây; vẽ ngay trong
    # request có thể làm W2 chậm hàng giây), nhãn số thường
    log_scale = low > 0 and top / low > 10
    if log_scale:
        from matplotlib.ticker import FuncFormatter, NullFormatter
        ax.set_yscale("log")
        ax.yaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:g}"))
        ax.yaxis.set_minor_formatter(NullFormatter())
    else:
        ax.set_ylim(bottom=0)
    ax.set_xlabel("Giây kể từ đầu pha đo")
    ax.set_ylabel(f"p95 của W2 mỗi {slot} giây (ms{', thang log' if log_scale else ''})")
    ax.set_title(title, loc="left")
    ax.legend(loc="best")
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


def chart_storm(plt, out: Path, runs: list[dict], configs: list[str]) -> str:
    cfg = runs[0]["storm"]["config"]
    return chart_slots(plt, out, runs, configs, "storm", [(cfg["at"], cfg["at"] + cfg["duration"], 0.6, "bão đăng nhập")],
                       "W5: p95 của các endpoint khác quanh cơn bão đăng nhập", "storm_w5.png")


def storm_section(runs: list[dict], configs: list[str], plt, charts_dir: Path) -> list[str]:
    cfg0 = runs[0]["storm"]["config"]
    lines = ["## Bão đăng nhập (W5, B5)", "",
             f"W2 ở tốc độ cố định, cộng {cfg0['rate']} lần đăng nhập mỗi giây trong {cfg0['duration']} giây, từ giây "
             f"{cfg0['at']} của pha đo. Cơn bão gồm ba loại client: dò mật khẩu bằng danh sách email lộ ra từ nơi "
             f"khác từ {cfg0['bots']} địa chỉ ({100 * cfg0['stuffing']:.0f}%, giới hạn theo địa chỉ phải chặn), dò "
             f"mật khẩu của {cfg0['victims']} tài khoản, mỗi lần từ một địa chỉ khác ({100 * cfg0['spray']:.0f}%, "
             "giới hạn số lần sai theo email phải chặn), và người dùng thật cùng đăng nhập một lúc, đúng mật khẩu "
             f"({100 * (1 - cfg0['stuffing'] - cfg0['spray']):.0f}%, chỉ bulkhead của BCrypt giữ CPU lại). "
             "Trung vị (min–max) qua các lần lặp.", "",
             f"QA-R1: p95 của các endpoint khác trong lúc bão tăng không quá {100 * QA_R1_LIMIT:.0f}% so với trước "
             "bão; mỗi tài khoản bị chặn sau 5 lần sai.", "",
             "Cột \"theo ô 10 giây\" là trung vị p95 của các ô 10 giây trong cửa sổ, ít nhạy với một đỉnh ngắn.", "",
             "| Cấu hình | p95 trước bão (ms) | p95 trong bão (ms) | p95 sau bão (ms) | Tăng trong bão | QA-R1 | "
             "Theo ô 10 giây: trước / trong (ms) | Tăng (theo ô) | Lỗi W2 trong bão | Iteration W2 bị bỏ |",
             "|---|---|---|---|---|---|---|---|---|---|"]
    for cfg in configs:
        ms = [m for m in runs if m["config"] == cfg]
        if not ms:
            continue
        w = lambda name, key: spread([m["storm"]["windows"][name][key] for m in ms])   # noqa: E731
        inc = spread([m["storm"]["increase"] for m in ms])
        verdict = "–" if inc is None else ("đạt" if inc[0] <= QA_R1_LIMIT else "không đạt")
        inc_text = "–" if inc is None else fmt(tuple(100 * v for v in inc), 0, "%")
        slot_inc = spread([m["storm"].get("slot_increase") for m in ms])
        slot_text = "–" if slot_inc is None else fmt(tuple(100 * v for v in slot_inc), 0, "%")
        s = lambda key: spread([m["storm"].get(key) for m in ms])   # noqa: E731
        lines.append(f"| {cfg} | {fmt(w('before', 'p95'))} | {fmt(w('during', 'p95'))} | {fmt(w('after', 'p95'))} | "
                     f"{inc_text} | {verdict} | {fmt(s('slot_median_before'))} / {fmt(s('slot_median_during'))} | "
                     f"{slot_text} | {fmt(spread([100 * m['storm']['windows']['during']['err'] for m in ms]), 2, '%')} | "
                     f"{fmt(spread([m['storm']['dropped_main'] for m in ms]), 0)} |")
    lines += ["", "Kết quả các lần đăng nhập của cơn bão (tổng mỗi lần chạy, trung vị): 200 thành công, 401 mật khẩu "
              "đã được kiểm tra (tốn một phép băm), 429 bị giới hạn tần suất chặn trước khi băm, 503 bulkhead đầy "
              "(chờ quá 1 giây), lỗi là 5xx khác hoặc hết giờ.", "",
              "| Cấu hình | Loại | Số lần | 200 | 401 | 429 | 503 | Lỗi | p95 (ms) |",
              "|---|---|---|---|---|---|---|---|---|"]
    for cfg in configs:
        ms = [m for m in runs if m["config"] == cfg]
        for kind in STORM_KINDS:
            if not ms:
                continue
            k = lambda key: spread([m["storm"]["kinds"][kind][key] for m in ms])   # noqa: E731
            lines.append(f"| {cfg} | {KIND_NAMES[kind]} | {fmt(k('total'), 0)} | {fmt(k('ok'), 0)} | "
                         f"{fmt(k('rejected'), 0)} | {fmt(k('limited'), 0)} | {fmt(k('busy'), 0)} | "
                         f"{fmt(k('error'), 0)} | {fmt(k('p95'))} |")
    lines += ["", "| Cấu hình | Lần sai được kiểm tra mỗi tài khoản bị dò | Đăng nhập thật thành công | "
              "p95 đăng nhập thật thành công (ms) | CPU app trước/trong bão (nhân) | CPU bận trước/trong bão | "
              "Phép băm cùng lúc (tb/max) | 503 của bulkhead | 429 theo địa chỉ / theo email | Đăng nhập bị bỏ (thiếu VU) |",
              "|---|---|---|---|---|---|---|---|---|---|"]
    for cfg in configs:
        ms = [m for m in runs if m["config"] == cfg]
        if not ms:
            continue
        g = lambda key: spread([m["storm"].get(key) for m in ms])   # noqa: E731
        med = lambda key: (g(key) or (None,))[0]   # noqa: E731
        ok_share = g("rush_ok_share")
        lines.append(f"| {cfg} | {fmt(g('checked_per_victim'), 1)} | "
                     f"{'–' if ok_share is None else fmt(tuple(100 * v for v in ok_share), 0, '%')} | "
                     f"{fmt(g('rush_ok_p95'))} | {fmt(med('cpu_app_before'), 2)} / {fmt(med('cpu_app_during'), 2)} | "
                     f"{fmt(med('sut_busy_before'), 0, '%')} / {fmt(med('sut_busy_during'), 0, '%')} | "
                     f"{fmt(med('hash_active_mean'), 1)} / {fmt(med('hash_active_max'), 0)} | "
                     f"{fmt(g('hash_rejected'), 0)} | {fmt(med('limited_ip-credentials'), 0)} / "
                     f"{fmt(med('limited_login-email'), 0)} | {fmt(g('dropped'), 0)} |")
    lines.append("")
    if plt:
        lines += [f"![W5](charts/{chart_storm(plt, charts_dir, runs, configs)})", ""]
    return lines


# ----------------------------------------------------------------------------- đợt xuất sơ đồ (W6, B6)

def chart_exports(plt, out: Path, runs: list[dict], configs: list[str]) -> str:
    cfg = runs[0]["exports"]["config"]
    spans = [(cfg["at"], cfg["at"] + cfg["duration"], 0.35, "cửa sổ đợt xuất"),
             (cfg["at"], cfg["at"] + cfg["spread"], 0.6, "lúc gửi yêu cầu xuất")]
    return chart_slots(plt, out, runs, configs, "exports", spans,
                       "W6: p95 của các endpoint khác quanh đợt xuất sơ đồ", "exports_w6.png")


def export_section(runs: list[dict], configs: list[str], plt, charts_dir: Path) -> list[str]:
    cfg0 = runs[0]["exports"]["config"]
    groups = []
    for cfg in configs:
        for workload in sorted({m["workload"] for m in runs if m["config"] == cfg}):
            ms = [m for m in runs if m["config"] == cfg and m["workload"] == workload]
            groups.append((cfg, workload_name(workload), ms))
    lines = ["## Xuất sơ đồ (W6, B6)", "",
             f"W2 ở tốc độ cố định, cộng {cfg0['count']} yêu cầu xuất {cfg0['format'].upper()} các sơ đồ cỡ "
             f"{cfg0['size']} (mỗi yêu cầu một sơ đồ, do chủ sơ đồ xuất) rải đều trong {cfg0['spread']} giây từ giây "
             f"{cfg0['at']} của pha đo. Cửa sổ \"trong\" kéo {cfg0['duration']} giây để gồm cả lúc worker còn vẽ. Bản "
             "đồng bộ vẽ ngay trong request (`GET /diagrams/{id}/export`, cách làm trước B6); bản bất đồng bộ tạo job "
             "(202), hỏi trạng thái theo `Retry-After` rồi tải file, worker là tiến trình riêng chạy với độ ưu tiên "
             "thấp trên cùng CPU. W6k: worker 1 bị `kill -9` giữa đợt xuất; job nó đang vẽ phải được worker còn lại "
             "lấy lại khi hết hạn giữ việc. Trung vị (min–max) qua các lần lặp.", "",
             f"QA-P4: p95 của các endpoint khác trong đợt xuất tăng không quá {100 * QA_P4_LIMIT:.0f}% so với trước "
             "đợt xuất, và mọi yêu cầu xuất đều có file.", "",
             "| Cấu hình | Kịch bản | p95 trước (ms) | p95 trong (ms) | p95 sau (ms) | Tăng | Theo ô 10 giây: trước / "
             "trong (ms) | Tăng (theo ô) | Lỗi W2 trong đợt | Iteration W2 bị bỏ | Có file | QA-P4 |",
             "|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for cfg, workload, ms in groups:
        w = lambda name, key: spread([m["exports"]["windows"][name][key] for m in ms])   # noqa: E731
        s = lambda key: spread([m["exports"].get(key) for m in ms])   # noqa: E731
        inc, slot_inc = s("increase"), s("slot_increase")
        pct = lambda v: "–" if v is None else fmt(tuple(100 * x for x in v), 0, "%")   # noqa: E731
        verdicts = [m["exports"]["qa_p4"] for m in ms]
        verdict = ("–" if None in verdicts else "đạt" if all(verdicts)
                   else "không đạt" if not any(verdicts) else f"đạt {sum(verdicts)}/{len(verdicts)} lần")
        done = spread([m["exports"]["outcomes"]["done"] for m in ms])
        lines.append(f"| {cfg} | {workload} | {fmt(w('before', 'p95'))} | {fmt(w('during', 'p95'))} | "
                     f"{fmt(w('after', 'p95'))} | {pct(inc)} | {fmt(s('slot_median_before'))} / "
                     f"{fmt(s('slot_median_during'))} | {pct(slot_inc)} | "
                     f"{fmt(spread([100 * m['exports']['windows']['during']['err'] for m in ms]), 2, '%')} | "
                     f"{fmt(s('dropped_main'), 0)} | {fmt(done, 0)}/{ms[0]['exports']['config']['count']} | {verdict} |")
    seconds = lambda stat: None if stat is None else tuple(v / 1000 for v in stat)   # noqa: E731
    lines += ["", "Phía client (k6): thời gian từ lúc gửi yêu cầu tới lúc tải xong file, kết quả mỗi yêu cầu (có file, "
              "job lỗi hay 4xx/5xx, 429 do giới hạn số job đang chờ, quá "
              f"{cfg0['timeout']} giây), p95 của request gửi yêu cầu (POST, hay GET của bản đồng bộ, gồm cả lúc vẽ), "
              "số lần hỏi trạng thái mỗi yêu cầu và p95 của request tải file.", "",
              "| Cấu hình | Kịch bản | Cách xuất | Có file / lỗi / 429 / quá giờ | Tới khi có file p50 / p95 / max (s) | "
              "p95 gửi yêu cầu (ms) | Lần hỏi mỗi yêu cầu | p95 tải file (ms) |",
              "|---|---|---|---|---|---|---|---|"]
    for cfg, workload, ms in groups:
        o = lambda key: fmt(spread([m["exports"]["outcomes"][key] for m in ms]), 0)   # noqa: E731
        d = lambda key: fmt(seconds(spread([m["exports"]["duration"][key] for m in ms])), 1)   # noqa: E731
        k = lambda kind: fmt(spread([m["exports"]["kinds"][kind]["p95"] for m in ms]), 0)   # noqa: E731
        mode = ms[0]["exports"]["config"]["mode"]
        lines.append(f"| {cfg} | {workload} | {'bất đồng bộ' if mode == 'async' else 'đồng bộ'} | "
                     f"{o('done')} / {o('failed')} / {o('rejected')} / {o('timeout')} | "
                     f"{d('p50')} / {d('p95')} / {d('max')} | {k('request')} | "
                     f"{fmt(spread([m['exports']['polls_per_export'] for m in ms]), 1)} | "
                     f"{k('download') if mode == 'async' else '–'} |")
    lines += ["", "Phía server: job theo đồng hồ của CSDL (`export_jobs.csv`, chỉ bản bất đồng bộ): chờ trong hàng đợi "
              "(tạo job tới lần lấy việc cuối), vẽ (lần lấy việc cuối tới lúc xong), job phải thử lại (worker chết "
              "giữa chừng hay lỗi), số job xong mỗi phút (từ lúc bắt đầu job đầu tới lúc xong job cuối; không vượt "
              "được tốc độ đến "
              f"{60 * cfg0['count'] / cfg0['spread']:.0f} job/phút của đợt xuất). CPU và luồng Tomcat trong cửa sổ "
              "đợt xuất.", "",
              "| Cấu hình | Kịch bản | Job xong / lỗi / còn dở | Chờ hàng đợi p50 / max (s) | Vẽ p50 / max (s) | "
              "Job thử lại | Job/phút | CPU worker tb / max (nhân) | CPU app trước / trong (nhân) | "
              "CPU bận trước / trong | Luồng Tomcat bận max trước / trong | Kết nối chờ max trong |",
              "|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for cfg, workload, ms in groups:
        g = lambda key: spread([m["exports"].get(key) for m in ms])   # noqa: E731
        q = lambda key, part: spread([m["exports"][key][part] for m in ms])   # noqa: E731
        has_jobs = any(m["exports"]["jobs"] for m in ms)
        jobs = (f"{fmt(g('jobs_done'), 0)} / {fmt(g('jobs_failed'), 0)} / {fmt(g('jobs_pending'), 0)}"
                if has_jobs else "–")
        lines.append(f"| {cfg} | {workload} | {jobs} | {fmt(q('queued_s', 'p50'), 1)} / {fmt(q('queued_s', 'max'), 1)} | "
                     f"{fmt(q('render_s', 'p50'), 2)} / {fmt(q('render_s', 'max'), 2)} | "
                     f"{fmt(g('retried_jobs'), 0) if has_jobs else '–'} | {fmt(g('jobs_per_min'), 0)} | "
                     f"{fmt(g('cpu_worker_during'), 2)} / {fmt(g('cpu_worker_max'), 2)} | "
                     f"{fmt(g('cpu_app_before'), 2)} / {fmt(g('cpu_app_during'), 2)} | "
                     f"{fmt(g('sut_busy_before'), 0, '%')} / {fmt(g('sut_busy_during'), 0, '%')} | "
                     f"{fmt(g('tomcat_busy_max_before'), 0)} / {fmt(g('tomcat_busy_max_during'), 0)} | "
                     f"{fmt(g('hikari_pending_max_during'), 0)} |")
    killed = [m for m in runs if m["exports"].get("worker_killed_at") is not None]
    if killed:
        lines += ["", "Worker bị giết (W6k):", ""]
        for m in sorted(killed, key=lambda m: (m["config"], m["rep"])):
            ex = m["exports"]
            lines.append(f"- `{m['run']}`: worker 1 bị `kill -9` ở giây {ex['worker_killed_at']:.1f} của pha đo; "
                         f"{ex['retried_jobs'] or 0} job được lấy lại ({ex['retried_done'] or 0} xong), "
                         f"{ex['jobs_done']}/{ex['jobs']} job xong, {ex['jobs_pending']} còn dở khi lần chạy kết thúc.")
    sizes = [m["exports"] for m in runs if m["exports"].get("source_mb") is not None]
    if sizes:
        src = spread([ex["source_mb"] for ex in sizes])
        res = spread([ex["result_kb"] for ex in sizes])
        lines += ["", f"Sơ đồ được xuất: trung vị {fmt(src, 2, ' MB')} JSON; file kết quả trung vị {fmt(res, 0, ' KB')}."]
    lines.append("")
    if plt:
        lines += [f"![W6](charts/{chart_exports(plt, charts_dir, runs, configs)})", ""]
    return lines


# ----------------------------------------------------------------------------- dung lượng phiên bản (WH, B7)

def chart_storage(plt, out: Path, runs: list[dict], configs: list[str]) -> str:
    shown = [c for c in configs if any(m["config"] == c for m in runs)]
    parts = {t: [] for t in VERSION_TABLES}
    for cfg in shown:
        ms = [m for m in runs if m["config"] == cfg]
        for t in VERSION_TABLES:
            s = spread([m["storage"]["tables"].get(t, {}).get("total_bytes", 0) / 2**20 for m in ms])
            parts[t].append(s[0] if s else 0)
    fig, ax = plt.subplots(figsize=(max(6.0, 1.1 * len(shown) + 2.5), 4.2))
    bottom = [0.0] * len(shown)
    for k, t in enumerate(VERSION_TABLES):
        ax.bar(range(len(shown)), parts[t], bottom=bottom, color=SERIES[k], edgecolor=SURFACE, linewidth=2,
               label=t, width=0.6)
        bottom = [b + v for b, v in zip(bottom, parts[t])]
    for x, total in enumerate(bottom):
        ax.annotate(f"{total:.0f} MB", (x, total), textcoords="offset points", xytext=(0, 4), ha="center",
                    color=INK_2, fontsize=9)
    ax.set_xticks(range(len(shown)))
    ax.set_xticklabels(shown)
    ax.grid(axis="x", visible=False)
    ax.set_ylabel("Dung lượng tăng thêm (MB, gồm TOAST và index)")
    ax.set_title("WH: dung lượng lưu phiên bản tăng thêm", loc="left")
    # Chỗ trống phía trên cho nhãn tổng và chú thích một hàng, không đè lên cột
    ax.set_ylim(0, 1.3 * max(bottom + [1.0]))
    ax.legend(loc="upper center", ncol=len(VERSION_TABLES))
    name = "storage_wh.png"
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


def migration_lines(session: Path) -> list[str]:
    """CSDL mẫu riêng của jar có migration mới hơn (migrate_template.sh): migration nào, mất bao lâu, bảng phiên bản
    trước và sau."""
    files = sorted(session.glob("template-*.txt"))
    if not files:
        return []
    lines = ["Migration trên CSDL mẫu: jar mới hơn chạy migration của nó một lần trên bản chép của CSDL mẫu chung "
             "(`bench/kaggle/migrate_template.sh`), thời gian khởi động gồm cả migration; bảng phiên bản là "
             "`diagram_versions` cộng `diagram_contents`, sau `VACUUM`.", ""]
    for f in files:
        cfg = f.stem.removeprefix("template-")
        part, head, sizes = "head", [], {"before": {}, "after": {}}
        for line in f.read_text(encoding="utf-8").splitlines():
            if line.startswith("## "):
                part = "before" if "trước" in line else "after"
            elif part == "head" and line.strip() and not line.startswith("#"):
                head.append(line.strip())
            elif part != "head" and len(line.split()) == 2:
                table, size = line.split()
                sizes[part][table] = num(size)
        version = lambda part: sum(sizes[part].get(t, 0) for t in VERSION_TABLES) / 2**20   # noqa: E731
        total = lambda part: sum(sizes[part].values()) / 2**20   # noqa: E731
        lines.append(f"- {cfg}: {'; '.join(head)}. Bảng phiên bản {version('before'):.1f} MB → "
                     f"{version('after'):.1f} MB, cả CSDL {total('before'):.1f} MB → {total('after'):.1f} MB.")
    lines.append("")
    return lines


def storage_section(session: Path, runs: list[dict], configs: list[str], plt, charts_dir: Path) -> list[str]:
    base = configs[0]
    wh = [m for m in runs if m.get("history")]
    lines = ["## Dung lượng phiên bản (B7, QA-ST1)", ""]
    if wh:
        h = wh[0]["history"]["config"]
        restore = (f", khôi phục một phiên bản cũ hơn sau mỗi {h['restoreEvery']} vòng (server tự lưu trạng thái ngay "
                   "trước đó thành một phiên bản sao lưu)" if h["restoreEvery"] else "")
        lines += [f"WH sinh lịch sử qua API: {h['diagrams']} sơ đồ mới (80% S, 18% M, 2% L như dữ liệu chuẩn), mỗi sơ "
                  f"đồ {h['rounds']} vòng \"sửa khoảng {100 * h['edit']:.0f}% số node bằng PUT rồi lưu phiên bản\""
                  f"{restore}. Mọi cấu hình nhận đúng cùng một chuỗi nội dung (seed {h['seed']}).", ""]
    lines += ["Dung lượng là phần tăng của `diagram_versions` cộng `diagram_contents` (gồm TOAST và index) từ ngay "
              "trước k6 tới sau khi app dừng; phiên bản, nội dung là số dòng thật sự thêm vào hai bảng đó "
              f"(`pg_stat_user_tables`). Cột \"so với {base}\" so byte cho mỗi phiên bản (W2, W3 chạy theo thời gian "
              f"nên số phiên bản mỗi cấu hình hơi khác nhau). QA-ST1: WH thêm ít hơn {base} ít nhất "
              f"{100 * QA_ST1_LIMIT:.0f}% byte cho mỗi phiên bản. Trung vị (min–max) qua các lần lặp.", "",
              "| Kịch bản | Cấu hình | Phiên bản thêm | Nội dung thêm | Tăng `diagram_versions` (MB) | "
              f"Tăng `diagram_contents` (MB) | Tổng tăng (MB) | Trong đó TOAST (MB) | KB/phiên bản | So với {base} | "
              "QA-ST1 |",
              "|---|---|---|---|---|---|---|---|---|---|---|"]
    for workload in sorted({m["workload"] for m in runs}, key=lambda w: (w != "wh", w)):
        base_ms = [m for m in runs if m["workload"] == workload and m["config"] == base]
        base_bpv = (spread([m["storage"]["bytes_per_version"] for m in base_ms]) or (None,))[0]
        for cfg in configs:
            ms = [m for m in runs if m["workload"] == workload and m["config"] == cfg]
            if not ms:
                continue
            s = lambda f: spread([f(m["storage"]) for m in ms])   # noqa: E731
            table = lambda t: s(lambda st: st["tables"][t]["total_bytes"] / 2**20 if t in st["tables"] else None)   # noqa: E731
            bpv = s(lambda st: st["bytes_per_version"])
            change, verdict = "–", "–"
            if base_bpv and cfg != base:
                ratios = [m["storage"]["bytes_per_version"] / base_bpv - 1 for m in ms]
                change = fmt(spread([100 * r for r in ratios]), 0, "%")
                if workload == "wh":
                    passed = [-r >= QA_ST1_LIMIT for r in ratios]
                    verdict = ("đạt" if all(passed) else "không đạt" if not any(passed)
                               else f"đạt {sum(passed)}/{len(passed)} lần")
            lines.append(f"| {workload_name(workload)} | {cfg} | {fmt(s(lambda st: st['versions']), 0)} | "
                         f"{fmt(s(lambda st: st['contents']), 0)} | {fmt(table('diagram_versions'))} | "
                         f"{fmt(table('diagram_contents'))} | {fmt(s(lambda st: st['growth'] / 2**20))} | "
                         f"{fmt(s(lambda st: st['toast_growth'] / 2**20))} | "
                         f"{fmt(None if bpv is None else tuple(v / 1024 for v in bpv))} | {change} | {verdict} |")
    lines.append("")
    if wh:
        lines += ["WH: công việc (sơ đồ xong / dừng giữa chừng, phiên bản người dùng lưu, phiên bản sao lưu khi khôi "
                  "phục, data gửi lên bằng PUT), thời gian từ đầu kịch bản tới khi lần lặp cuối xong và throughput "
                  "(sau warm-up).", "",
                  "| Cấu hình | Sơ đồ xong / dừng | Phiên bản lưu | Sao lưu khi khôi phục | Data PUT (MB) | Thời gian (s) | "
                  "Throughput (req/s) | CPU app | CPU PostgreSQL |",
                  "|---|---|---|---|---|---|---|---|---|"]
        for cfg in configs:
            ms = [m for m in wh if m["config"] == cfg]
            if not ms:
                continue
            g = lambda key: spread([m["history"][key] for m in ms])   # noqa: E731
            lines.append(f"| {cfg} | {fmt(g('diagrams'), 0)} / {fmt(g('failed_diagrams'), 0)} | {fmt(g('versions'), 0)} | "
                         f"{fmt(g('backups'), 0)} | {fmt(spread([m['history']['put_bytes'] / 2**20 for m in ms]), 0)} | "
                         f"{fmt(g('duration_s'), 0)} | {fmt(spread([m.get('rps') for m in ms]), 0)} | "
                         f"{fmt(spread([m.get('cpu_app') for m in ms]), 2)} | "
                         f"{fmt(spread([m.get('cpu_db') for m in ms]), 2)} |")
        shown = [c for c in configs if any(m["config"] == c for m in wh)]
        lines += ["", "WH: p50 / p95 theo thao tác và cỡ sơ đồ (ms, trung vị qua các lần lặp, sau warm-up). PUT gửi cả "
                  "data; lưu phiên bản và khôi phục chép data trong CSDL, khôi phục trả data về. WH là tải đóng chạy "
                  "hết tốc độ và k6 dựng lại JSON (tới 1 MB) ở mỗi vòng sửa, nên k6 có thể là nút thắt (xem kiểm tra "
                  "tính hợp lệ); độ trễ chính để so giữa các cấu hình là W3.", "",
                  "| Thao tác | Cỡ | " + " | ".join(shown) + " |", "|---|---|" + "---|" * len(shown)]
        for op in HISTORY_OPS:
            for size in HISTORY_SIZES:
                cells = []
                for cfg in shown:
                    ops = [m["history"]["ops"].get((op, size)) for m in wh if m["config"] == cfg]
                    ops = [o for o in ops if o]
                    p50 = spread([o["p50"] for o in ops])
                    p95 = spread([o["p95"] for o in ops])
                    cells.append(f"{fmt(p50 and p50[0])} / {fmt(p95 and p95[0])}" if ops else "–")
                if any(c != "–" for c in cells):
                    lines.append(f"| {op} | {size} | " + " | ".join(cells) + " |")
        lines.append("")
        if plt:
            lines += [f"![Dung lượng WH](charts/{chart_storage(plt, charts_dir, wh, configs)})", ""]
    lines += migration_lines(session)
    return lines


# ----------------------------------------------------------------------------- cộng tác (W4, B8)

def chart_collab(plt, out: Path, runs: list[dict], configs: list[str]) -> str:
    shown = [c for c in configs if any(m["config"] == c for m in runs)]
    levels = sorted({m["level"] for m in runs}, key=level_key)
    fig, axes = plt.subplots(1, 2, figsize=(max(9.0, 2.2 * len(shown) * len(levels) / 2 + 5), 4.2))
    width = 0.8 / max(1, len(shown))
    panels = ((axes[0], lambda c: c["prop_p95"], "Lan truyền p95 (ms, thang log)", True),
              (axes[1], lambda c: None if c["conflict_rate"] is None else 100 * c["conflict_rate"],
               "409 (% số lần ghi)", False))
    for ax, value, label, log in panels:
        for k, cfg in enumerate(shown):
            heights = []
            for level in levels:
                s = spread([value(m["collab"]) for m in runs if m["config"] == cfg and m["level"] == level])
                heights.append(s[0] if s else 0)
            xs = [x + (k - (len(shown) - 1) / 2) * width for x in range(len(levels))]
            ax.bar(xs, heights, width=width * 0.9, color=SERIES[k % len(SERIES)], edgecolor=SURFACE, label=cfg)
            for x, h in zip(xs, heights):
                ax.annotate(f"{h:.0f}" if h >= 10 or log else f"{h:.1f}", (x, h), textcoords="offset points",
                            xytext=(0, 3), ha="center", color=INK_2, fontsize=8)
        ax.set_xticks(range(len(levels)))
        ax.set_xticklabels([f"{lv} người sửa" for lv in levels])
        ax.grid(axis="x", visible=False)
        ax.set_ylabel(label)
        if log:
            ax.set_yscale("log")
            ax.axhline(QA_C1_PROPAGATION_MS, color=MUTED, linestyle="--", linewidth=1)
            ax.text(0.99, QA_C1_PROPAGATION_MS, f"QA-C1 {QA_C1_PROPAGATION_MS:.0f} ms", color=MUTED, fontsize=8,
                    ha="right", va="bottom", transform=ax.get_yaxis_transform())
    axes[0].set_title("W4: lan truyền tới người sửa khác", loc="left")
    axes[1].set_title("W4: ghi bị 409", loc="left")
    axes[1].legend(loc="upper right")
    name = "collab_w4.png"
    fig.tight_layout()
    fig.savefig(out / name, dpi=130)
    plt.close(fig)
    return name


def collab_section(runs: list[dict], configs: list[str], plt, charts_dir: Path) -> list[str]:
    cfg0 = runs[0]["collab"]["config"]
    lines = ["## Cộng tác (W4, B8)", "",
             f"Mỗi người sửa một node riêng của cùng một sơ đồ cỡ {cfg0['size']}, trung bình {cfg0['interval']} ms một "
             f"lần (±{100 * cfg0['jitter']:.0f}%, lịch sửa có seed {cfg0['seed']}, như nhau ở mọi cấu hình), mọi "
             "người dùng chung một link quyền sửa. **put** (cách trước B8): đọc sơ đồ mới nhất, đổi node của mình, PUT "
             f"cả sơ đồ kèm version, 409 thì đọc lại và thử lại (tối đa {cfg0['maxRetries']} lần); người khác thấy "
             "thay đổi ở lần đọc kế tiếp của họ. **patch** (B8): một thao tác `node.update` qua `PATCH "
             "/diagrams/{id}/content`, thay đổi của người khác tới qua WebSocket STOMP (`/topic/diagrams/{id}`). "
             "Mỗi người có tối đa một lần sửa đang chạy: tới lượt mà lần trước chưa xong thì lượt đó bị bỏ.", "",
             "Byte mỗi lần sửa: body client gửi để ghi (gồm lần thử lại) và body mọi client nhận để theo kịp (GET, "
             "response của lần ghi, tin WebSocket gửi tới mọi người theo dõi), chia cho số lần sửa xong. Xác nhận: từ "
             "lúc sửa tới khi server trả lời đã ghi (put: gồm GET và lần thử lại). Lan truyền: từ lúc sửa tới lúc "
             "một người khác thấy giá trị mới, mỗi cặp (lần sửa, người nhận) một mẫu. "
             f"QA-C1: 409 dưới {100 * QA_C1_CONFLICT:.1f}% số lần ghi và lan truyền p95 ≤ {QA_C1_PROPAGATION_MS:.0f} ms. "
             "Trung vị (min–max) qua các lần lặp.", "",
             "| Người sửa | Cấu hình | Cách sửa | Instance | Sửa xong/giây | 409 (% lần ghi) | Byte gửi / nhận mỗi "
             "lần sửa | Xác nhận p50 / p95 (ms) | Lan truyền p50 / p95 / p99 (ms) | QA-C1 |",
             "|---|---|---|---|---|---|---|---|---|---|"]
    groups = defaultdict(list)
    for m in runs:
        groups[(m["level"], m["config"])].append(m)
    order = sorted(groups, key=lambda k: (level_key(k[0]), configs.index(k[1])))
    for level, cfg in order:
        ms = groups[(level, cfg)]
        c = lambda key: spread([m["collab"][key] for m in ms])   # noqa: E731
        conflict = c("conflict_rate")
        verdicts = [m["collab"]["qa_c1"] for m in ms]
        verdict = ("–" if None in verdicts else "đạt" if all(verdicts)
                   else "không đạt" if not any(verdicts) else f"đạt {sum(verdicts)}/{len(verdicts)} lần")
        # Byte với lần sửa nhỏ (một thao tác), KB với lần sửa gửi cả sơ đồ
        size = lambda stat: ("–" if stat is None else fmt(stat, 0, " B") if stat[0] < 10 * 1024   # noqa: E731
                             else fmt(tuple(v / 1024 for v in stat), 1, " KB"))
        lines.append(f"| {level} | {cfg} | {ms[0]['collab']['config']['mode']} | {ms[0].get('instances') or 1} | "
                     f"{fmt(c('edits_per_s'))} | "
                     f"{'–' if conflict is None else fmt(tuple(100 * v for v in conflict), 1, '%')} | "
                     f"{size(c('sent_per_edit'))} / {size(c('received_per_edit'))} | "
                     f"{fmt(c('edit_p50'), 0)} / {fmt(c('edit_p95'), 0)} | {fmt(c('prop_p50'), 0)} / "
                     f"{fmt(c('prop_p95'), 0)} / {fmt(c('prop_p99'), 0)} | {verdict} |")
    lines += ["", "Phía server ở cùng các lần chạy (trung vị qua các lần lặp; CPU app là tổng các instance):", "",
              "| Người sửa | Cấu hình | CPU app | CPU PostgreSQL | CPU Redis | CPU Nginx | CPU k6 | SQL/request | "
              "Transaction CSDL/request | Kết nối CSDL đang dùng | GC (ms/giây) |",
              "|---|---|---|---|---|---|---|---|---|---|---|"]
    for level, cfg in order:
        ms = groups[(level, cfg)]
        g = lambda key: spread([m.get(key) for m in ms])   # noqa: E731
        lines.append(f"| {level} | {cfg} | {fmt(g('cpu_app'), 2)} | {fmt(g('cpu_db'), 2)} | {fmt(g('cpu_cache'), 2)} | "
                     f"{fmt(g('cpu_lb'), 2)} | {fmt(g('cpu_loadgen'), 2)} | {fmt(g('sql_per_req'), 2)} | "
                     f"{fmt(g('commits_per_req'), 2)} | {fmt(g('hikari_active'))} | {fmt(g('gc_ms_per_s'), 2)} |")
    lines += ["", "Toàn vẹn (cả lần chạy, mọi lần lặp): version của sơ đồ tăng đúng bằng số lần sửa xong, dòng sự "
              "kiện của mỗi phiên không hụt version và không sai thứ tự; lần chạy lệch được ghi ở phần kiểm tra tính "
              "hợp lệ.", ""]
    integrity = [m for m in runs if m["collab"]["version_advance"] is not None
                 and m["collab"]["version_advance"] == m["collab"]["ok_total"]
                 and not m["collab"]["gaps"] and not m["collab"]["reordered"]]
    lines += [f"{len(integrity)}/{len(runs)} lần chạy đạt mọi kiểm tra toàn vẹn.", ""]
    lines += ["Dòng sự kiện (cả lần chạy, cộng mọi phiên hoặc mọi instance, trung vị qua các lần lặp). Client: version "
              "hụt và lần sai thứ tự k6 thấy. Server (`diagramio.collab.events`): sự kiện tới sớm phải chờ version "
              "trước, version bị bỏ qua sau `reorder-wait`, sự kiện tới muộn hoặc trùng nên bị bỏ, sự kiện bỏ vì hàng "
              "đợi đầy, publish lên Redis lỗi. \"–\": bản đang đo chưa có bộ đếm đó (chờ, bỏ qua, tới muộn có từ "
              "v2.8.1).", "",
              "| Người sửa | Cấu hình | Client: hụt / sai thứ tự | Server: chờ thứ tự | Bỏ qua sau khi chờ | "
              "Tới muộn hoặc trùng | Hàng đợi đầy | Publish Redis lỗi |",
              "|---|---|---|---|---|---|---|---|"]
    for level, cfg in order:
        ms = groups[(level, cfg)]
        e = lambda key: fmt(spread([m["collab"][key] for m in ms]), 0)   # noqa: E731
        lines.append(f"| {level} | {cfg} | {e('gaps')} / {e('reordered')} | {e('events_held')} | "
                     f"{e('events_missed')} | {e('events_late')} | {e('events_dropped')} | "
                     f"{e('events_remote_failed')} |")
    lines.append("")
    if plt:
        lines += [f"![W4](charts/{chart_collab(plt, charts_dir, runs, configs)})", ""]
    return lines


# ----------------------------------------------------------------------------- báo cáo

def env_summary(session: Path) -> list[str]:
    text = (session / "env.txt").read_text(encoding="utf-8", errors="replace") if (session / "env.txt").exists() else ""

    def grab(pattern):
        m = re.search(pattern, text, re.M)
        return m.group(1).strip() if m else "?"

    model = grab(r"^Model name:\s*(.+)$")
    cpus = grab(r"^CPU\(s\):\s*(\d+)$")
    threads = grab(r"^Thread\(s\) per core:\s*(\d+)$")
    memory = grab(r"^Mem:\s+(\S+)")
    os_name = grab(r'PRETTY_NAME="?([^"]+)')
    sut = grab(r"hệ thống được đo \([^)]*\): (.+)$")
    loadgen = grab(r"tạo tải và thu số liệu \(k6, bench/collect\): (.+)$")
    java = grab(r"^(openjdk version .+)$")
    k6 = grab(r"^(k6 v\S+)")
    postgres = grab(r"^(PostgreSQL \d+\.\d+)")
    return [
        f"- Máy: {model}, {cpus} vCPU ({threads} luồng/nhân), RAM {memory}",
        f"- Hệ điều hành: {os_name}",
        f"- Bố trí CPU: hệ thống được đo {sut}, tạo tải {loadgen}",
        f"- Phần mềm: {java}; {k6}; {postgres}",
    ]


def write_report(session: Path, metrics: list[dict]) -> Path:
    plt = charts_available()
    charts_dir = session / "charts"
    if plt:
        charts_dir.mkdir(exist_ok=True)
    configs = sorted({m["config"] for m in metrics})
    usable = [m for m in metrics if not m["profiled"] and m["status"] == "ok"]
    lines = [f"# Kết quả đo: {session.name}", ""]
    lines += ["Sinh tự động bởi `bench/analysis/report.py`. Phương pháp: "
              "[ADR-0001](../../../docs/adr/0001-phuong-phap-do.md), cách chạy lại: [bench/README.md](../../README.md).", ""]
    lines += ["## Môi trường", ""] + env_summary(session)
    configs_txt = session / "configs.txt"
    if configs_txt.exists():
        for line in configs_txt.read_text().split("\n"):
            if line.strip():
                parts = line.split(maxsplit=3)   # cấu hình, ref, commit, [tham số app]
                cfg, ref, sha = parts[:3]
                args = f", tham số `{parts[3]}`" if len(parts) > 3 else ""
                scaled = next((m for m in metrics if m["config"] == cfg and m.get("instances")), None)
                if scaled:
                    args += f"; {scaled['instances']} instance sau Nginx"
                    if scaled.get("heap_mb_per_instance"):
                        args += (f", mỗi instance heap {scaled['heap_mb_per_instance']} MB, pool "
                                 f"{scaled['pool_per_instance']} kết nối")
                workers = next((m for m in metrics if m["config"] == cfg and m.get("workers")), None)
                if workers:
                    sched = f" ({workers['worker_sched']})" if workers.get("worker_sched") else ""
                    args += f"; {workers['workers']} worker xuất sơ đồ{sched}"
                tuned = next((m for m in metrics if m["config"] == cfg and m.get("db_settings")), None)
                if tuned:
                    args += f"; CSDL đặt `{tuned['db_settings']}`"
                lines.append(f"- Cấu hình {cfg}: `{ref}` (commit `{sha[:10]}`){args}")
    explain_lines = explain_tables(session)
    manifest_path = session / "manifest.json"
    if manifest_path.exists():
        man = json.loads(manifest_path.read_text(encoding="utf-8"))
        c = man["counts"]
        lines.append(f"- Dữ liệu: scale {man['scale']}, seed {man['seed']}: {c['users']} user, {c['diagrams']} sơ đồ "
                     f"({man['data_bytes']['diagrams'] / 2**20:.0f} MB data), {c['diagram_versions']} phiên bản, "
                     f"{c['diagram_shares']} link")
    lines.append("")
    lines += explain_lines

    # ---- Tính hợp lệ
    lines += ["## Kiểm tra tính hợp lệ của phép đo", ""]
    problems = [(m, validity(m)) for m in metrics]
    bad = [(m, p) for m, p in problems if p]
    if not bad:
        lines.append(f"Cả {len(metrics)} lần chạy đều hợp lệ: k6 không bão hòa CPU, không có steal đáng kể, đạt "
                     "tốc độ đến yêu cầu, không có 409 giả tạo, không checkpoint giữa lần đo.")
    else:
        lines += ["| Lần chạy | Vấn đề |", "|---|---|"]
        lines += [f"| `{m['run']}` | {'; '.join(p)} |" for m, p in bad]
    lines.append("")

    by_workload = defaultdict(list)
    for m in usable:
        by_workload[m["workload"]].append(m)

    for workload in sorted(by_workload):
        runs = by_workload[workload]
        lines += [f"## {workload_name(workload)}", ""]

        capacity = [m for m in runs if m["mode"] == "capacity"]
        if capacity:
            slo = capacity[0]["slo_p95"]
            lines += [f"### Sức chứa: throughput tối đa còn giữ p95 ≤ {slo:.0f} ms, lỗi < 1%", ""]
            lines += ["| Cấu hình | Tốc độ tối đa đạt SLO (req/s) | Số lần lặp |", "|---|---|---|"]
            for cfg in configs:
                values = [m["capacity"] for m in capacity if m["config"] == cfg]
                if values:
                    lines.append(f"| {cfg} | {fmt(spread(values), 0)} | {len(values)} |")
            lines.append("")
            lines += ["Từng bậc tải (lần lặp đầu):", "",
                      "| Cấu hình | Mục tiêu | Đạt | p95 (ms) | p99 (ms) | Lỗi | CPU app | CPU PostgreSQL |",
                      "|---|---|---|---|---|---|---|---|"]
            for cfg in configs:
                first = next((m for m in sorted(capacity, key=lambda m: m["rep"]) if m["config"] == cfg), None)
                for s in (first or {}).get("steps", []):
                    mark = "" if step_passes(s, slo) else " ✗"
                    lines.append(f"| {cfg} | {s['target']}{mark} | {s['achieved']:.0f} | {fmt(s['p95'])} | "
                                 f"{fmt(s['p99'])} | {100 * s['err']:.2f}% | {fmt(s.get('cpu_app'), 2)} | "
                                 f"{fmt(s.get('cpu_db'), 2)} |")
            lines.append("")
            if plt:
                lines += [f"![Sức chứa {workload}](charts/{chart_capacity(plt, charts_dir, workload, capacity, configs, slo)})", ""]

        fixed = [m for m in runs if m["mode"] in ("fixed", "closed")]
        if fixed:
            groups = defaultdict(list)
            for m in fixed:
                groups[(m["config"], m["level"])].append(m)
            closed = fixed[0]["mode"] == "closed"
            title = "Mô hình tải đóng (số VU cố định, không nghỉ)" if closed else "Độ trễ ở tốc độ đến cố định"
            lines += [f"### {title}", "", "Trung vị (min–max) qua các lần lặp, chỉ tính pha đo.", ""]
            head = "VU" if closed else "Tốc độ đến"
            # Cột Nginx chỉ khi phiên có cấu hình chạy sau Nginx (B4); CPU app là tổng các instance
            with_lb = any(m.get("cpu_lb") for m in fixed)
            lb_head, lb_sep = (" CPU Nginx |", "---|") if with_lb else ("", "")
            lines += [f"| Cấu hình | {head} | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi | "
                      f"CPU app | CPU PostgreSQL | CPU Redis |{lb_head} CPU k6 | Server trung bình (ms) | SQL/request | "
                      "Khối TOAST/request | Trúng cache | 304 |",
                      "|---|---|---|---|---|---|---|---|---|---|" + lb_sep + "---|---|---|---|---|---|"]
            for (cfg, level) in sorted(groups, key=lambda k: (configs.index(k[0]), level_key(k[1]))):
                ms = groups[(cfg, level)]
                g = lambda key: spread([m.get(key) for m in ms])   # noqa: E731
                lb_cell = f" {fmt(g('cpu_lb'), 2)} |" if with_lb else ""
                lines.append(
                    f"| {cfg} | {level} | {fmt(g('rps'), 0)} | {fmt(g('p50'))} | {fmt(g('p95'))} | {fmt(g('p99'))} | "
                    f"{fmt(spread([100 * m['err'] for m in ms]), 2, '%')} | {fmt(g('cpu_app'), 2)} | "
                    f"{fmt(g('cpu_db'), 2)} | {fmt(g('cpu_cache'), 2)} |{lb_cell} {fmt(g('cpu_loadgen'), 2)} | "
                    f"{fmt(g('srv_mean'), 2)} | {fmt(g('sql_per_req'), 2)} | {fmt(g('toast_per_req'), 1)} | "
                    f"{hit_ratio(ms)} | {fmt(g('share_304'), 1, '%')} |")
            lines.append("")
            lines += ["Phía server (trung vị qua các lần lặp). Transaction CSDL tính cả câu lệnh chạy autocommit, "
                      "mỗi câu như vậy là một transaction riêng ở PostgreSQL:", "",
                      f"| Cấu hình | {head} | p95 server (ms) | Kết nối CSDL đang dùng | Chờ kết nối (max) | "
                      "Luồng Tomcat bận (tb/max) | GC (ms/giây) | Transaction CSDL/request | Khối CSDL/request |",
                      "|---|---|---|---|---|---|---|---|---|"]
            for (cfg, level) in sorted(groups, key=lambda k: (configs.index(k[0]), level_key(k[1]))):
                ms = groups[(cfg, level)]
                med = lambda key: (spread([m.get(key) for m in ms]) or (None,))[0]   # noqa: E731
                busy = f"{fmt(med('tomcat_busy'))}/{fmt(med('tomcat_busy_max'), 0)}"
                lines.append(f"| {cfg} | {level} | {fmt(med('srv_p95'))} | {fmt(med('hikari_active'))} | "
                             f"{fmt(med('hikari_pending_max'), 0)} | {busy} | {fmt(med('gc_ms_per_s'), 2)} | "
                             f"{fmt(med('commits_per_req'), 2)} | {fmt(med('blocks_per_req'), 1)} |")
            lines.append("")

            # p95 theo thao tác ở mức cao nhất mà mọi cấu hình còn phục vụ kịp và giữ SLO (trung vị qua các lần lặp).
            # Ở mức quá tải, mọi thao tác chỉ còn thời gian xếp hàng như nhau (phiên b3, 700 req/s) nên không so được.
            # Mô hình đóng (W1) không có SLO theo tốc độ đến: giữ mức giữa như trước.
            levels = sorted({m["level"] for m in fixed}, key=level_key)
            if closed:
                ref_level, ref_note = levels[len(levels) // 2], ""
            else:
                ref_level, ref_note = levels[0], "mức thấp nhất, không mức nào mọi cấu hình đều giữ SLO"
                for level in reversed(levels):
                    if all(level_passes(ms) for (c, lv), ms in groups.items() if lv == level):
                        ref_level, ref_note = level, "mức cao nhất mà mọi cấu hình còn giữ SLO"
                        break
            per_config = {}
            for cfg in configs:
                ms = groups.get((cfg, ref_level), [])
                ops = sorted({op for m in ms for op in m["ops"]})
                per_config[cfg] = {op: (spread([m["ops"].get(op, {}).get("p95") for m in ms]) or (None,))[0]
                                   for op in ops}
            # Chỉ các cấu hình có chạy kịch bản này ở mức đó (W7 chỉ chạy ở một cấu hình)
            shown = [c for c in configs if per_config.get(c)]
            ops = sorted({op for d in per_config.values() for op in d},
                         key=lambda op: -(per_config.get(shown[0], {}).get(op) or 0))
            if ops:
                note = "" if closed or len(levels) == 1 else f", {ref_note}"
                lines += [f"p95 theo thao tác ở mức {ref_level} (ms, trung vị{note}):", "",
                          "| Thao tác | " + " | ".join(shown) + " |", "|---|" + "---|" * len(shown)]
                for op in ops:
                    lines.append(f"| {op} | " + " | ".join(fmt(per_config[c].get(op)) for c in shown) + " |")
                lines.append("")
            if plt:
                if not closed:
                    lines.append(f"![p95 {workload}](charts/{chart_fixed(plt, charts_dir, workload, groups, configs, 100.0)})")
                lines.append(f"![CPU {workload}](charts/{chart_cpu(plt, charts_dir, workload, groups, configs)})")
                if ops:
                    lines.append(f"![Thao tác {workload}](charts/{chart_ops(plt, charts_dir, workload, ref_level, per_config, configs)})")
                lines.append("")

            # Câu SQL tốn thời gian nhất của một lần chạy tiêu biểu
            sample_cfg = shown[0] if shown else configs[0]
            sample = next((m for m in sorted(groups.get((sample_cfg, ref_level), []), key=lambda m: m["rep"])), None)
            if sample and sample["top_sql"] and sample["total_requests"]:
                lines += [f"Câu SQL tốn thời gian nhất (`{sample['run']}`):", "",
                          "| Lần gọi/request | Trung bình (ms) | % thời gian CSDL | Câu lệnh |", "|---|---|---|---|"]
                total_ms = sum(num(s["total_exec_ms"]) for s in sample["top_sql"]) or 1
                for s in sample["top_sql"][:6]:
                    # Rút gọn danh sách cột của SELECT để thấy bảng và điều kiện WHERE
                    query = re.sub(r"^select .+? from ", "select … from ", s["query"], flags=re.I)
                    query = query if len(query) <= 140 else query[:137] + "..."
                    lines.append(f"| {num(s['calls']) / sample['total_requests']:.3f} | {num(s['mean_exec_ms']):.2f} | "
                                 f"{100 * num(s['total_exec_ms']) / total_ms:.0f}% | `{query}` |")
                lines.append("")

    incident_runs = [m for m in usable if m.get("incident") in RESTARTS]
    if incident_runs:
        lines += incident_section(session, incident_runs, plt, charts_dir)

    storm_runs = [m for m in usable if m.get("storm")]
    if storm_runs:
        lines += storm_section(storm_runs, configs, plt, charts_dir)

    export_runs = [m for m in usable if m.get("exports")]
    if export_runs:
        lines += export_section(export_runs, configs, plt, charts_dir)

    collab_runs = [m for m in usable if m.get("collab")]
    if collab_runs:
        lines += collab_section(collab_runs, configs, plt, charts_dir)

    storage_runs = [m for m in usable if m.get("storage")]
    if storage_runs:
        lines += storage_section(session, storage_runs, configs, plt, charts_dir)

    profiled = [m for m in metrics if m["profiled"]]
    if profiled:
        lines += ["## Flame graph CPU", "", "Lấy ở giữa pha đo, lần chạy riêng không tính vào số liệu ở trên.", ""]
        for m in profiled:
            event_file = session / m["run"] / "flame-event.txt"
            event = event_file.read_text().strip() if event_file.exists() else "?"
            lines.append(f"- `{m['run']}`: [flame.html]({m['run']}/flame.html) (sự kiện `{event}`)")
        lines.append("")

    report = session / "report.md"
    report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return report


def explain_tables(session: Path) -> list[str]:
    """Tóm tắt EXPLAIN (ANALYZE, BUFFERS) của từng cấu hình (bench/kaggle/explain.sh), nếu phiên có chạy."""
    files = sorted(session.glob("explain-*.tsv"))
    if not files:
        return []
    lines = ["## Kế hoạch thực thi (EXPLAIN ANALYZE, BUFFERS)", "",
             "Mỗi câu chạy 3 lần, giữ lần cuối (cache đã ấm). Kế hoạch đầy đủ trong `explain-<cấu hình>.txt`.", "",
             "| Cấu hình | Câu truy vấn | Thời gian (ms) | Khối đọc từ bộ đệm | Khối đọc từ đĩa | Dòng trả về | Nút gốc / quét đầu tiên |",
             "|---|---|---|---|---|---|---|"]
    for f in files:
        cfg = f.stem.removeprefix("explain-")
        with f.open(encoding="utf-8") as fh:
            for row in csv.DictReader(fh, delimiter="\t"):
                lines.append(f"| {cfg} | {row['query']} | {row['execution_ms']} | {row['shared_hit']} | "
                             f"{row['shared_read']} | {row['rows']} | {row['top_node']} |")
    lines.append("")
    return lines


def write_summary_csv(session: Path, metrics: list[dict]) -> Path:
    fields = ["run", "config", "git_sha", "workload", "mode", "level", "rep", "status", "profiled", "count", "rps",
              "capacity", "p50", "p95", "p99", "avg", "err", "r304", "share_304", "r409", "r4xx", "r5xx", "rnone", "conflicts",
              "fallbacks", "dropped", "instances", "incident", "cpu_app", "cpu_db", "cpu_cache", "cpu_lb", "cpu_loadgen",
              "loadgen_max", "steal", "sut_busy",
              "srv_mean", "srv_p95", "hikari_active", "hikari_pending_max", "tomcat_busy", "tomcat_busy_max",
              "gc_ms_per_s", "heap_max_mb", "hit_l1", "hit_l2", "hit_token", "sql_per_req", "commits_per_req", "blocks_per_req", "toast_per_req",
              "db_ms_per_req", "checkpoints", "cpu_app_drift", "l2_errors",
              "w5_p95_before", "w5_p95_during", "w5_p95_after", "w5_increase", "w5_rush_ok", "w5_checked_per_victim",
              "w5_hash_rejected", "w5_hash_active_max", "w5_slot_before", "w5_slot_during", "w5_slot_increase",
              "w5_sut_busy_during",
              "w6_p95_before", "w6_p95_during", "w6_p95_after", "w6_increase", "w6_slot_increase", "w6_done",
              "w6_requested", "w6_duration_p50", "w6_duration_p95", "w6_duration_max", "w6_queued_max", "w6_render_p50",
              "w6_retried_jobs", "w6_jobs_per_min", "w6_cpu_worker", "w6_tomcat_busy_max",
              "st_versions", "st_contents", "st_growth_mb", "st_toast_mb", "st_bytes_per_version",
              "wh_diagrams", "wh_failed", "wh_versions", "wh_backups", "wh_duration_s",
              "w4_mode", "w4_edits_per_s", "w4_failed", "w4_skipped", "w4_conflict_rate", "w4_sent_per_edit",
              "w4_received_per_edit", "w4_edit_p95", "w4_prop_p50", "w4_prop_p95", "w4_prop_p99"]
    path = session / "summary.csv"
    with path.open("w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=fields, extrasaction="ignore")
        writer.writeheader()
        for m in sorted(metrics, key=lambda m: m["run"]):
            writer.writerow({k: (f"{v:.4g}" if isinstance(v, float) else v) for k, v in m.items() if k in fields})
    return path


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("session", type=Path, help="thư mục phiên đo (chứa các thư mục lần chạy)")
    args = parser.parse_args()
    session = args.session.resolve()
    runs = [Run(d) for d in sorted(session.iterdir()) if (d / "meta.json").exists()]
    if not runs:
        print(f"không có lần chạy nào trong {session}", file=sys.stderr)
        return 1
    metrics = [run_metrics(r) for r in runs]
    manifests = {r.meta.get("dataset_manifest_sha256") for r in runs} - {None}
    if len(manifests) > 1:
        print("CẢNH BÁO: các lần chạy dùng dữ liệu khác nhau", file=sys.stderr)
    report = write_report(session, metrics)
    summary = write_summary_csv(session, metrics)
    print(f"đã ghi {report} và {summary}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
