#!/usr/bin/env bash
# Chạy một ma trận đo trọn vẹn trong một phiên: ghi cấu hình máy, build jar từng cấu hình, tạo CSDL mẫu,
# chạy mọi phép đo (lặp REPS lần, xen kẽ các cấu hình trong mỗi vòng), cuối cùng tổng hợp báo cáo.
#
#   bash bench/kaggle/run_matrix.sh [b12|b3|b4|b4r|b5|b6|b6r|b7|b8|final|tune|m0|quick]
#
# b12    C0 (v2.0-m0), C1 (B1, tag v2.1-b1), C2 (B2, cache Caffeine), C3 (B2, Caffeine + Redis): W1, W2, W3 và
#        EXPLAIN của C0, C1; mỗi phép đo 3 lần, khoảng 6,5-7 giờ trên Kaggle (REPS=2: 4,7 giờ ở phiên 20261126)
# b3     phần đóng góp của B3 (cache token chia sẻ) trên nền B2, cùng một jar bật/tắt bằng cờ: C2, C3 không có cache
#        token; C2b3, C3b3 có; W2 400 và 700 req/s (dưới mức k6 thành nút thắt, khoảng 850 req/s trên 1 vCPU) và
#        sức chứa, mỗi phép đo 2 lần, khoảng 3,5 giờ. Cũng là lần đo lại C2, C3 sau bản sửa cache (phiên b12)
# b4     mở rộng ngang (B4): C3 (một app nghe thẳng) so với C4x1, C4x2, C4x3 (1, 2, 3 instance sau Nginx), cùng jar,
#        cùng 3 CPU, cùng tổng heap (JVM_HEAP chia đều) và tổng số kết nối CSDL (POOL_TOTAL, 12 = 1×12 = 2×6 = 3×4);
#        W2 400, 700 req/s và sức chứa; W7 (kill -9 một instance) và W7r (khởi động lại cuốn chiếu) chỉ ở C4x3. Mỗi
#        phép đo 2 lần, khoảng 4,5 giờ (phiên 20261128-050730-b4: 3,7 giờ)
# b4r    đo lại B4 sau ba sửa đổi phiên b4 cho thấy cần (ADR-0006): Nginx giữ body trong bộ nhớ, khởi động lại cuốn chiếu
#        chờ JVM ấm (ROLL_SETTLE), heap riêng cho mỗi instance. C3, C4x1 như b4; C4x3 giữ heap chia đều (682 MB) như
#        b4, C4x3h mỗi instance 2 GB như khi mỗi instance có máy riêng. W2 400 req/s và sức chứa; W7 ở C4x3h; W7r ở cả
#        C4x3 và C4x3h. Mỗi phép đo 2 lần, khoảng 3,5-4 giờ
# b5     bảo vệ phần đăng nhập (B5): W5 = W2 400 req/s cộng bão đăng nhập 100 lần/giây trong 60 giây giữa pha đo.
#        Một instance sau Nginx ở mọi cấu hình (bulkhead là của một JVM: nhiều instance trên cùng máy thì số phép băm
#        cùng lúc nhân lên, ADR-0007). C4x1: cờ B5 tắt (không giới hạn tần suất, không bulkhead); C5: giới hạn thật,
#        bulkhead mặc định (một nửa số CPU JVM thấy: 1 trên 3 CPU của hệ thống được đo); C5n2: bulkhead 2 (số CPU - 1,
#        công thức của kế hoạch). Thêm W2 400 req/s ở C4x1 và C5 để thấy chi phí của B5 khi không có bão. Mỗi phép đo
#        2 lần, khoảng 1,5 giờ
# b6     xuất sơ đồ qua hàng đợi và worker riêng (B6): W6 = W2 400 req/s cộng 30 yêu cầu xuất PNG sơ đồ lớn rải trong
#        10 giây từ giây 60 của pha đo. Một instance sau Nginx ở mọi cấu hình. C6s: vẽ ngay trong request (bản đồng
#        bộ, cách làm khi chưa có hàng đợi); C6: hàng đợi, 1 worker; C6w2: 2 worker (competing consumers). Worker chạy
#        với nice 10 trên cùng CPU của hệ thống được đo. W6k ở C6w2: giết worker 1 giữa đợt xuất, mọi job vẫn phải
#        xong. Mỗi phép đo 2 lần, khoảng 1,5 giờ
# b6r    đo lại B6 với worker hạ ưu tiên bằng SCHED_IDLE thay vì nice 10 (phiên b6: nice 10 vẫn làm p95 của API trong đợt
#        xuất tăng 64% với 1 worker, 100% với 2). Cùng W6 như b6. C6: 1 worker nice 10 (mốc trong cùng phiên); C6i:
#        1 worker SCHED_IDLE; C6w2i: 2 worker SCHED_IDLE. Mỗi phép đo 2 lần, khoảng 1 giờ
# b7     lưu phiên bản theo nội dung (B7, ADR-0009): C6 (v2.6.1, mỗi phiên bản một bản sao data) so với C7 (khử trùng
#        lặp theo hash, nén pglz như trước) và C7z (như C7, CSDL nén giá trị mới bằng LZ4: ALTER DATABASE ... SET
#        default_toast_compression). WH sinh lịch sử 1.000 sơ đồ × 50 vòng sửa 2% rồi lưu, khôi phục sau mỗi 5 vòng
#        (QA-ST1: dung lượng bảng phiên bản), W3 (độ trễ lưu, khôi phục, xem phiên bản trên sơ đồ lớn), W2 400 req/s ở
#        C6, C7 (không chậm đi ở kịch bản chính). CSDL mẫu của C7, C7z chạy migration V7 một lần (migrate_template.sh,
#        thời gian ghi ở template-C7.txt). Mỗi phép đo 2 lần, khoảng 2,5 giờ
# b8     cộng tác theo thao tác (B8, ADR-0010): W4 = 20 và 50 người cùng sửa một sơ đồ cỡ M, mỗi người một node,
#        trung bình 1 lần/giây. C7 (v2.7.1): cách trước B8, đọc rồi PUT cả sơ đồ, 409 thì đọc lại và thử lại
#        (COLLAB_MODE=put); C8: PATCH một thao tác, thay đổi của người khác tới qua WebSocket STOMP; C8x3: như C8 qua
#        3 instance sau Nginx, sự kiện đi qua Redis pub/sub giữa các instance. Thêm W2 400 req/s ở C7, C8 (hạ tầng
#        cộng tác không làm chậm kịch bản chính). Mỗi phép đo 2 lần, khoảng 2 giờ
# final  lượt tổng kết C0 so với C-final (v2.8.1): W1-W3 trên C0 và Cf (một instance), W7, W7r và W4 trên Cf3h
#        (ba instance, heap 2 GB mỗi instance). W4 kiểm tra thứ tự sự kiện đã sửa; W7r kiểm tra khởi động cuốn chiếu
#        sau khi JVM ấm. Giữ 12 kết nối CSDL tổng thể. Mỗi phép đo 2 lần, khoảng 4-5 giờ
# tune   tinh chỉnh runtime của B1, mỗi lần một biến: pool Hikari 10 (mặc định) / 20, virtual threads; W2
#
# Warm-up 180 giây từ b3 trở đi: phiên b12 (60 giây) cho thấy JIT còn chạy suốt phút đầu của pha đo (CPU app ở
# phần ba đầu cao hơn phần ba cuối 30-90%); b12 và m0 giữ 60 giây để chạy lại so được với phiên đã có. Từ b4, tốc độ
# cố định tăng dần trong 90 giây đầu warm-up (WARMUP_RAMP): phiên b3 cho thấy JVM nguội nhận ngay 700 req/s thì quá
# tải suốt 3-4 phút đầu, nên cả lần chạy hỏng dù hệ thống đã ấm chịu được mức đó.
# m0     cấu hình C0 (hiện trạng), kịch bản W1-W3, mỗi phép đo 3 lần: khoảng 3-4 giờ trên Kaggle
# quick  chạy thử vài phút với dữ liệu nhỏ, để kiểm tra môi trường (gồm Redis, EXPLAIN) trước khi chạy thật
#
# Mỗi cấu hình là một git ref (REF_<cấu hình>) cộng tham số cho app (ARGS_<cấu hình>), số instance sau Nginx
# (INSTANCES_<cấu hình>, 0 = một app nghe thẳng), heap mỗi instance (HEAP_<cấu hình>: split = chia đều JVM_HEAP,
# hoặc một kích thước như 2g), số worker xuất sơ đồ (WORKERS_<cấu hình>, B6) và cách hạ ưu tiên của chúng
# (WORKER_SCHED_<cấu hình>: nice | idle, xem env.sh) và cấu hình của CSDL cho lần chạy (DB_SETTINGS_<cấu hình>: các cặp
# tên=giá_trị cách nhau bằng dấu cách, áp bằng ALTER DATABASE trước khi app khởi động); các biến này ghi đè giá trị
# mặc định của ma trận. Cùng một ref chỉ build một lần (C2, C3 dùng chung một file jar, khác chế độ cache).
# MIGRATE_TEMPLATES=1 (mặc định ở b7): jar khác jar của cấu hình đầu tiên có CSDL mẫu riêng đã chạy migration của nó,
# thay vì chạy migration ở đầu mỗi lần đo.
# Một dòng của PLAN có thể kèm ONLY=<cấu hình>[,<cấu hình>...]: chỉ chạy ở các cấu hình đó (W7 chỉ có nghĩa khi có
# nhiều instance).
# Biến môi trường khác: REPS, SCALE, WARMUP, MEASURE, RESULTS_DIR.
# Kết quả: $RESULTS_DIR/<thời điểm>-<ma trận>/ gồm env.txt, configs.txt, manifest.json, mỗi lần chạy một thư mục,
# explain-*.txt|tsv, report.md.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

