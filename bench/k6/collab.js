// W4 (B8, QA-C1 trong docs/ke-hoach-pha-2.md): VUS người cùng sửa một sơ đồ, mỗi người một node riêng, mỗi
// COLLAB_INTERVAL ms một lần (mặc định 1 giây). docs/adr/0010-cong-tac-theo-thao-tac.md.
//
// COLLAB_MODE=put: cách trước B8, client tốt nhất có thể: mỗi lần sửa đọc sơ đồ mới nhất (GET), đổi node của mình,
// PUT cả sơ đồ kèm version; 409 thì đọc lại và thử lại (tối đa COLLAB_MAX_RETRIES lần). Người khác thấy thay đổi ở
// lần GET kế tiếp của họ (chừng một chu kỳ sửa).
// COLLAB_MODE=patch: B8: mỗi người giữ một phiên WebSocket STOMP theo dõi /topic/diagrams/{id} và gửi đúng một thao
// tác node.update qua PATCH /diagrams/{id}/content (bất đồng bộ, để vòng sự kiện vẫn nhận tin trong lúc chờ).
//
// Lịch sửa của mỗi người ngẫu nhiên nhưng có seed (COLLAB_SEED), như nhau ở mọi cấu hình và cả hai chế độ: lượt đầu
// rơi đều trong chu kỳ đầu, mỗi lượt sau cách lượt trước COLLAB_INTERVAL × (1 ± COLLAB_JITTER). Người thật không sửa
// lần lượt theo vòng: rải đều tuyệt đối thì các lần PUT không bao giờ chồng nhau và 409 của cách cũ thấp giả tạo.
//
// Mỗi lần sửa ghi thời điểm người dùng sửa vào node (trường sentAt). Độ trễ lan truyền là khoảng từ lúc đó tới lúc
// một người khác thấy giá trị mới (tin MESSAGE với patch, response GET với put), mỗi cặp (lần sửa, người nhận) một
// mẫu. Mỗi người có tối đa một lần sửa đang chạy: tới lượt mà lần trước chưa xong thì lượt đó bị bỏ (skipped), nên
// số lần sửa thành công mỗi giây cho thấy client theo kịp nhịp sửa hay không.
//
// Sơ đồ được tạo trong setup (chủ là user đầu của fixture, nội dung là mẫu PUT cỡ COLLAB_SIZE); mọi người sửa dùng
// chung một link quyền sửa (X-Share-Token), như một nhóm được gửi link. Cuối lần chạy, teardown đọc version cuối:
// số version tăng thêm phải bằng số lần sửa thành công (không mất, không ghi trùng).
import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { WebSocket } from 'k6/websockets';
import { Counter, Gauge, Rate, Trend } from 'k6/metrics';
import { API, BASE_URL, MEASURE, OUT, RUN_CONFIG, VUS, WARMUP } from './lib/config.js';
import { call, callAsync, loginAll } from './lib/api.js';
import { fixture, payloads } from './lib/data.js';

function int(name, fallback, min) {
  const value = parseInt(__ENV[name] || `${fallback}`, 10);
  if (isNaN(value) || value < min) {
    throw new Error(`${name} phải là số nguyên từ ${min}, nhận được "${__ENV[name]}"`);
  }
  return value;
}

const COLLAB = {
  mode: __ENV.COLLAB_MODE || 'patch',
  size: __ENV.COLLAB_SIZE || 'M',
  interval: int('COLLAB_INTERVAL', 1000, 50),
  maxRetries: int('COLLAB_MAX_RETRIES', 10, 0),
  jitter: parseFloat(__ENV.COLLAB_JITTER || '0.5'),
  seed: int('COLLAB_SEED', 20261212, 0),
  // Heartbeat STOMP client đề nghị (ms); server cũng đặt 10 giây (diagramio.collab.heartbeat)
  heartbeat: int('COLLAB_HEARTBEAT', 10000, 0),
};
if (['put', 'patch'].indexOf(COLLAB.mode) < 0) {
  throw new Error(`COLLAB_MODE phải là put hoặc patch, nhận được "${COLLAB.mode}"`);
}
if (!(COLLAB.jitter >= 0 && COLLAB.jitter < 1)) {
  throw new Error(`COLLAB_JITTER phải trong [0, 1), nhận được "${__ENV.COLLAB_JITTER}"`);
}
if (['S', 'M', 'L'].indexOf(COLLAB.size) < 0) {
  throw new Error(`COLLAB_SIZE phải là S, M hoặc L, nhận được "${COLLAB.size}"`);
}

