// W6 (B6, docs/ke-hoach-pha-2.md): một đợt EXPORT_COUNT yêu cầu xuất sơ đồ lớn (EXPORT_SIZE, mặc định L: 0,5-1,5 MB)
// rải đều trong EXPORT_SPREAD giây, từ giây EXPORT_AT của pha đo, chạy cùng W2 (docs/adr/0008-xuat-so-do-bat-dong-bo.md).
//   async (mặc định): POST /diagrams/{id}/exports, hỏi trạng thái theo Retry-After tới khi xong, rồi tải file
//   sync: GET /diagrams/{id}/export, vẽ ngay trong request (cách làm trước B6, app chạy diagramio.export.mode=sync)
// Mỗi yêu cầu một sơ đồ khác nhau, do chính chủ sơ đồ xuất. export_duration là thời gian từ lúc gửi yêu cầu tới lúc tải
// xong file, đúng thứ người dùng chờ; thời gian chờ trong hàng đợi và thời gian vẽ phía server lấy từ bảng export_jobs
// (bench/collect/pg_stats.sh). Request của đợt xuất có pha riêng (export), không lẫn vào số liệu của W2.
import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { SharedArray } from 'k6/data';
import { Counter, Trend } from 'k6/metrics';
import {
  API, EXPORT_AT, EXPORT_COUNT, EXPORT_FORMAT, EXPORT_MODE, EXPORT_OUTCOMES, EXPORT_SIZE, EXPORT_SPREAD,
  EXPORT_TIMEOUT, FIXTURES, WARMUP,
} from './config.js';

const ENABLED = EXPORT_COUNT > 0;

// Sơ đồ được xuất: các sơ đồ cỡ EXPORT_SIZE của user W2 (dữ liệu nhỏ của ma trận quick có thể không có, thì lấy mọi cỡ)
const targets = ENABLED ? new SharedArray('export_targets', () => {
  const all = JSON.parse(open(`${FIXTURES}/diagrams.json`));
  const sized = all.filter((d) => d.c === EXPORT_SIZE);
  return (sized.length > 0 ? sized : all).map((d) => ({ id: d.id, o: d.o }));
}) : [];

const duration = new Trend('export_duration', true);
const outcomes = new Counter('export_jobs');

/** Kịch bản k6 của đợt xuất (chạy song song với kịch bản chính), hoặc null nếu không có. */
export function exportScenario() {
  if (!ENABLED) {
    return null;
  }
  // Lần lặp thứ i bắt đầu ở i × EXPORT_SPREAD / EXPORT_COUNT. Kịch bản dừng nửa khoảng trước EXPORT_SPREAD: để đủ
  // EXPORT_SPREAD thì k6 có thể bắt đầu thêm một lần ở đúng cuối, lần đó không có VU rảnh (bản đồng bộ giữ cả 30 VU
  // trong lúc vẽ) và bị đếm là iteration bị bỏ (phiên b6)
  const interval = (EXPORT_SPREAD * 1000) / EXPORT_COUNT;
  return {
    executor: 'constant-arrival-rate', exec: 'exportBurst', rate: EXPORT_COUNT, timeUnit: `${EXPORT_SPREAD}s`,
    startTime: `${WARMUP + EXPORT_AT}s`, duration: `${Math.round(EXPORT_SPREAD * 1000 - interval / 2)}ms`,
    preAllocatedVUs: EXPORT_COUNT, maxVUs: EXPORT_COUNT, gracefulStop: `${EXPORT_TIMEOUT + 10}s`,
  };
}

function params(token, kind, name, extra = {}) {
  return Object.assign({
    headers: { Authorization: `Bearer ${token}` },
    tags: { phase: 'export', kind, name },
  }, extra);
}

function retryAfter(res) {
  const seconds = parseInt(res.headers['Retry-After'], 10);
  return isNaN(seconds) || seconds < 1 ? 1 : seconds;
}