matrix=${1:-b12}
declare -A DEFAULT_REF=() DEFAULT_ARGS=() DEFAULT_INSTANCES=() DEFAULT_HEAP=() DEFAULT_WORKERS=()
declare -A DEFAULT_WORKER_SCHED=() DEFAULT_DB_SETTINGS=()
EXPLAIN=()
case "$matrix" in
  b12)
    CONFIGS=(C0 C1 C2 C3)
    DEFAULT_REF=([C0]=v2.0-m0 [C1]=v2.1-b1 [C2]=HEAD [C3]=HEAD)
    DEFAULT_ARGS=([C2]="--diagramio.cache.mode=local" [C3]="--diagramio.cache.mode=two-level")
    EXPLAIN=(C0 C1)
    : "${REPS:=3}" "${SCALE:=1.0}" "${WARMUP:=60}" "${MEASURE:=180}"
    # workload mode level [biến môi trường riêng cho lần chạy]. Bậc W3 là 20 req/s để vừa thời gian khi cache
    # nâng sức chứa lên nhiều lần; W2 giữ bậc 100 như M0.
    PLAN=(
      "w1 closed 50"
      "w2 fixed 200"
      "w2 fixed 400"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000"
      "w3 fixed 20 MAX_VUS=200"
      "w3 capacity auto RATE_START=10 RATE_STEP=20 RATE_MAX=600 MAX_VUS=300"
    )
    PROFILE_PLAN=("w2 fixed 400" "w3 fixed 20 MAX_VUS=200")
    ;;
  b3)
    CONFIGS=(C2 C2b3 C3 C3b3)
    DEFAULT_ARGS=([C2]="--diagramio.cache.mode=local --diagramio.cache.share-tokens=false"
                  [C2b3]="--diagramio.cache.mode=local"
                  [C3]="--diagramio.cache.mode=two-level --diagramio.cache.share-tokens=false"
                  [C3b3]="--diagramio.cache.mode=two-level")
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    PLAN=(
      "w2 fixed 400"
      "w2 fixed 700"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000"
    )
    PROFILE_PLAN=("w2 fixed 400")
    ;;
  b4)
    # Mọi cấu hình: hai tầng cache và cache token (mặc định). C3 dùng cả POOL_TOTAL kết nối như C4x1, để chênh lệch
    # giữa hai cấu hình chỉ còn là Nginx
    CONFIGS=(C3 C4x1 C4x2 C4x3)
    DEFAULT_ARGS=([C3]="--diagramio.cache.mode=two-level --spring.datasource.hikari.maximum-pool-size=$POOL_TOTAL"
                  [C4x1]="--diagramio.cache.mode=two-level" [C4x2]="--diagramio.cache.mode=two-level"
                  [C4x3]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([C4x1]=1 [C4x2]=2 [C4x3]=3)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    # W7: kill -9 instance 1 ở giây 60 của pha đo, bật lại ở giây 120 (kế hoạch, mục W7). W7r: từ giây 50, lần lượt
    # từng instance thôi nhận traffic, tắt êm, khởi động lại; pha đo 300 giây để đủ cho 3 instance
    PLAN=(
      "w2 fixed 400 WARMUP_RAMP=90"
      "w2 fixed 700 WARMUP_RAMP=90"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000"
      "w7 fixed 400 WARMUP_RAMP=90 ONLY=C4x3"
      "w7r fixed 400 WARMUP_RAMP=90 MEASURE=300 ROLL_SETTLE=5 ONLY=C4x3"
    )
    PROFILE_PLAN=()
    ;;
  b4r)
    CONFIGS=(C3 C4x1 C4x3 C4x3h)
    DEFAULT_ARGS=([C3]="--diagramio.cache.mode=two-level --spring.datasource.hikari.maximum-pool-size=$POOL_TOTAL"
                  [C4x1]="--diagramio.cache.mode=two-level" [C4x3]="--diagramio.cache.mode=two-level"
                  [C4x3h]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([C4x1]=1 [C4x3]=3 [C4x3h]=3)
    DEFAULT_HEAP=([C4x3h]=2g)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    # W7r: từ giây 70, mỗi instance thôi nhận traffic, khởi động lại (30-40 giây dưới tải ở phiên b4), rồi chờ 60 giây
    # cho JVM ấm trước instance kế tiếp; pha đo 420 giây để đủ cho 3 instance và còn khoảng một phút sau đó
    PLAN=(
      "w2 fixed 400 WARMUP_RAMP=90"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000"
      "w7 fixed 400 WARMUP_RAMP=90 ONLY=C4x3h"
      "w7r fixed 400 WARMUP_RAMP=90 MEASURE=420 ROLL_SETTLE=60 ONLY=C4x3,C4x3h"
    )
    PROFILE_PLAN=()
    ;;
  b5)
    CONFIGS=(C4x1 C5 C5n2)
    # app-bench.yml nâng giới hạn theo địa chỉ cho mọi cấu hình; C5, C5n2 đặt lại giá trị thật của application.yml
    real_limits="--diagramio.rate-limit.credentials-per-ip.capacity=20 --diagramio.rate-limit.refresh-per-ip.capacity=60"
    DEFAULT_ARGS=([C4x1]="--diagramio.cache.mode=two-level --diagramio.rate-limit.enabled=false --diagramio.auth.hashing.bulkhead=false"
                  [C5]="--diagramio.cache.mode=two-level $real_limits"
                  [C5n2]="--diagramio.cache.mode=two-level $real_limits --diagramio.auth.hashing.max-concurrent=2")
    DEFAULT_INSTANCES=([C4x1]=1 [C5]=1 [C5n2]=1)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    # Bão từ giây 60 tới giây 120 của pha đo: p95 của W2 trước, trong, sau bão mỗi phần 60 giây
    PLAN=(
      "w5 fixed 400 WARMUP_RAMP=90 STORM_RATE=100 STORM_AT=60 STORM_DURATION=60"
      "w2 fixed 400 WARMUP_RAMP=90 ONLY=C4x1,C5"
    )
    PROFILE_PLAN=()
    ;;
  b6)
    CONFIGS=(C6s C6 C6w2)
    DEFAULT_ARGS=([C6s]="--diagramio.cache.mode=two-level --diagramio.export.mode=sync"
                  [C6]="--diagramio.cache.mode=two-level" [C6w2]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([C6s]=1 [C6]=1 [C6w2]=1)
    DEFAULT_WORKERS=([C6]=1 [C6w2]=2)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    # Đợt xuất từ giây 60, các yêu cầu rải trong 10 giây; cửa sổ "trong" kéo 60 giây để gồm cả lúc worker còn vẽ
    PLAN=(
      "w6 fixed 400 WARMUP_RAMP=90 EXPORT_COUNT=30 EXPORT_AT=60 EXPORT_SPREAD=10 EXPORT_WINDOW=60"
      "w6k fixed 400 WARMUP_RAMP=90 EXPORT_COUNT=30 EXPORT_AT=60 EXPORT_SPREAD=10 EXPORT_WINDOW=60 ONLY=C6w2"
    )
    PROFILE_PLAN=()
    ;;
  b6r)
    CONFIGS=(C6 C6i C6w2i)
    DEFAULT_ARGS=([C6]="--diagramio.cache.mode=two-level" [C6i]="--diagramio.cache.mode=two-level"
                  [C6w2i]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([C6]=1 [C6i]=1 [C6w2i]=1)
    DEFAULT_WORKERS=([C6]=1 [C6i]=1 [C6w2i]=2)
    DEFAULT_WORKER_SCHED=([C6]=nice [C6i]=idle [C6w2i]=idle)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    PLAN=("w6 fixed 400 WARMUP_RAMP=90 EXPORT_COUNT=30 EXPORT_AT=60 EXPORT_SPREAD=10 EXPORT_WINDOW=60")
    PROFILE_PLAN=()
    ;;
  b7)
    CONFIGS=(C6 C7 C7z)
    DEFAULT_REF=([C6]=v2.6.1)
    DEFAULT_ARGS=([C6]="--diagramio.cache.mode=two-level" [C7]="--diagramio.cache.mode=two-level"
                  [C7z]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([C6]=1 [C7]=1 [C7z]=1)
    DEFAULT_DB_SETTINGS=([C7z]="default_toast_compression=lz4")
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}" "${MIGRATE_TEMPLATES:=1}"
    # WH chạy tới khi xong việc (vài phút); 60 giây đầu là warm-up của độ trễ, dung lượng tính cả lần chạy
    PLAN=(
      "wh closed 16 WARMUP=60"
      "w3 fixed 20 MAX_VUS=200 WARMUP_RAMP=90"
      "w2 fixed 400 WARMUP_RAMP=90 ONLY=C6,C7"
    )
    PROFILE_PLAN=()
    ;;
  b8)
    CONFIGS=(C7 C8 C8x3)
    DEFAULT_REF=([C7]=v2.7.1)
    DEFAULT_ARGS=([C7]="--diagramio.cache.mode=two-level" [C8]="--diagramio.cache.mode=two-level"
                  [C8x3]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([C7]=1 [C8]=1 [C8x3]=3)
    DEFAULT_HEAP=([C8x3]=2g)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}" "${MIGRATE_TEMPLATES:=1}"
    # C7 không có PATCH: W4 của nó là cách cũ (put). Cùng seed nên mọi cấu hình nhận cùng một lịch sửa
    PLAN=(
      "w4 closed 20 COLLAB_MODE=put ONLY=C7"
      "w4 closed 20 COLLAB_MODE=patch ONLY=C8,C8x3"
      "w4 closed 50 COLLAB_MODE=put ONLY=C7"
      "w4 closed 50 COLLAB_MODE=patch ONLY=C8,C8x3"
      "w2 fixed 400 WARMUP_RAMP=90 ONLY=C7,C8"
    )
    PROFILE_PLAN=()
    ;;
  final)
    CONFIGS=(C0 Cf Cf3h)
    DEFAULT_REF=([C0]=v2.0-m0 [Cf]=v2.8.1 [Cf3h]=v2.8.1)
    DEFAULT_ARGS=([C0]="--spring.datasource.hikari.maximum-pool-size=$POOL_TOTAL"
                  [Cf]="--diagramio.cache.mode=two-level" [Cf3h]="--diagramio.cache.mode=two-level")
    DEFAULT_INSTANCES=([Cf]=1 [Cf3h]=3)
    DEFAULT_HEAP=([Cf3h]=2g)
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}" "${MIGRATE_TEMPLATES:=1}"
    PLAN=(
      "w1 closed 50 ONLY=C0,Cf"
      "w2 fixed 400 WARMUP_RAMP=90 ONLY=C0,Cf"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000 ONLY=C0,Cf"
      "w3 fixed 20 MAX_VUS=200 WARMUP_RAMP=90 ONLY=C0,Cf"
      "w3 capacity auto RATE_START=10 RATE_STEP=20 RATE_MAX=600 MAX_VUS=300 ONLY=C0,Cf"
      "w7 fixed 400 WARMUP_RAMP=90 ONLY=Cf3h"
      "w7r fixed 400 WARMUP_RAMP=90 MEASURE=420 ROLL_SETTLE=60 ONLY=Cf3h"
      "w4 closed 20 COLLAB_MODE=patch ONLY=Cf3h"
      "w4 closed 50 COLLAB_MODE=patch ONLY=Cf3h"
    )
    PROFILE_PLAN=("w2 fixed 400" "w3 fixed 20 MAX_VUS=200")
    ;;
  tune)
    CONFIGS=(C1 C1pool20 C1vt)
    DEFAULT_REF=([C1]=v2.1-b1 [C1pool20]=v2.1-b1 [C1vt]=v2.1-b1)
    DEFAULT_ARGS=([C1pool20]="--spring.datasource.hikari.maximum-pool-size=20"
                  [C1vt]="--spring.threads.virtual.enabled=true")
    : "${REPS:=2}" "${SCALE:=1.0}" "${WARMUP:=180}" "${MEASURE:=180}"
    PLAN=(
      "w2 fixed 400"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000"
    )
    PROFILE_PLAN=()
    ;;
  m0)
    CONFIGS=(C0)
    : "${REPS:=3}" "${SCALE:=1.0}" "${WARMUP:=60}" "${MEASURE:=180}"
    PLAN=(
      "w1 closed 10"
      "w1 closed 50"
      "w1 closed 100"
      "w2 fixed 200"
      "w2 fixed 500"
      "w2 fixed 800"
      "w2 capacity auto RATE_START=100 RATE_STEP=100 RATE_MAX=3000 MAX_VUS=1000"
      "w3 fixed 20 MAX_VUS=200"
      "w3 fixed 50 MAX_VUS=200"
      "w3 capacity auto RATE_START=10 RATE_STEP=10 RATE_MAX=400 MAX_VUS=200"
    )
    # Mỗi kịch bản chính có thêm một lần chạy lấy flame graph, không tính vào số liệu
    PROFILE_PLAN=("w2 fixed 500" "w3 fixed 50 MAX_VUS=200")
    ;;
  quick)
    # Cây làm việc hiện tại ở ba chế độ cache (đường không cache, Caffeine, Redis), cộng hai instance sau Nginx
    # với cả hai kiểu sự cố của W7, cộng một instance sau Nginx với giới hạn thật của B5 cho W5, cộng xuất sơ đồ của
    # B6 ở cả hai cách: hàng đợi với 2 worker (W6, W6k) và vẽ ngay trong request (W6), cộng sinh lịch sử của B7 (WH),
    # cộng W4 của B8 ở cả hai cách: PUT cả sơ đồ (C3) và PATCH qua hai instance (C4x2: sự kiện đi qua Redis)
    CONFIGS=(C1 C2 C3 C4x2 C5 C6 C6s)
    DEFAULT_ARGS=([C1]="--diagramio.cache.mode=none" [C2]="--diagramio.cache.mode=local"
                  [C3]="--diagramio.cache.mode=two-level" [C4x2]="--diagramio.cache.mode=two-level"
                  [C5]="--diagramio.cache.mode=two-level --diagramio.rate-limit.credentials-per-ip.capacity=20 --diagramio.rate-limit.refresh-per-ip.capacity=60"
                  [C6]="--diagramio.cache.mode=two-level --diagramio.export.lease=15s"
                  [C6s]="--diagramio.cache.mode=two-level --diagramio.export.mode=sync")
    DEFAULT_INSTANCES=([C4x2]=2 [C5]=1 [C6]=1 [C6s]=1)
    DEFAULT_WORKERS=([C6]=2)
    DEFAULT_WORKER_SCHED=([C6]=idle)   # kiểm tra luôn chrt --idle (SCHED_IDLE) của b6r trên máy đo
    DEFAULT_HEAP=([C4x2]=768m)   # thử cả nhánh heap cố định cho mỗi instance
    # C6: hạn giữ việc 15 giây (mặc định 60) để job của worker bị giết ở W6k được lấy lại trong pha đo ngắn của quick
    EXPLAIN=(C1)
    : "${REPS:=1}" "${SCALE:=0.02}" "${WARMUP:=10}" "${MEASURE:=20}"
    export PROFILE_SECONDS=${PROFILE_SECONDS:-10}
    PLAN=(
      "w1 closed 5 ONLY=C1,C2,C3"
      "w2 fixed 50 MAX_VUS=100 PRE_VUS=20 WARMUP_RAMP=5"
      "w2 capacity auto RATE_START=20 RATE_STEP=20 RATE_MAX=100 STEP=10 SETTLE=2 MAX_VUS=100 PRE_VUS=20 ONLY=C1,C2,C3"
      "w3 fixed 5 MAX_VUS=10 PRE_VUS=10 ONLY=C1,C2,C3"
      "w7 fixed 50 MAX_VUS=100 PRE_VUS=20 MEASURE=60 ONLY=C4x2"
      "w7r fixed 50 MAX_VUS=100 PRE_VUS=20 MEASURE=90 ROLL_SETTLE=10 ONLY=C4x2"
      "w5 fixed 50 MAX_VUS=100 PRE_VUS=20 MEASURE=40 STORM_RATE=20 STORM_AT=10 STORM_DURATION=20 STORM_VICTIMS=5 STORM_MAX_VUS=60 ONLY=C5"
      "w6 fixed 50 MAX_VUS=100 PRE_VUS=20 MEASURE=60 EXPORT_COUNT=6 EXPORT_AT=10 EXPORT_SPREAD=5 EXPORT_WINDOW=30 EXPORT_TIMEOUT=40 ONLY=C6,C6s"
      "w6k fixed 50 MAX_VUS=100 PRE_VUS=20 MEASURE=60 EXPORT_COUNT=6 EXPORT_AT=10 EXPORT_SPREAD=5 EXPORT_WINDOW=30 EXPORT_TIMEOUT=40 ONLY=C6"
      "wh closed 4 WARMUP=5 HISTORY_DIAGRAMS=50 HISTORY_ROUNDS=6 HISTORY_RESTORE_EVERY=2 ONLY=C1,C3"
      "w4 closed 5 COLLAB_MODE=put ONLY=C3"
      "w4 closed 5 COLLAB_MODE=patch ONLY=C4x2"
    )
    PROFILE_PLAN=("w2 fixed 50 MAX_VUS=100 PRE_VUS=20")
    ;;
  *)
    die "ma trận không có: $matrix (b12 | b3 | b4 | b4r | b5 | b6 | b6r | b7 | b8 | final | tune | m0 | quick)"
    ;;
