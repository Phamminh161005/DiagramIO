// W5 (B5, docs/ke-hoach-pha-2.md): bão đăng nhập STORM_RATE lần/giây trong STORM_DURATION giây, giữa pha đo của W2.
// Ba loại client, mỗi loại thử một cơ chế của B5 (docs/adr/0007-bao-ve-dang-nhap.md):
//   stuffing  dò mật khẩu bằng danh sách email lộ ra từ nơi khác, từ STORM_BOTS địa chỉ: giới hạn theo địa chỉ
//   spray     dò mật khẩu của STORM_VICTIMS tài khoản, mỗi lần từ một địa chỉ khác: giới hạn số lần sai theo email
//   rush      người dùng thật cùng đăng nhập một lúc (sau một sự cố chẳng hạn), đúng mật khẩu, mỗi người một địa
//             chỉ: không giới hạn nào chặn, chỉ bulkhead của BCrypt giữ CPU lại cho các endpoint khác
// Địa chỉ client giả lập bằng header CLIENT_IP_HEADER. Mọi tài khoản đều có thật (mật khẩu sai vẫn tốn một phép băm khi
// không bị chặn). Tài khoản bị dò là các user W2 không dùng (fixture idle_users), bị khóa tạm cũng không ảnh hưởng W2;
// dữ liệu nhỏ (ma trận quick) không có user nào như vậy thì lấy từ cuối danh sách user của W2.
import http from 'k6/http';
import { SharedArray } from 'k6/data';
import { Counter } from 'k6/metrics';
import {
  API, CLIENT_IP_HEADER, FIXTURES, PASSWORD, STORM_ADDRESSES, STORM_AT, STORM_BOTS, STORM_DURATION, STORM_KINDS,
  STORM_MAX_VUS, STORM_OUTCOMES, STORM_RATE, STORM_SPRAY, STORM_STUFFING, STORM_VICTIMS, WARMUP,
} from './config.js';

const ENABLED = STORM_RATE > 0;

// Email bị dò: STORM_VICTIMS tài khoản đầu cho spray, phần còn lại cho stuffing
const targets = ENABLED ? new SharedArray('storm_targets', () => {
  const idle = JSON.parse(open(`${FIXTURES}/idle_users.json`));
  const active = JSON.parse(open(`${FIXTURES}/users.json`));
  const list = idle.map((u) => u.email);
  for (let i = active.length - 1; i >= 0 && list.length < 2 * STORM_VICTIMS; i--) {
    list.push(active[i].email);
  }
  if (list.length <= STORM_VICTIMS) {
    throw new Error(`cần hơn ${STORM_VICTIMS} tài khoản cho bão đăng nhập, dữ liệu chỉ có ${list.length}`);
  }
  return list;
}) : [];
const users = ENABLED ? new SharedArray('storm_users', () => JSON.parse(open(`${FIXTURES}/users.json`))) : [];

const responses = new Counter('storm_responses');
let guess = 0;

/** Kịch bản k6 của cơn bão (chạy song song với kịch bản chính), hoặc null nếu không có bão. */
export function stormScenario() {
  if (!ENABLED) {
    return null;
  }
  return {
    executor: 'constant-arrival-rate', exec: 'storm', rate: STORM_RATE, timeUnit: '1s',
    startTime: `${WARMUP + STORM_AT}s`, duration: `${STORM_DURATION}s`,
    preAllocatedVUs: Math.min(STORM_MAX_VUS, STORM_RATE), maxVUs: STORM_MAX_VUS, gracefulStop: '30s',
  };
}

/** Cửa sổ của một thời điểm trong pha đo (giây kể từ đầu pha đo): trước, trong, sau cơn bão. */
export function stormWindow(secondsIntoMeasure) {
  if (secondsIntoMeasure < STORM_AT) {
    return 'before';
  }
  return secondsIntoMeasure < STORM_AT + STORM_DURATION ? 'during' : 'after';
}

function outcomeOf(status) {
  switch (status) {
    case 200: return 'ok';
    case 401: return 'rejected';
    case 429: return 'limited';
    case 503: return 'busy';
    default: return 'error';
  }
}

function randomInt(n) {
  return Math.floor(Math.random() * n);
}

/** Một lần đăng nhập của cơn bão. */
export function stormLogin() {
  const r = Math.random();
  let kind;
  let email;
  let password;
  let client;
  if (r < STORM_STUFFING) {
    kind = 'stuffing';
    email = targets[STORM_VICTIMS + randomInt(targets.length - STORM_VICTIMS)];
    password = `guess-${guess++}`;
    client = `bot-${randomInt(STORM_BOTS)}`;
  } else if (r < STORM_STUFFING + STORM_SPRAY) {
    kind = 'spray';
    email = targets[randomInt(STORM_VICTIMS)];
    password = `guess-${guess++}`;
    client = `spray-${randomInt(STORM_ADDRESSES)}`;
  } else {
    kind = 'rush';
    const u = users[randomInt(users.length)];
    email = u.email;
    password = PASSWORD;
    client = `user-${u.i}`;
  }
  const res = http.request('POST', `${API}/auth/login`, JSON.stringify({ email, password }), {
    headers: { 'Content-Type': 'application/json', [CLIENT_IP_HEADER]: client },
    tags: { phase: 'storm', kind, name: 'POST /auth/login' },
    timeout: '30s',
  });
  responses.add(1, { kind, outcome: outcomeOf(res.status) });
}

/** Mô tả cơn bão cho phần tóm tắt in ra màn hình. */
export function stormSummaryLines(metrics) {
  if (!ENABLED) {
    return [];
  }
  const lines = [];
  const p95 = (name) => {
    const m = metrics[name];
    return m && m.values['p(95)'] !== undefined ? `${m.values['p(95)'].toFixed(1)} ms` : '-';
  };
  lines.push(`  W2 p95 trước/trong/sau bão: ${p95('http_req_duration{phase:measure,window:before}')} / `
    + `${p95('http_req_duration{phase:measure,window:during}')} / ${p95('http_req_duration{phase:measure,window:after}')}`);
  for (const kind of STORM_KINDS) {
    const parts = [];
    for (const outcome of STORM_OUTCOMES) {
      const m = metrics[`storm_responses{kind:${kind},outcome:${outcome}}`];
      parts.push(`${outcome} ${m ? m.values.count : 0}`);
    }
    lines.push(`  bão ${kind.padEnd(8)} ${parts.join(', ')}; p95 ${p95(`http_req_duration{phase:storm,kind:${kind}}`)}`);
  }
  return lines;
}