function finish(outcome, started) {
  outcomes.add(1, { outcome });
  if (outcome === 'done') {
    duration.add(Date.now() - started);
  }
}

function outcomeOf(status) {
  if (status === 0) {
    return 'timeout';
  }
  return status === 429 ? 'rejected' : 'failed';
}

/** Một yêu cầu xuất, từ lúc gửi tới lúc tải xong file. */
export function exportOne(data) {
  // Phòng khi k6 vẫn bắt đầu thêm một lần lặp (xem exportScenario): chỉ EXPORT_COUNT lần đầu gửi yêu cầu
  if (exec.scenario.iterationInTest >= EXPORT_COUNT) {
    return;
  }
  const target = targets[exec.scenario.iterationInTest % targets.length];
  const token = data.tokens[target.o];
  const started = Date.now();
  const deadline = started + EXPORT_TIMEOUT * 1000;

  if (EXPORT_MODE === 'sync') {
    const res = http.get(`${API}/diagrams/${target.id}/export?format=${EXPORT_FORMAT}`,
      params(token, 'request', 'GET /diagrams/<id>/export', { timeout: `${EXPORT_TIMEOUT}s` }));
    finish(res.status === 200 ? 'done' : outcomeOf(res.status), started);
    return;
  }

  const accepted = http.post(`${API}/diagrams/${target.id}/exports`, JSON.stringify({ format: EXPORT_FORMAT }),
    params(token, 'request', 'POST /diagrams/<id>/exports', {
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, responseType: 'text',
    }));
  if (accepted.status !== 202) {
    finish(outcomeOf(accepted.status), started);
    return;
  }
  const location = accepted.headers.Location;
  let wait = retryAfter(accepted);
  for (;;) {
    if (Date.now() + wait * 1000 > deadline) {
      finish('timeout', started);
      return;
    }
    sleep(wait);
    const status = http.get(location, params(token, 'poll', 'GET /exports/<id>', { responseType: 'text' }));
    if (status.status !== 200) {
      if (status.status === 0 || status.status >= 500) {
        wait = 1;   // mạng hay app trục trặc: hỏi lại, job vẫn nằm trong hàng đợi
        continue;
      }
      finish('failed', started);
      return;
    }
    const state = status.json('status');
    if (state === 'done') {
      const file = http.get(status.json('downloadUrl'), params(token, 'download', 'GET /exports/<id>/file',
        { timeout: `${EXPORT_TIMEOUT}s` }));
      finish(file.status === 200 ? 'done' : outcomeOf(file.status), started);
      return;
    }
    if (state === 'failed') {
      finish('failed', started);
      return;
    }
    wait = retryAfter(status);
  }
}

/** Mô tả đợt xuất cho phần tóm tắt in ra màn hình. */
export function exportSummaryLines(metrics) {
  if (!ENABLED) {
    return [];
  }
  const value = (name, key) => {
    const m = metrics[name];
    return m && m.values[key] !== undefined ? m.values[key] : undefined;
  };
  const ms = (v) => (v === undefined ? '-' : `${v.toFixed(0)} ms`);
  const p95 = (name) => ms(value(name, 'p(95)'));
  const lines = [`  W2 p95 trước/trong/sau đợt xuất: ${p95('http_req_duration{phase:measure,window:before}')} / `
    + `${p95('http_req_duration{phase:measure,window:during}')} / ${p95('http_req_duration{phase:measure,window:after}')}`];
  const counts = EXPORT_OUTCOMES.map((o) => `${o} ${value(`export_jobs{outcome:${o}}`, 'count') || 0}`);
  lines.push(`  xuất ${EXPORT_MODE} ${EXPORT_COUNT} × ${EXPORT_FORMAT}: ${counts.join(', ')}; thời gian tới khi có file `
    + `p50 ${ms(value('export_duration', 'med'))}, p95 ${ms(value('export_duration', 'p(95)'))}, `
    + `max ${ms(value('export_duration', 'max'))}`);
  return lines;
}