esac
export WARMUP MEASURE

session="$RESULTS_DIR/$(date -u +%Y%m%d-%H%M%S)-$matrix"
mkdir -p "$session"
log "Phiên đo $session (ma trận $matrix, ${#CONFIGS[@]} cấu hình, $REPS lần lặp, scale $SCALE)"
# Một lệnh in thông tin lỗi không được làm dừng cả phiên (env.txt vẫn có phần còn lại)
bash "$BENCH_DIR/kaggle/env_report.sh" > "$session/env.txt" 2>&1 || log "CẢNH BÁO: env_report.sh báo lỗi, xem env.txt"

declare -A JARS ARGS BUILT CFG_INSTANCES CFG_HEAP CFG_WORKERS CFG_WORKER_SCHED CFG_DB_SETTINGS CFG_TEMPLATE
for cfg in "${CONFIGS[@]}"; do
  ref_var="REF_$cfg"
  args_var="ARGS_$cfg"
  instances_var="INSTANCES_$cfg"
  heap_var="HEAP_$cfg"
  workers_var="WORKERS_$cfg"
  sched_var="WORKER_SCHED_$cfg"
  db_settings_var="DB_SETTINGS_$cfg"
  ref=${!ref_var:-${DEFAULT_REF[$cfg]:-HEAD}}
  ARGS[$cfg]=${!args_var-${DEFAULT_ARGS[$cfg]:-}}
  CFG_INSTANCES[$cfg]=${!instances_var:-${DEFAULT_INSTANCES[$cfg]:-0}}
  CFG_HEAP[$cfg]=${!heap_var:-${DEFAULT_HEAP[$cfg]:-split}}
  CFG_WORKERS[$cfg]=${!workers_var:-${DEFAULT_WORKERS[$cfg]:-0}}
  # Không đặt thì theo WORKER_SCHED của môi trường (mặc định nice, env.sh)
  CFG_WORKER_SCHED[$cfg]=${!sched_var:-${DEFAULT_WORKER_SCHED[$cfg]:-${WORKER_SCHED:-nice}}}
  CFG_DB_SETTINGS[$cfg]=${!db_settings_var-${DEFAULT_DB_SETTINGS[$cfg]:-}}
  if [ "$matrix" = quick ] && [ -z "${!ref_var:-}" ]; then
    ref=WORKTREE
  fi
  if [ -z "${BUILT[$ref]:-}" ]; then
    log "Build $cfg từ $ref"
    BUILT[$ref]=$(bash "$BENCH_DIR/kaggle/build.sh" "$ref")
  fi
  JARS[$cfg]=${BUILT[$ref]}
  # Số instance không phải tham số của app: report.py đọc nó từ meta.json của từng lần chạy
  echo "$cfg $ref $(cat "$(dirname "${JARS[$cfg]}")/git-sha") ${ARGS[$cfg]}" >> "$session/configs.txt"
