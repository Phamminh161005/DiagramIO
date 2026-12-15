// Cấu hình một lần chạy, đọc từ biến môi trường (k6 run -e TÊN=giá_trị hoặc biến môi trường thường).
// Giá trị mặc định là của phép đo trên Kaggle (docs/adr/0001-phuong-phap-do.md).

function int(name, fallback) {
  const raw = __ENV[name];
  if (raw === undefined || raw === '') {
    return fallback;
  }
  const value = parseInt(raw, 10);
  if (isNaN(value)) {
    throw new Error(`${name} phải là số nguyên, nhận được "${raw}"`);
  }
  return value;
}

function float(name, fallback) {
  const raw = __ENV[name];
  if (raw === undefined || raw === '') {
    return fallback;
  }
  const value = parseFloat(raw);
  if (isNaN(value)) {
    throw new Error(`${name} phải là số, nhận được "${raw}"`);
  }
  return value;
}

export const BASE_URL = (__ENV.BASE_URL || 'http://127.0.0.1:8080').replace(/\/$/, '');
// Mật khẩu của mọi user trong dữ liệu đo (bench/seed/gen.py)
export const PASSWORD = __ENV.PASSWORD || 'uet123456';
export const API = `${BASE_URL}/api/v1`;
export const FIXTURES = __ENV.FIXTURES || '/kaggle/tmp/dataset/fixtures';
export const OUT = __ENV.OUT || 'k6-summary.json';

// closed: số VU cố định, không nghỉ (như pha 1); fixed: tốc độ đến cố định; capacity: tăng tốc độ đến theo bậc
export const MODE = __ENV.MODE || 'fixed';
export const WARMUP = int('WARMUP', 60);           // giây, không tính vào kết quả
// fixed: số giây đầu warm-up tăng dần tốc độ từ RAMP_FROM lên RATE (0 = đủ RATE ngay từ đầu, như m0, b12, b3).
// JVM nguội nhận ngay 700 req/s thì quá tải suốt 3-4 phút đầu (phiên b3, ADR-0001), tăng dần thì không.
export const WARMUP_RAMP = int('WARMUP_RAMP', 0);
export const MEASURE = int('MEASURE', 180);        // giây đo (closed, fixed)
export const VUS = int('VUS', 10);                 // closed
export const RATE = int('RATE', 200);              // request/giây (fixed)
export const RATE_START = int('RATE_START', 100);  // capacity: bậc đầu, cũng là tốc độ lúc warm-up
export const RATE_STEP = int('RATE_STEP', 100);
export const RATE_MAX = int('RATE_MAX', 3000);
export const STEP = int('STEP', 30);               // giây mỗi bậc
export const SETTLE = int('SETTLE', 5);            // giây đầu mỗi bậc bị loại (đang chuyển bậc)
export const MAX_VUS = int('MAX_VUS', 1000);
export const PRE_VUS = int('PRE_VUS', 0);          // 0 = tự tính

// SLO dùng để báo cáo; ngưỡng dừng sớm chỉ để không chạy tiếp khi hệ thống đã quá tải rõ ràng
export const SLO_P95_MS = float('SLO_P95_MS', 100);
export const ABORT_P95_MS = float('ABORT_P95_MS', 1000);
export const ABORT_ERROR_RATE = float('ABORT_ERROR_RATE', 0.05);

export const ZIPF_S = float('ZIPF_S', 1.0);        // độ lệch của phân bố "sơ đồ nóng"
export const SIZE_CLASS = __ENV.SIZE_CLASS || '';  // 'L' cho W3: chỉ thao tác trên sơ đồ lớn
export const PAGE_SIZE = int('PAGE_SIZE', 20);
export const W1_PAYLOAD = __ENV.W1_PAYLOAD || 'tiny';

export const RAMP_FROM = int('RAMP_FROM', 50);    // fixed với WARMUP_RAMP > 0: tốc độ lúc bắt đầu tăng