const OPS = COLLAB.mode === 'put' ? ['get', 'put'] : ['patch'];
const OUTCOMES = ['ok', 'failed', 'skipped'];
const WS_URL = `${BASE_URL.replace(/^http/, 'ws')}/api/v1/ws`;
const users = fixture('users');
const templates = payloads(COLLAB.size);

// Kết quả mỗi lượt sửa (theo pha của lúc sửa): ok, failed (lỗi hay hết lượt thử lại), skipped (lần trước chưa xong)
const edits = new Counter('collab_edits');
// Từ lúc sửa tới lúc server xác nhận đã ghi (put: gồm GET và mọi lần thử lại)
const editDuration = new Trend('collab_edit_duration', true);
const propagation = new Trend('collab_propagation', true);
// Mỗi request ghi (PUT, PATCH): có bị 409 không
const conflicts = new Rate('collab_conflict');
// Byte body client gửi để ghi (gồm lần thử lại) và nhận để theo kịp (GET, response ghi, tin WebSocket)
const sentBytes = new Counter('collab_sent_bytes');
const receivedBytes = new Counter('collab_received_bytes');
// patch: version bị hụt hoặc đến sai thứ tự trong dòng sự kiện của một phiên (phải là 0)
const gaps = new Counter('collab_gaps');
const reordered = new Counter('collab_reordered');
// patch: khung ERROR, phiên bị đóng giữa chừng, không đăng ký được
const wsErrors = new Counter('collab_ws_errors');
const versionAdvance = new Gauge('collab_version_advance');

const thresholds = {
  'http_req_duration{phase:measure}': ['p(95)>=0'],
  'http_req_failed{phase:measure}': ['rate>=0'],
  'http_reqs{phase:measure}': ['count>=0'],
  'collab_edit_duration{phase:measure}': ['p(95)>=0'],
  'collab_propagation{phase:measure}': ['p(95)>=0'],
  'collab_conflict{phase:measure}': ['rate>=0'],
  'collab_sent_bytes{phase:measure}': ['count>=0'],
  'collab_received_bytes{phase:measure}': ['count>=0'],
  'collab_edits{outcome:ok}': ['count>=0'],
  collab_gaps: ['count>=0'],
  collab_reordered: ['count>=0'],
  collab_ws_errors: ['count>=0'],
  collab_version_advance: ['value>=0'],
};
for (const outcome of OUTCOMES) {
  thresholds[`collab_edits{phase:measure,outcome:${outcome}}`] = ['count>=0'];
}
for (const op of OPS) {
  thresholds[`http_req_duration{phase:measure,op:${op}}`] = ['p(95)>=0'];
  thresholds[`http_req_failed{phase:measure,op:${op}}`] = ['rate>=0'];
  thresholds[`http_reqs{phase:measure,op:${op}}`] = ['count>=0'];
}

export const options = {
  scenarios: {
    // Mỗi người sửa là một VU chạy một lần lặp suốt WARMUP + MEASURE giây
    main: {
      executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: `${WARMUP + MEASURE + 60}s`,
      gracefulStop: '30s',
    },
  },
  thresholds,
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)', 'count'],
  discardResponseBodies: true,
  setupTimeout: '600s',
  userAgent: 'diagramio-bench/1',
};

function expect(res, status, what) {
  if (res.status !== status) {
    throw new Error(`${what}: ${res.status} (chờ ${status}) ${String(res.body).slice(0, 300)}`);
  }
}