done

# Schema của CSDL mẫu do cấu hình đầu tiên (mốc cũ nhất) tạo; cấu hình sau có migration mới thì Flyway
# tự chạy thêm khi app khởi động trên bản chép
bash "$BENCH_DIR/kaggle/prepare_data.sh" "${JARS[${CONFIGS[0]}]}" "$SCALE"
cp "$DATASET_DIR/manifest.json" "$DATASET_DIR/db-sizes.txt" "$session/"

# Jar có migration mới hơn (B7: V7 viết lại bảng phiên bản, khoảng một phút): một CSDL mẫu riêng cho mỗi jar, migration
# chạy một lần ở đây thay vì ở đầu mỗi lần đo
if [ "${MIGRATE_TEMPLATES:-0}" = 1 ]; then
  declare -A TEMPLATE_OF_JAR=()
  for cfg in "${CONFIGS[@]}"; do
    jar=${JARS[$cfg]}
    [ "$jar" = "${JARS[${CONFIGS[0]}]}" ] && continue
    if [ -z "${TEMPLATE_OF_JAR[$jar]:-}" ]; then
      TEMPLATE_OF_JAR[$jar]="${DB_TEMPLATE}_${cfg,,}"
      bash "$BENCH_DIR/kaggle/migrate_template.sh" "$jar" "${TEMPLATE_OF_JAR[$jar]}" "$session/template-$cfg.txt"
    fi
    CFG_TEMPLATE[$cfg]=${TEMPLATE_OF_JAR[$jar]}
  done
