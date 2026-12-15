// WH (B7, QA-ST1 trong docs/ke-hoach-pha-2.md): sinh lịch sử phiên bản qua API thật, để đo dung lượng bảng phiên bản
// trước và sau khi khử trùng lặp nội dung (docs/adr/0009-luu-phien-ban-theo-noi-dung.md).
//
// Mỗi lần lặp là một sơ đồ mới của một user W2: tạo, PUT nội dung ban đầu (mẫu data của cỡ đó), rồi HISTORY_ROUNDS
// vòng "sửa khoảng HISTORY_EDIT số node (đổi nhãn và vị trí) bằng PUT, lưu phiên bản". Sau mỗi HISTORY_RESTORE_EVERY
// vòng (0 = không bao giờ) người dùng khôi phục một phiên bản cũ hơn bản vừa lưu rồi sửa tiếp từ đó; server tự lưu
// trạng thái ngay trước khi khôi phục thành một phiên bản sao lưu (trùng hệt bản vừa lưu). Cỡ sơ đồ như dữ liệu
// chuẩn: 80% S (~5 KB), 18% M (~50 KB), 2% L (~1 MB).
//
// Mọi lựa chọn ngẫu nhiên lấy từ bộ sinh có seed theo số thứ tự sơ đồ, nên mọi cấu hình nhận đúng cùng một chuỗi nội
// dung: dung lượng chênh nhau chỉ do cách lưu. Dung lượng lấy từ PostgreSQL trước và sau lần chạy (bench/collect/
// pg_stats.sh), số dòng thêm vào từ pg_stat_user_tables. Kịch bản chạy tới khi xong việc, không theo thời gian;
// request trong WARMUP giây đầu được gắn pha warm-up (JIT), không tính vào độ trễ.
import exec from 'k6/execution';
import { Counter, Gauge } from 'k6/metrics';
import { call, loginAll } from './lib/api.js';
import { RUN_CONFIG, VUS, OUT, WARMUP } from './lib/config.js';
import { fixture, payloads } from './lib/data.js';

function int(name, fallback) {
  const value = parseInt(__ENV[name] || `${fallback}`, 10);
  if (isNaN(value) || value < 0) {
    throw new Error(`${name} phải là số nguyên không âm, nhận được "${__ENV[name]}"`);
  }
  return value;
}

const HISTORY = {
  diagrams: int('HISTORY_DIAGRAMS', 1000),
  rounds: int('HISTORY_ROUNDS', 50),
  restoreEvery: int('HISTORY_RESTORE_EVERY', 5),
  edit: parseFloat(__ENV.HISTORY_EDIT || '0.02'),
  seed: int('HISTORY_SEED', 20261207),
};
if (HISTORY.diagrams < 1 || HISTORY.rounds < 1 || !(HISTORY.edit > 0 && HISTORY.edit <= 1)) {
  throw new Error(`HISTORY_DIAGRAMS, HISTORY_ROUNDS phải lớn hơn 0, HISTORY_EDIT trong (0, 1]: ${JSON.stringify(HISTORY)}`);
}

const OPS = ['create', 'put', 'snapshot', 'restore'];
const SIZES = ['S', 'M', 'L'];
const users = fixture('users');
const templates = { S: payloads('S'), M: payloads('M'), L: payloads('L') };

const failedDiagrams = new Counter('history_failed_diagrams');
const doneDiagrams = new Counter('history_diagrams');
const versionsSaved = new Counter('history_versions');      // phiên bản người dùng lưu
const backupsSaved = new Counter('history_backups');        // phiên bản sao lưu tự động khi khôi phục
const dataBytes = new Counter('history_put_bytes');         // byte data gửi lên (PUT)
// Lúc lần lặp cuối xong (ms từ epoch): kịch bản chạy tới khi xong việc nên pha đo kết thúc ở đây (report.py)
const iterationEnd = new Gauge('history_end_ms');

