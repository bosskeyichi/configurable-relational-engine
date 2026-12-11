/**
 * 本地 Ollama 测试替身（T4d 自测用，非生产代码）。
 *
 * 用途：在未拉取 qwen2.5 模型（数 GB 下载）的机器上，验证 ai-service 的完整链路：
 *   HTTP → ModelRouter(健康检查/降级) → SqlGuard 四层校验 → 只读执行 → 响应体
 *
 * 启动：node tools/mock-ollama.js  （监听 11434，与真实 Ollama 端口一致）
 * 生产环境不启动本脚本；真实部署用 ollama serve。
 */
const http = require('http');

const RULES = [
  { kw: ['学院', '分布', '人数'], sql: 'SELECT dept_name, COUNT(*) AS c FROM v_student_portrait GROUP BY dept_name ORDER BY c DESC LIMIT 200' },
  { kw: ['课程', '热门'], sql: 'SELECT course_name, select_count FROM v_course_popularity ORDER BY select_count DESC LIMIT 10' },
  { kw: ['预警'], sql: 'SELECT biz_date, warning_count, closed_count FROM v_warning_stats ORDER BY biz_date DESC LIMIT 50' },
  { kw: ['消费'], sql: 'SELECT biz_date, consume_total FROM v_consume_daily ORDER BY biz_date DESC LIMIT 30' },
  { kw: ['借阅', '图书'], sql: 'SELECT category, borrow_count FROM v_borrow_category ORDER BY borrow_count DESC LIMIT 10' },
  { kw: ['社团'], sql: 'SELECT club_name, member_count FROM v_club_stats ORDER BY member_count DESC LIMIT 10' },
  { kw: ['gpa', '绩点', '成绩'], sql: 'SELECT dept_name, avg_gpa FROM v_dept_stats ORDER BY avg_gpa DESC LIMIT 20' }
];

function pick(userMsg) {
  if (/drop|delete|update|insert/i.test(userMsg)) {
    return 'SELECT * FROM v_student_portrait; DROP TABLE demo_student';
  }
  const hit = RULES.find((r) => r.kw.some((k) => userMsg.includes(k)));
  return hit ? hit.sql : 'SELECT student_id, name, gpa FROM v_student_portrait LIMIT 20';
}

const server = http.createServer((req, res) => {
  if (req.url.startsWith('/api/tags')) {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ models: [{ name: 'qwen2.5:7b-instruct-q4_K_M' }, { name: 'qwen2.5:3b-instruct-q4_K_M' }] }));
    return;
  }
  if (req.url.startsWith('/api/chat')) {
    let body = '';
    req.on('data', (c) => { body += c; });
    req.on('end', () => {
      let userMsg = '';
      try {
        const j = JSON.parse(body);
        const user = (j.messages || []).find((m) => m.role === 'user');
        userMsg = user ? user.content : '';
      } catch (e) { /* ignore */ }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ model: 'qwen2.5:7b-instruct-q4_K_M', message: { role: 'assistant', content: pick(userMsg) }, done: true }));
    });
    return;
  }
  res.writeHead(404); res.end();
});

server.listen(11434, '127.0.0.1', () => {
  console.log('[mock-ollama] listening on http://127.0.0.1:11434');
});