export function setup() {
  const token = loginAll([users[0]])[0];
  const params = (name) => ({
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, responseType: 'text',
    tags: { phase: 'setup', op: 'setup', name },
  });
  const title = 'W4 collaboration';
  let res = http.post(`${API}/diagrams`, JSON.stringify({ title, diagramType: 'ERD' }), params('POST /diagrams'));
  expect(res, 201, 'tạo sơ đồ');
  const id = res.json('id');
  // Mẫu đầu tiên của mỗi cỡ là ERD (bench/seed/gen.py)
  const content = JSON.parse(templates[0].replace('"__NONCE__"', '"W4"'));
  if (content.nodes.length < VUS) {
    throw new Error(`mẫu cỡ ${COLLAB.size} có ${content.nodes.length} node, ít hơn ${VUS} người sửa`);
  }
  const data = JSON.stringify(content);
  res = http.put(`${API}/diagrams/${id}`,
    `{"title":${JSON.stringify(title)},"diagramType":"ERD","version":${res.json('version')},"isPublic":false,`
      + `"data":${data}}`, params('PUT /diagrams/<id>'));
  expect(res, 200, 'ghi nội dung ban đầu');
  const version = res.json('version');
  res = http.post(`${API}/diagrams/${id}/shares`, '{"role":"edit"}', params('POST /diagrams/<id>/shares'));
  expect(res, 201, 'tạo link quyền sửa');
  console.log(`W4 ${COLLAB.mode}: sơ đồ ${id}, ${content.nodes.length} node, ${data.length} byte, ${VUS} người sửa`);
  return {
    id, shareToken: res.json('shareToken'), version, bytes: data.length,
    editors: content.nodes.slice(0, VUS).map((n) => n.id),
  };
}

/** Pha của một thời điểm (ms từ epoch): warmup, measure, tail (sau pha đo, lần sửa cuối còn dở). */
function phaseAt(ms) {
  const seconds = (ms - exec.scenario.startTime) / 1000;
  if (seconds < WARMUP) {
    return 'warmup';
  }
  return seconds < WARMUP + MEASURE ? 'measure' : 'tail';
}