// Máy tạo tải giả lập nhiều client bằng header này (B5); app chỉ đọc nó khi được cấu hình (bench/kaggle/app-bench.yml)
export const CLIENT_IP_HEADER = __ENV.CLIENT_IP_HEADER || 'X-Bench-Client-Ip';

// W5 (B5): bão đăng nhập chạy cùng W2, giữa pha đo (bench/k6/lib/storm.js). STORM_RATE = 0: không có bão
export const STORM_RATE = int('STORM_RATE', 0);              // lần đăng nhập mỗi giây
export const STORM_AT = int('STORM_AT', 60);                 // giây kể từ đầu pha đo
export const STORM_DURATION = int('STORM_DURATION', 60);
export const STORM_STUFFING = float('STORM_STUFFING', 0.4);  // phần dò mật khẩu từ ít địa chỉ
export const STORM_SPRAY = float('STORM_SPRAY', 0.3);        // phần dò mật khẩu của ít tài khoản; còn lại: đăng nhập thật
export const STORM_VICTIMS = int('STORM_VICTIMS', 20);       // số tài khoản bị dò (spray)
export const STORM_BOTS = int('STORM_BOTS', 4);              // số địa chỉ của phần stuffing
export const STORM_ADDRESSES = int('STORM_ADDRESSES', 3000); // số địa chỉ của phần spray
export const STORM_MAX_VUS = int('STORM_MAX_VUS', 400);
export const STORM_KINDS = ['stuffing', 'spray', 'rush'];
// Kết quả mỗi lần đăng nhập của bão: 200, 401 (mật khẩu đã được kiểm tra), 429, 503, còn lại (5xx, 502, hết giờ)
export const STORM_OUTCOMES = ['ok', 'rejected', 'limited', 'busy', 'error'];

// W6 (B6): một đợt yêu cầu xuất sơ đồ chạy cùng W2, giữa pha đo (bench/k6/lib/exports.js). EXPORT_COUNT = 0: không có
export const EXPORT_COUNT = int('EXPORT_COUNT', 0);          // số yêu cầu xuất của cả đợt
export const EXPORT_AT = int('EXPORT_AT', 60);               // giây kể từ đầu pha đo
export const EXPORT_SPREAD = int('EXPORT_SPREAD', 10);       // các yêu cầu rải đều trong chừng này giây
export const EXPORT_WINDOW = int('EXPORT_WINDOW', 60);       // cửa sổ "trong đợt xuất" (gồm cả lúc worker còn vẽ)
export const EXPORT_FORMAT = __ENV.EXPORT_FORMAT || 'png';
export const EXPORT_SIZE = __ENV.EXPORT_SIZE || 'L';         // cỡ sơ đồ được xuất (L: 0,5-1,5 MB)
// async: POST rồi hỏi trạng thái tới khi xong rồi tải file; sync: GET /diagrams/{id}/export (bản trước B6)
export const EXPORT_MODE = __ENV.EXPORT_MODE || 'async';
export const EXPORT_TIMEOUT = int('EXPORT_TIMEOUT', 150);    // giây tối đa cho một yêu cầu xuất (kể cả chờ hàng đợi)
export const EXPORT_OUTCOMES = ['done', 'failed', 'rejected', 'timeout'];

// W5 và W6 chia pha đo thành cửa sổ trước, trong, sau sự kiện, và các ô SLOT giây để vẽ p95 theo thời gian
export const SLOT = 10;
export const WINDOW = STORM_RATE > 0 ? { at: STORM_AT, duration: STORM_DURATION }
  : EXPORT_COUNT > 0 ? { at: EXPORT_AT, duration: EXPORT_WINDOW } : null;

