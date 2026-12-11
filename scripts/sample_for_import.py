# -*- coding: utf-8 -*-
"""从全量图 JSON 采样出一份适合通过 HTTP 导入的版本。

全量 27 万边、33MB，直接 POST 会撞后端的请求体上限。
采样到约 6 万边（每用户 10 条高分），既保留真实关系结构，又能一次导入。
"""
import io, json, os, random
SRC = r"data/processed/movielens-graph.json"
OUT = r"data/processed/movielens-import.json"
PER_USER = 10
random.seed(20260101)

ds = json.load(io.open(SRC, encoding='utf-8'))
edges = ds['genericEdges']
by_user = {}
for e in edges:
    by_user.setdefault(e['fromId'], []).append(e)

picked = []
for u, rows in by_user.items():
    rows.sort(key=lambda x: -x.get('props', {}).get('rating', 0))
    picked.extend(rows[:PER_USER])
print('采样边数', len(picked))

used_students = {e['fromId'] for e in picked}
used_courses = {e['toId'] for e in picked}
nodes = {
    'Student': [n for n in ds['genericNodes']['Student'] if n['id'] in used_students],
    'Course': [n for n in ds['genericNodes']['Course'] if n['id'] in used_courses],
}
out = {'genericNodes': nodes, 'genericIdPrefixes': ds['genericIdPrefixes'], 'genericEdges': picked}
io.open(OUT, "w", encoding="utf-8").write(json.dumps(out, ensure_ascii=False))
sz = os.path.getsize(OUT)/1048576
print('导入 JSON: %.2f MB | 节点 %d+%d | 边 %d' % (sz, len(nodes['Student']), len(nodes['Course']), len(picked)))