// Ngưỡng không bao giờ trượt, chỉ để k6 tính số liệu riêng cho pha đo (cả lần chạy, từng thao tác, từng cỡ sơ đồ)
// như các kịch bản khác (lib/run.js), để report.py đọc được throughput, độ trễ và lỗi
const thresholds = {
  'http_req_duration{phase:measure}': ['p(95)>=0'],
  'http_req_failed{phase:measure}': ['rate>=0'],
  'http_reqs{phase:measure}': ['count>=0'],
  http_req_failed: ['rate>=0'],
};
for (const op of OPS) {
  thresholds[`http_req_duration{phase:measure,op:${op}}`] = ['p(95)>=0'];
  thresholds[`http_req_failed{phase:measure,op:${op}}`] = ['rate>=0'];
  thresholds[`http_reqs{phase:measure,op:${op}}`] = ['count>=0'];
  for (const size of SIZES) {
    thresholds[`http_req_duration{phase:measure,op:${op},size:${size}}`] = ['p(95)>=0'];
  }
}

export const options = {
  scenarios: {
    main: {
      executor: 'shared-iterations', vus: VUS, iterations: HISTORY.diagrams,
      maxDuration: __ENV.HISTORY_MAX_DURATION || '3h',
    },
  },
  thresholds,
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)', 'count'],
  discardResponseBodies: true,
  setupTimeout: '600s',
  userAgent: 'diagramio-bench/1',
};

export function setup() {
  const list = [];
  for (let i = 0; i < users.length; i++) {
    list.push(users[i]);
  }
  return { tokens: loginAll(list) };
}