fi

for cfg in "${EXPLAIN[@]}"; do
  bash "$BENCH_DIR/kaggle/explain.sh" "$cfg" "${JARS[$cfg]}" "$session" \
    || log "CẢNH BÁO: EXPLAIN của $cfg lỗi, chạy tiếp phép đo"
done

# applies <entry> <cfg>: dòng PLAN này có chạy ở cấu hình này không (ONLY=... trong dòng; không có thì mọi cấu hình)
applies() {
  local word only=''
  for word in $1; do
    case "$word" in ONLY=*) only=${word#ONLY=} ;; esac
  done
  [ -z "$only" ] && return 0
  case ",$only," in *",$2,"*) return 0 ;; esac
  return 1
}

run_entry() {  # run_entry <rep> <cfg> <entry> [--profile]
  local rep=$1 cfg=$2 entry=$3 extra=${4:-}
  local workload mode level vars word kept=()
  read -r workload mode level vars <<< "$entry"
  for word in $vars; do
    case "$word" in ONLY=*) ;; *) kept+=("$word") ;; esac
  done
  # shellcheck disable=SC2086 # extra cố ý rỗng hoặc một tham số
  env "${kept[@]}" APP_ARGS="${ARGS[$cfg]}" INSTANCE_HEAP="${CFG_HEAP[$cfg]}" WORKER_SCHED="${CFG_WORKER_SCHED[$cfg]}" \
    DB_SETTINGS="${CFG_DB_SETTINGS[$cfg]}" RUN_TEMPLATE="${CFG_TEMPLATE[$cfg]:-}" \
    bash "$BENCH_DIR/kaggle/run_one.sh" --config "$cfg" --jar "${JARS[$cfg]}" \
    --workload "$workload" --mode "$mode" --level "$level" --rep "$rep" --session "$session" \
    --instances "${CFG_INSTANCES[$cfg]}" --workers "${CFG_WORKERS[$cfg]}" $extra \
    || log "CẢNH BÁO: lần chạy $cfg $entry (lặp $rep) lỗi, chạy tiếp các lần khác"
}

