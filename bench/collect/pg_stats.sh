#!/usr/bin/env bash
# Số liệu phía PostgreSQL của một lần chạy.
#
#   bash bench/collect/pg_stats.sh reset          đưa thống kê về 0 ngay trước khi k6 chạy
#   bash bench/collect/pg_stats.sh sizes <file>   kích thước từng bảng lúc này (trước khi k6 chạy, để tính phần tăng)
#   bash bench/collect/pg_stats.sh dump <thư mục>  xuất CSV sau khi app đã dừng (backend đã đẩy hết thống kê)
#
# Xuất: pg_stat_statements (câu lệnh tốn thời gian nhất), pg_stat_database, pg_stat_user_tables,
# pg_statio_user_tables (gồm khối TOAST, nơi chứa cột data lớn), pg_stat_bgwriter, kích thước bảng; với W6 (B6) thêm
# từng job xuất: định dạng, trạng thái, số lần thử, thời gian chờ trong hàng đợi và thời gian vẽ theo đồng hồ của CSDL.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/../kaggle/env.sh"

# Kích thước từng bảng: tổng (heap, TOAST, index), heap, TOAST. B7 so phần tăng của bảng phiên bản và bảng nội dung
TABLE_SIZES="SELECT c.relname, pg_total_relation_size(c.oid) AS total_bytes, pg_relation_size(c.oid) AS heap_bytes, COALESCE(pg_total_relation_size(c.reltoastrelid), 0) AS toast_bytes FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relkind = 'r' ORDER BY 2 DESC"

action=${1:?"cách dùng: pg_stats.sh reset | sizes <file> | dump <thư mục>"}
case "$action" in
  reset)
    pg_admin -d postgres -c "SELECT pg_stat_statements_reset()" -c "SELECT pg_stat_reset_shared('bgwriter')" > /dev/null
    pg_admin -d "$DB_RUN" -c "SELECT pg_stat_reset()" > /dev/null
    ;;
  sizes)
    out=${2:?"thiếu file"}
    pg_bench -d "$DB_RUN" -c "\copy ($TABLE_SIZES) TO '$out' CSV HEADER"
    ;;
  dump)
    out=${2:?"thiếu thư mục"}
    mkdir -p "$out"
    pg_bench -d postgres << EOF
\\copy (SELECT queryid, calls, round(total_exec_time::numeric, 3) AS total_exec_ms, round(mean_exec_time::numeric, 4) AS mean_exec_ms, rows, shared_blks_hit, shared_blks_read, shared_blks_dirtied, shared_blks_written, temp_blks_written, round(blk_read_time::numeric, 3) AS blk_read_ms, wal_bytes, regexp_replace(query, '\s+', ' ', 'g') AS query FROM pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname = '$DB_RUN') ORDER BY total_exec_time DESC) TO '$out/pg_stat_statements.csv' CSV HEADER
\\copy (SELECT checkpoints_timed, checkpoints_req, buffers_checkpoint, buffers_clean, buffers_backend, buffers_alloc FROM pg_stat_bgwriter) TO '$out/pg_stat_bgwriter.csv' CSV HEADER
\\copy (SELECT xact_commit, xact_rollback, blks_read, blks_hit, tup_returned, tup_fetched, tup_inserted, tup_updated, tup_deleted, temp_bytes, deadlocks, round(blk_read_time::numeric, 3) AS blk_read_ms, round(active_time::numeric, 3) AS active_ms FROM pg_stat_database WHERE datname = '$DB_RUN') TO '$out/pg_stat_database.csv' CSV HEADER
EOF
    pg_bench -d "$DB_RUN" << EOF
\\copy (SELECT relname, seq_scan, seq_tup_read, idx_scan, idx_tup_fetch, n_tup_ins, n_tup_upd, n_tup_hot_upd, n_tup_del, n_live_tup, n_dead_tup, autovacuum_count, autoanalyze_count FROM pg_stat_user_tables ORDER BY relname) TO '$out/pg_stat_user_tables.csv' CSV HEADER
\\copy (SELECT relname, heap_blks_read, heap_blks_hit, idx_blks_read, idx_blks_hit, toast_blks_read, toast_blks_hit, tidx_blks_read, tidx_blks_hit FROM pg_statio_user_tables ORDER BY relname) TO '$out/pg_statio_user_tables.csv' CSV HEADER
\\copy ($TABLE_SIZES) TO '$out/pg_table_sizes.csv' CSV HEADER
EOF
    # Bảng có từ B6; CSDL của bản dựng cũ hơn không có thì bỏ qua
    if [ "$(pg_bench -d "$DB_RUN" -At -c "SELECT to_regclass('public.export_jobs') IS NOT NULL")" = t ]; then
      pg_bench -d "$DB_RUN" << EOF
\\copy (SELECT id, format, status, attempts, octet_length(source_data::text) AS source_bytes, octet_length(result) AS result_bytes, extract(epoch FROM created_at) AS created_s, extract(epoch FROM started_at - created_at) AS queued_s, extract(epoch FROM finished_at - started_at) AS render_s, extract(epoch FROM finished_at - created_at) AS total_s, error FROM export_jobs ORDER BY created_at) TO '$out/export_jobs.csv' CSV HEADER
EOF
    fi
    ;;
  *)
    die "hành động không hợp lệ: $action"
    ;;
esac