function endOfRun() {
  return exec.scenario.startTime + (WARMUP + MEASURE) * 1000;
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

/**
 * Lịch sửa của người thứ k: first() là lượt đầu (đều trong chu kỳ đầu, không sớm hơn lúc gọi), after(t) là lượt kế
 * tiếp lượt t.
 */
function schedule(k) {
  const rng = random(COLLAB.seed ^ Math.imul(k + 1, 0x9e3779b1));
  const after = (t) => t + Math.round(COLLAB.interval * (1 - COLLAB.jitter + 2 * COLLAB.jitter * rng()));
  return {
    first() {
      let next = exec.scenario.startTime + Math.floor(rng() * COLLAB.interval);
      while (next < Date.now()) {
        next = after(next);
      }
      return next;
    },
    after,
  };
}

/** Mỗi người sửa có một bộ ghi nhận giá trị sentAt mới nhất đã thấy của từng node người khác. */
function observer(data, own) {
  const seen = {};
  return (nodeId, sentAt, now) => {
    if (nodeId === own || typeof sentAt !== 'number' || data.editors.indexOf(nodeId) < 0) {
      return;
    }
    if (seen[nodeId] === undefined || sentAt > seen[nodeId]) {
      seen[nodeId] = sentAt;
      propagation.add(now - sentAt, { phase: phaseAt(sentAt) });
    }
  };
}

export default function (data) {
  const k = exec.vu.idInTest - 1;
  if (COLLAB.mode === 'put') {
    putEditor(data, k);
  } else {
    patchEditor(data, k);
  }
}

// ---- put: đọc rồi ghi cả sơ đồ ----

function putEditor(data, k) {
  const own = data.editors[k];
  const observe = observer(data, own);
  const end = endOfRun();
  const plan = schedule(k);
  let next = plan.first();
  let seq = 0;
  while (true) {
    const wait = next - Date.now();
    if (wait > 0) {
      sleep(wait / 1000);
    }
    if (next >= end) {
      return;
    }
    next = plan.after(next);
    putEdit(data, own, observe, seq++);
    // Lượt tới hạn trong lúc lần sửa vừa rồi còn chạy thì bị bỏ
    while (next <= Date.now() && next < end) {
      edits.add(1, { phase: phaseAt(next), outcome: 'skipped' });
      next = plan.after(next);
    }
  }
}

function putEdit(data, own, observe, seq) {
  const sentAt = Date.now();
  const phase = phaseAt(sentAt);
  for (let attempt = 0; attempt <= COLLAB.maxRetries; attempt++) {
    const got = call('GET', '/diagrams/<id>', `/diagrams/${data.id}`, {
      op: 'get', shareToken: data.shareToken, readBody: true,
    });
    if (got.status !== 200) {
      edits.add(1, { phase, outcome: 'failed' });
      return;
    }
    const now = Date.now();
    receivedBytes.add(got.body.length, { phase: phaseAt(now) });
    const diagram = JSON.parse(got.body);
    let mine = null;
    for (const node of diagram.data.nodes) {
      if (node.id === own) {
        mine = node;
      } else {
        observe(node.id, node.sentAt, now);
      }
    }
    if (mine === null) {
      edits.add(1, { phase, outcome: 'failed' });
      return;
    }
    mine.x = 100 + (seq % 400);
    mine.sentAt = sentAt;
    const body = JSON.stringify({
      title: diagram.title, diagramType: diagram.diagramType, version: diagram.version, isPublic: diagram.isPublic,
      data: diagram.data,
    });
    sentBytes.add(body.length, { phase });
    const put = call('PUT', '/diagrams/<id>', `/diagrams/${data.id}`, {
      op: 'put', shareToken: data.shareToken, body, readBody: true,
    });
    conflicts.add(put.status === 409, { phase });
    receivedBytes.add(put.body ? put.body.length : 0, { phase: phaseAt(Date.now()) });
    if (put.status === 200) {
      edits.add(1, { phase, outcome: 'ok' });
      editDuration.add(Date.now() - sentAt, { phase });
      return;
    }
    if (put.status !== 409) {
      edits.add(1, { phase, outcome: 'failed' });
      return;
    }
  }
  edits.add(1, { phase, outcome: 'failed' });
}

// ---- patch: thao tác qua PATCH, thay đổi của người khác qua STOMP ----

function frame(command, headers, body = '') {
  let text = `${command}\n`;
  for (const name of Object.keys(headers)) {
    text += `${name}:${headers[name]}\n`;
  }
  return `${text}\n${body}\0`;
}

/** Tách các khung STOMP trong một tin WebSocket (bỏ heartbeat: dòng trống). */
function parseFrames(text) {
  const frames = [];
  for (const raw of text.split('\0')) {
    const trimmed = raw.replace(/^[\r\n]+/, '');
    if (trimmed === '') {
      continue;
    }
    const split = trimmed.indexOf('\n\n');
    const head = (split < 0 ? trimmed : trimmed.slice(0, split)).split('\n');
    const headers = {};
    for (let i = 1; i < head.length; i++) {
      const colon = head[i].indexOf(':');
      if (colon > 0 && headers[head[i].slice(0, colon)] === undefined) {
        headers[head[i].slice(0, colon)] = head[i].slice(colon + 1);
      }
    }
    frames.push({ command: head[0], headers, body: split < 0 ? '' : trimmed.slice(split + 2) });
  }
  return frames;
}

function patchEditor(data, k) {
  const own = data.editors[k];
  const observe = observer(data, own);
  const end = endOfRun();
  const plan = schedule(k);
  const ws = new WebSocket(WS_URL);
  let known = data.version;       // version mới nhất client biết (baseVersion của lần PATCH sau)
  let lastEvent = null;           // version của tin MESSAGE gần nhất
  let inFlight = false;
  let closing = false;
  let next = 0;
  let seq = 0;
  let tickTimer = null;
  let heartbeatTimer = null;
  const receiptTimer = setTimeout(() => {
    console.error(`người sửa ${k}: không đăng ký được trong 30 giây`);
    wsErrors.add(1, { kind: 'subscribe' });
    stop();
  }, 30000);

  function stop() {
    closing = true;
    clearTimeout(receiptTimer);
    if (tickTimer !== null) {
      clearTimeout(tickTimer);
    }
    if (heartbeatTimer !== null) {
      clearInterval(heartbeatTimer);
    }
    ws.close();
  }

  function arm() {
    tickTimer = setTimeout(tick, Math.max(0, next - Date.now()));
  }

  function tick() {
    if (closing || next >= end) {
      return;
    }
    const scheduled = next;
    next = plan.after(next);
    if (inFlight) {
      edits.add(1, { phase: phaseAt(scheduled), outcome: 'skipped' });
    } else {
      edit();
    }
    arm();
  }

  function edit() {
    const sentAt = Date.now();
    const phase = phaseAt(sentAt);
    const body = JSON.stringify({
      baseVersion: known, clientId: `w4-${k}`,
      ops: [{ op: 'node.update', id: own, set: { x: 100 + (seq++ % 400), sentAt } }],
    });
    sentBytes.add(body.length, { phase });
    inFlight = true;
    callAsync('PATCH', '/diagrams/<id>/content', `/diagrams/${data.id}/content`, {
      op: 'patch', shareToken: data.shareToken, body, readBody: true,
    }).then((res) => {
      inFlight = false;
      conflicts.add(res.status === 409, { phase });
      receivedBytes.add(res.body ? res.body.length : 0, { phase: phaseAt(Date.now()) });
      if (res.status !== 200) {
        edits.add(1, { phase, outcome: 'failed' });
        return;
      }
      const result = JSON.parse(res.body);
      known = Math.max(known, result.version);
      if (result.applied.length === 1) {
        edits.add(1, { phase, outcome: 'ok' });
        editDuration.add(Date.now() - sentAt, { phase });
      } else {
        edits.add(1, { phase, outcome: 'failed' });
      }
    }, (error) => {
      inFlight = false;
      console.error(`người sửa ${k}: PATCH lỗi ${error}`);
      edits.add(1, { phase, outcome: 'failed' });
    });
  }

  function onEvent(text, now) {
    const event = JSON.parse(text);
    if (event.type !== 'ops') {
      return;   // W4 chỉ có PATCH: replaced, deleted không xảy ra
    }
    if (lastEvent !== null) {
      if (event.version > lastEvent + 1) {
        gaps.add(event.version - lastEvent - 1);
      } else if (event.version <= lastEvent) {
        reordered.add(1);
      }
    }
    lastEvent = lastEvent === null ? event.version : Math.max(lastEvent, event.version);
    known = Math.max(known, event.version);
    for (const op of event.ops || []) {
      if (op.op === 'node.update' && op.set) {
        observe(op.id, op.set.sentAt, now);
      }
    }
  }

  ws.onopen = () => {
    ws.send(frame('CONNECT', {
      'accept-version': '1.2', host: 'diagramio', 'X-Share-Token': data.shareToken,
      'heart-beat': `${COLLAB.heartbeat},${COLLAB.heartbeat}`,
    }));
  };

  ws.onmessage = (message) => {
    const now = Date.now();
    receivedBytes.add(message.data.length, { phase: phaseAt(now) });
    for (const f of parseFrames(message.data)) {
      if (f.command === 'MESSAGE') {
        onEvent(f.body, now);
      } else if (f.command === 'CONNECTED') {
        // Server muốn nhận heartbeat mỗi sy ms (0: không cần); client gửi theo chu kỳ lớn hơn của hai bên
        const sy = parseInt((f.headers['heart-beat'] || '0,0').split(',')[1], 10) || 0;
        if (COLLAB.heartbeat > 0 && sy > 0) {
          heartbeatTimer = setInterval(() => ws.send('\n'), Math.max(COLLAB.heartbeat, sy));
        }
        ws.send(frame('SUBSCRIBE', { id: 'diagram', destination: `/topic/diagrams/${data.id}`, receipt: 'subscribed' }));
      } else if (f.command === 'RECEIPT') {
        // Đã đăng ký: mọi sự kiện sau lúc này đều tới, bắt đầu sửa
        clearTimeout(receiptTimer);
        next = plan.first();
        arm();
      } else if (f.command === 'ERROR') {
        console.error(`người sửa ${k}: ERROR ${f.headers.status || ''} ${f.headers.message || ''}`);
        wsErrors.add(1, { kind: 'error' });
        stop();
      }
    }
  };

  ws.onerror = (e) => {
    if (!closing) {
      console.error(`người sửa ${k}: lỗi WebSocket ${e.error}`);
      wsErrors.add(1, { kind: 'socket' });
    }
  };

  ws.onclose = () => {
    if (!closing) {
      console.error(`người sửa ${k}: phiên bị đóng giữa chừng`);
      wsErrors.add(1, { kind: 'closed' });
      stop();
    }
  };

  setTimeout(stop, Math.max(0, end - Date.now()));
}

export function teardown(data) {
  // Ngoài kịch bản (không có pha): gọi http trực tiếp như setup
  const res = http.get(`${API}/diagrams/${data.id}`, {
    headers: { 'X-Share-Token': data.shareToken }, responseType: 'text',
    tags: { phase: 'teardown', op: 'final', name: 'GET /diagrams/<id>' },
  });
  if (res.status === 200) {
    versionAdvance.add(res.json('version') - data.version);
  } else {
    console.error(`teardown: đọc sơ đồ trả ${res.status}`);
  }
}

function value(metrics, name, key) {
  const m = metrics[name];
  return m && m.values[key] !== undefined ? m.values[key] : undefined;
}

export function handleSummary(data) {
  const m = data.metrics;
  const ms = (v) => (v === undefined ? '-' : `${v.toFixed(1)} ms`);
  const count = (name) => value(m, name, 'count') || 0;
  const ok = count('collab_edits{phase:measure,outcome:ok}');
  const perEdit = (name) => (ok > 0 ? `${(count(name) / ok).toFixed(0)} B` : '-');
  const conflict = value(m, 'collab_conflict{phase:measure}', 'rate');
  const prop = (key) => value(m, 'collab_propagation{phase:measure}', key);
  const lines = [`\nW4 ${COLLAB.mode}: ${VUS} người sửa, mỗi người trung bình ${COLLAB.interval} ms một lần (±${100 * COLLAB.jitter}%), sơ đồ cỡ ${COLLAB.size}`,
    `  sửa xong ${ok} (${(ok / MEASURE).toFixed(1)}/s), hỏng ${count('collab_edits{phase:measure,outcome:failed}')}, `
      + `bỏ lượt ${count('collab_edits{phase:measure,outcome:skipped}')}; 409 `
      + `${conflict === undefined ? '-' : (100 * conflict).toFixed(1)}% số lần ghi`,
    `  mỗi lần sửa: gửi ${perEdit('collab_sent_bytes{phase:measure}')}, nhận `
      + `${perEdit('collab_received_bytes{phase:measure}')}; xác nhận p50 `
      + `${ms(value(m, 'collab_edit_duration{phase:measure}', 'med'))} p95 `
      + `${ms(value(m, 'collab_edit_duration{phase:measure}', 'p(95)'))}`,
    `  lan truyền p50 ${ms(prop('med'))} p95 ${ms(prop('p(95)'))} p99 ${ms(prop('p(99)'))} (${prop('count') || 0} mẫu)`,
    `  version tăng ${value(m, 'collab_version_advance', 'value')}, sửa xong cả lần chạy `
      + `${count('collab_edits{outcome:ok}')}; hụt ${count('collab_gaps')}, sai thứ tự ${count('collab_reordered')}, `
      + `lỗi WebSocket ${count('collab_ws_errors')}`];
  for (const op of OPS) {
    lines.push(`  ${op.padEnd(6)} ${String(count(`http_reqs{phase:measure,op:${op}}`)).padStart(8)}  p95 `
      + `${ms(value(m, `http_req_duration{phase:measure,op:${op}}`, 'p(95)'))}`);
  }
  const result = {
    workload: 'w4', config: Object.assign({}, RUN_CONFIG, { collab: COLLAB, vus: VUS }), steps: [],
    state: data.state, metrics: data.metrics,
  };
  return { [OUT]: JSON.stringify(result, null, 1), stdout: lines.join('\n') + '\n' };
}