total=0
for entry in "${PLAN[@]}"; do
  for cfg in "${CONFIGS[@]}"; do
    if applies "$entry" "$cfg"; then total=$((total + REPS)); fi
  done
done
for entry in "${PROFILE_PLAN[@]}"; do
  for cfg in "${CONFIGS[@]}"; do
    if applies "$entry" "$cfg"; then total=$((total + 1)); fi
  done
done
done_runs=0
started=$(date +%s)
for rep in $(seq 1 "$REPS"); do
  for entry in "${PLAN[@]}"; do
    for cfg in "${CONFIGS[@]}"; do
      applies "$entry" "$cfg" || continue
      run_entry "$rep" "$cfg" "$entry"
      done_runs=$((done_runs + 1))
      elapsed=$(( $(date +%s) - started ))
      log "Tiến độ $done_runs/$total, đã chạy $((elapsed / 60)) phút"
    done
  done
done
for entry in "${PROFILE_PLAN[@]}"; do
  for cfg in "${CONFIGS[@]}"; do
    applies "$entry" "$cfg" || continue
    run_entry prof "$cfg" "$entry" --profile
  done
done

log "Tổng hợp báo cáo"
"$PYTHON" "$BENCH_DIR/analysis/report.py" "$session" || log "CẢNH BÁO: report.py lỗi, số liệu thô vẫn còn trong $session"
log "Xong phiên $session sau $(( ($(date +%s) - started) / 60 )) phút"
