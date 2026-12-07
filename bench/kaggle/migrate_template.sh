#!/usr/bin/env bash
# Một CSDL mẫu thứ hai cho một jar có migration mới hơn CSDL mẫu chung ($DB_TEMPLATE, do cấu hình đầu tiên tạo):
# chép CSDL mẫu, khởi động jar một lần để Flyway chạy các migration còn thiếu, dọn bảng, rồi khóa thành template.
# Nhờ vậy migration chạy một lần mỗi phiên thay vì ở mỗi lần đo (V7 của B7 viết lại bảng phiên bản: khoảng một phút
# trên dữ liệu chuẩn, gần hết thời gian chờ app khởi động), và thời gian của nó được ghi lại.
#
#   bash bench/kaggle/migrate_template.sh <app.jar> <tên CSDL mẫu mới> <file báo cáo>
#
# Báo cáo: dòng Flyway (migration nào, mất bao lâu), thời gian khởi động, kích thước từng bảng trước và sau.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

jar=${1:?"cách dùng: migrate_template.sh <app.jar> <tên CSDL mẫu mới> <file báo cáo>"}
name=${2:?}
report=${3:?}
[ -f "$jar" ] || die "không thấy $jar"

sizes() {  # sizes <CSDL>: tên bảng, tổng byte (gồm TOAST và index), một dòng mỗi bảng
  pg_admin -d "$1" -At -F ' ' -c "SELECT c.relname, pg_total_relation_size(c.oid) FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relkind = 'r' ORDER BY 2 DESC"
}

log "Tạo $name từ $DB_TEMPLATE cho $jar"
pg_admin -d postgres -c "ALTER DATABASE $name IS_TEMPLATE false ALLOW_CONNECTIONS true" 2>/dev/null || true
pg_admin -d postgres -c "DROP DATABASE IF EXISTS $name WITH (FORCE)"
pg_admin -d postgres -c "CREATE DATABASE $name TEMPLATE $DB_TEMPLATE OWNER $DB_USER STRATEGY FILE_COPY"
before=$(sizes "$name")

logdir=$(mktemp -d)
started=$(date +%s.%N)
start_app "$jar" "$name" "$logdir"
ready=$(date +%s.%N)
stop_app
grep -q "Successfully applied\|Schema .* is up to date" "$logdir/app.log" || { tail -n 40 "$logdir/app.log"; die "Flyway không chạy?"; }

pg_admin -d "$name" -c "VACUUM (ANALYZE, FREEZE)"
after=$(sizes "$name")
{
  echo "# CSDL mẫu $name: $DB_TEMPLATE + migration của $(cat "$(dirname "$jar")/git-sha" 2>/dev/null || echo '?')"
  grep -E "Migrating schema|Successfully applied|is up to date" "$logdir/app.log" | sed -E 's/^.*(Migrating|Successfully|Schema)/\1/'
  awk -v a="$started" -v b="$ready" 'BEGIN { printf "app sẵn sàng sau %.1f s (gồm migration)\n", b - a }'
  echo "## kích thước trước (byte)"
  echo "$before"
  echo "## kích thước sau (byte)"
  echo "$after"
} > "$report"
rm -rf "$logdir"

pg_admin -d postgres -c "ALTER DATABASE $name IS_TEMPLATE true ALLOW_CONNECTIONS false"
pg_admin -d postgres -c "CHECKPOINT"
log "CSDL mẫu $name sẵn sàng ($(pg_admin -d postgres -At -c "SELECT pg_size_pretty(pg_database_size('$name'))"))"
