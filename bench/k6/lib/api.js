// Gửi request tới DiagramIO kèm tag để k6 tách số liệu theo pha (warm-up/đo), thao tác (op) và endpoint.
import http from 'k6/http';
import { sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { API, CLIENT_IP_HEADER, PASSWORD } from './config.js';
import { phaseTags } from './run.js';

export { PASSWORD };

// 2xx và 304 là phản hồi đúng; mọi mã khác được tính vào http_req_failed
http.setResponseCallback(http.expectedStatuses({ min: 200, max: 299 }, 304));

// Đếm mã trạng thái trong pha đo, để báo cáo biết lỗi là loại gì
const statusCounters = {
  304: new Counter('resp_304'),
  409: new Counter('resp_409'),
  '4xx': new Counter('resp_4xx_other'),
  '5xx': new Counter('resp_5xx'),
  none: new Counter('resp_no_response'),
};

function countStatus(status) {
  if (status === 304 || status === 409) {
    statusCounters[status].add(1);
  } else if (status >= 500) {
    statusCounters['5xx'].add(1);
  } else if (status >= 400) {
    statusCounters['4xx'].add(1);
  } else if (status === 0) {
    statusCounters.none.add(1);
  }
}

/** Tag, header và tham số của một request (dùng chung cho call và callAsync). */
function prepare(method, route, { op, body = null, token = null, shareToken = null, ifNoneMatch = null,
  readBody = false, client = null, tags: extraTags = null } = {}) {
  const tags = phaseTags();
  tags.op = op;
  tags.name = `${method} ${route}`;
  if (extraTags) {
    Object.assign(tags, extraTags);   // ví dụ cỡ sơ đồ của kịch bản sinh lịch sử (history.js)
  }
  const headers = {};
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (shareToken) {
    headers['X-Share-Token'] = shareToken;
  }
  if (ifNoneMatch) {
    headers['If-None-Match'] = ifNoneMatch;
  }
  if (client) {
    headers[CLIENT_IP_HEADER] = client;   // địa chỉ client giả lập (B5)
  }
  if (body !== null) {
    headers['Content-Type'] = 'application/json';
  }
  const params = { headers, tags };
  if (readBody) {
    params.responseType = 'text';
  }
  return params;
}

/**
 * Một request. route là mẫu đường dẫn không chứa id (ví dụ "/diagrams/<id>") để k6 gom số liệu theo endpoint
 * thay vì theo từng URL. Body chỉ được đọc khi readBody = true (mặc định k6 bỏ body để đỡ CPU). tags là tag thêm
 * cho request, ví dụ cỡ sơ đồ.
 */
export function call(method, route, path, options = {}) {
  const params = prepare(method, route, options);
  const res = http.request(method, `${API}${path}`, options.body === undefined ? null : options.body, params);
  if (params.tags.phase === 'measure') {
    countStatus(res.status);
  }
  return res;
}

/**
 * Như call nhưng không chặn VU: trả Promise của response. Dùng khi VU còn phải nhận tin trên WebSocket trong lúc
 * request đang chạy (W4, collab.js): request đồng bộ giữ cả vòng sự kiện của VU lại.
 */
export function callAsync(method, route, path, options = {}) {
  const params = prepare(method, route, options);
  return http.asyncRequest(method, `${API}${path}`, options.body === undefined ? null : options.body, params)
    .then((res) => {
      if (params.tags.phase === 'measure') {
        countStatus(res.status);
      }
      return res;
    });
}

/** Số giây server bảo chờ trước khi thử lại (429, 503 của B5), ít nhất 1. */
export function retryAfter(res) {
  const seconds = parseInt(res.headers['Retry-After'], 10);
  return isNaN(seconds) || seconds < 1 ? 1 : seconds;
}

/**
 * Đăng nhập trước khi đo (trong setup), song song từng nhóm nhỏ; trả access token theo thứ tự users. Mỗi user đăng
 * nhập từ một địa chỉ riêng (header CLIENT_IP_HEADER), như các client thật; bị giới hạn (429) hay bulkhead của BCrypt
 * đầy (503) thì chờ Retry-After rồi thử lại.
 */
export function loginAll(users) {
  const tokens = new Array(users.length);
  const batch = 10;
  let pending = users.map((u, i) => i);
  for (let round = 1; pending.length > 0; round++) {
    if (round > 10) {
      throw new Error(`${pending.length} user vẫn chưa đăng nhập được sau 10 lượt (429/503)`);
    }
    const retry = [];
    let wait = 0;
    for (let start = 0; start < pending.length; start += batch) {
      const slice = pending.slice(start, start + batch);
      const responses = http.batch(slice.map((i) => ['POST', `${API}/auth/login`,
        JSON.stringify({ email: users[i].email, password: PASSWORD }), {
          headers: { 'Content-Type': 'application/json', [CLIENT_IP_HEADER]: `setup-${i}` }, responseType: 'text',
          tags: { phase: 'setup', op: 'login', name: 'POST /auth/login' },
        }]));
      for (let k = 0; k < responses.length; k++) {
        const res = responses[k];
        if (res.status === 200) {
          tokens[slice[k]] = res.json('accessToken');
        } else if (res.status === 429 || res.status === 503) {
          retry.push(slice[k]);
          wait = Math.max(wait, retryAfter(res));
        } else {
          throw new Error(`đăng nhập ${users[slice[k]].email} thất bại: ${res.status} ${res.body}`);
        }
      }
    }
    if (retry.length > 0) {
      console.warn(`${retry.length} lần đăng nhập bị từ chối tạm (429/503), thử lại sau ${Math.min(wait, 30)} giây`);
      sleep(Math.min(wait, 30));
    }
    pending = retry;
  }
  return tokens;
}