if (['closed', 'fixed', 'capacity'].indexOf(MODE) < 0) {
  throw new Error(`MODE phải là closed, fixed hoặc capacity, nhận được "${MODE}"`);
}
if (WARMUP_RAMP < 0 || WARMUP_RAMP > WARMUP) {
  throw new Error(`WARMUP_RAMP phải trong khoảng 0..WARMUP (${WARMUP}), nhận được ${WARMUP_RAMP}`);
}
if (STORM_RATE > 0) {
  if (MODE !== 'fixed') {
    throw new Error(`bão đăng nhập (STORM_RATE) chỉ chạy với MODE=fixed, nhận được "${MODE}"`);
  }
  if (STORM_AT < 0 || STORM_DURATION <= 0 || STORM_AT + STORM_DURATION > MEASURE) {
    throw new Error(`bão phải nằm trong pha đo: STORM_AT ${STORM_AT} + STORM_DURATION ${STORM_DURATION} > MEASURE ${MEASURE}`);
  }
  if (STORM_STUFFING < 0 || STORM_SPRAY < 0 || STORM_STUFFING + STORM_SPRAY > 1) {
    throw new Error(`STORM_STUFFING + STORM_SPRAY phải trong khoảng 0..1, nhận được ${STORM_STUFFING} + ${STORM_SPRAY}`);
  }
  if (STORM_VICTIMS < 1 || STORM_BOTS < 1 || STORM_ADDRESSES < 1) {
    throw new Error('STORM_VICTIMS, STORM_BOTS, STORM_ADDRESSES phải lớn hơn 0');
  }
}
if (EXPORT_COUNT > 0) {
  if (STORM_RATE > 0) {
    throw new Error('không chạy cùng lúc bão đăng nhập (STORM_RATE) và đợt xuất (EXPORT_COUNT)');
  }
  if (MODE !== 'fixed') {
    throw new Error(`đợt xuất (EXPORT_COUNT) chỉ chạy với MODE=fixed, nhận được "${MODE}"`);
  }
  if (EXPORT_AT < 0 || EXPORT_SPREAD <= 0 || EXPORT_WINDOW < EXPORT_SPREAD || EXPORT_AT + EXPORT_WINDOW > MEASURE) {
    throw new Error(`đợt xuất phải nằm trong pha đo: EXPORT_AT ${EXPORT_AT}, EXPORT_SPREAD ${EXPORT_SPREAD},`
      + ` EXPORT_WINDOW ${EXPORT_WINDOW}, MEASURE ${MEASURE}`);
  }
  if (['async', 'sync'].indexOf(EXPORT_MODE) < 0) {
    throw new Error(`EXPORT_MODE phải là async hoặc sync, nhận được "${EXPORT_MODE}"`);
  }
}

/** Cấu hình đã dùng, ghi kèm kết quả để mỗi lần chạy tự mô tả được. */
export const RUN_CONFIG = {
  baseUrl: BASE_URL, mode: MODE, warmup: WARMUP, warmupRamp: WARMUP_RAMP, rampFrom: RAMP_FROM,
  measure: MEASURE, vus: VUS, rate: RATE,
  rateStart: RATE_START, rateStep: RATE_STEP, rateMax: RATE_MAX, step: STEP, settle: SETTLE,
  maxVus: MAX_VUS, preVus: PRE_VUS, sloP95Ms: SLO_P95_MS, abortP95Ms: ABORT_P95_MS,
  abortErrorRate: ABORT_ERROR_RATE, zipfS: ZIPF_S, sizeClass: SIZE_CLASS, pageSize: PAGE_SIZE,
  w1Payload: W1_PAYLOAD, clientIpHeader: CLIENT_IP_HEADER,
  storm: STORM_RATE > 0 ? {
    rate: STORM_RATE, at: STORM_AT, duration: STORM_DURATION, stuffing: STORM_STUFFING, spray: STORM_SPRAY,
    victims: STORM_VICTIMS, bots: STORM_BOTS, addresses: STORM_ADDRESSES, maxVus: STORM_MAX_VUS, slot: SLOT,
  } : null,
  exports: EXPORT_COUNT > 0 ? {
    count: EXPORT_COUNT, at: EXPORT_AT, spread: EXPORT_SPREAD, duration: EXPORT_WINDOW, format: EXPORT_FORMAT,
    size: EXPORT_SIZE, mode: EXPORT_MODE, timeout: EXPORT_TIMEOUT, slot: SLOT,
  } : null,
};