/** Bộ sinh số ngẫu nhiên nhỏ có seed (mulberry32), giống nhau trên mọi máy. */
function random(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** Cỡ của sơ đồ thứ i: 1/50 là L, 9/50 là M, còn lại S (2%, 18%, 80% như dữ liệu chuẩn). */
function sizeOf(i) {
  const k = i % 50;
  if (k === 0) {
    return 'L';
  }
  return k <= 9 ? 'M' : 'S';
}

/** Sửa khoảng HISTORY.edit số node: nhãn mang số vòng, vị trí lệch một chút (như gen.py sinh phiên bản cũ). */
function edit(content, labels, rng, round) {
  const nodes = content.nodes;
  const count = Math.max(1, Math.round(nodes.length * HISTORY.edit));
  for (let j = 0; j < count; j++) {
    const k = Math.floor(rng() * nodes.length);
    nodes[k].label = `${labels[k]}_r${round}`;
    nodes[k].x = (nodes[k].x || 0) + Math.floor(rng() * 81) - 40;
  }
}

function ok(res, expected, what, i) {
  if (res.status === expected) {
    return true;
  }
  console.error(`sơ đồ ${i}: ${what} trả ${res.status} (chờ ${expected}): ${String(res.body).slice(0, 200)}`);
  failedDiagrams.add(1);
  return false;
}

export default function (data) {
  const i = exec.scenario.iterationInTest;
  if (i >= HISTORY.diagrams) {
    return;
  }
  buildHistory(data, i);
  iterationEnd.add(Date.now());
}

/** Lịch sử của sơ đồ thứ i; dừng ở request lỗi đầu tiên (đếm vào history_failed_diagrams). */
function buildHistory(data, i) {
  const rng = random(HISTORY.seed ^ Math.imul(i + 1, 0x9e3779b1));
  const size = sizeOf(i);
  const tags = { size };
  const token = data.tokens[i % data.tokens.length];
  const list = templates[size];
  let content = JSON.parse(list[i % list.length].replace('"__NONCE__"', JSON.stringify(`history-${i}`)));
  const labels = content.nodes.map((n) => n.label);
  const title = `History ${size} ${i}`;

  let res = call('POST', '/diagrams', '/diagrams', {
    op: 'create', token, tags, readBody: true, body: JSON.stringify({ title, diagramType: 'ERD' }),
  });
  if (!ok(res, 201, 'tạo sơ đồ', i)) {
    return;
  }
  const id = res.json('id');
  let version = res.json('version');

  const put = () => {
    const json = JSON.stringify(content);
    dataBytes.add(json.length);
    const r = call('PUT', '/diagrams/<id>', `/diagrams/${id}`, {
      op: 'put', token, tags, readBody: true,
      body: `{"title":${JSON.stringify(title)},"diagramType":"ERD","version":${version},"isPublic":false,"data":${json}}`,
    });
    if (!ok(r, 200, 'PUT', i)) {
      return false;
    }
    version = r.json('version');
    return true;
  };

  if (!put()) {
    return;
  }
  const saved = [];
  for (let round = 1; round <= HISTORY.rounds; round++) {
    edit(content, labels, rng, round);
    if (!put()) {
      return;
    }
    res = call('POST', '/diagrams/<id>/versions', `/diagrams/${id}/versions`, {
      op: 'snapshot', token, tags, readBody: true, body: JSON.stringify({ note: `round ${round}`, version }),
    });
    if (!ok(res, 201, 'lưu phiên bản', i)) {
      return;
    }
    saved.push(res.json('id'));
    versionsSaved.add(1);
    if (HISTORY.restoreEvery > 0 && round % HISTORY.restoreEvery === 0 && round < HISTORY.rounds) {
      // Một phiên bản cũ hơn bản vừa lưu; bản sao lưu server tạo ra trùng hệt bản vừa lưu
      const target = saved[Math.floor(rng() * (saved.length - 1))];
      res = call('POST', '/diagrams/<id>/versions/<vid>/restore', `/diagrams/${id}/versions/${target}/restore`, {
        op: 'restore', token, tags, readBody: true,
      });
      if (!ok(res, 200, 'khôi phục', i)) {
        return;
      }
      const restored = res.json();
      version = restored.version;
      content = restored.data;
      backupsSaved.add(1);
    }
  }
  doneDiagrams.add(1);
}

function value(metrics, name, key) {
  const m = metrics[name];
  return m && m.values[key] !== undefined ? m.values[key] : undefined;
}

export function handleSummary(data) {
  const ms = (v) => (v === undefined ? '-' : `${v.toFixed(1)} ms`);
  const lines = [`\nSinh lịch sử: ${JSON.stringify(HISTORY)}, ${VUS} VU`,
    `  sơ đồ xong ${value(data.metrics, 'history_diagrams', 'count') || 0}, hỏng `
      + `${value(data.metrics, 'history_failed_diagrams', 'count') || 0}; phiên bản lưu `
      + `${value(data.metrics, 'history_versions', 'count') || 0}, sao lưu khi khôi phục `
      + `${value(data.metrics, 'history_backups', 'count') || 0}; thời gian ${(data.state.testRunDurationMs / 1000).toFixed(0)} s`];
  for (const op of OPS) {
    const cells = SIZES.map((size) => {
      // Ngưỡng tạo sẵn số liệu con cho mọi thao tác và cỡ, kể cả khi không có request nào trong pha đo (giá trị 0)
      const name = `http_req_duration{phase:measure,op:${op},size:${size}}`;
      if (!value(data.metrics, name, 'count')) {
        return `${size} -`;
      }
      return `${size} p50 ${ms(value(data.metrics, name, 'med'))} p95 ${ms(value(data.metrics, name, 'p(95)'))}`;
    });
    lines.push(`  ${op.padEnd(9)} ${cells.join(' | ')}`);
  }
  if (!value(data.metrics, 'http_reqs{phase:measure,op:put}', 'count')) {
    lines.push(`  không request nào sau ${WARMUP} giây warm-up: tăng HISTORY_DIAGRAMS hoặc giảm WARMUP để có độ trễ`);
  }
  const result = {
    workload: 'wh', config: Object.assign({}, RUN_CONFIG, { history: HISTORY, vus: VUS }), steps: [],
    state: data.state, metrics: data.metrics,
  };
  return { [OUT]: JSON.stringify(result, null, 1), stdout: lines.join('\n') + '\n' };
}
