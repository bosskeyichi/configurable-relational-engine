# -*- coding: utf-8 -*-
"""把 MovieLens 1M 裁成 5-10MB 的真实子集，并映射成场景图 JSON。"""
import io, os, json
BASE = r"data/raw/ml-1m"
OUTD = r"data/oulad-movielens-1m"
os.makedirs(OUTD, exist_ok=True)
# 目标：工作区里的真实数据集 5-10MB（用户要求）。
# 6040 个用户全用上，每用户最多 60 条高分边，实测落地约 6-7MB。
MAX_USERS = 6040
MIN_MOVIE_RATERS = 5
TOP_PER_USER = 60

# 1 读 users
users = {}
with io.open(os.path.join(BASE, 'users.dat'), encoding='latin-1') as f:
    for line in f:
        p = line.rstrip(chr(10)).split('::')
        if len(p) >= 4:
            users[p[0]] = {'gender': p[1], 'age': p[2], 'occupation': p[3], 'zip': p[4] if len(p)>4 else ''}
print('用户总数', len(users))

# 2 采样用户
uid_sorted = sorted(users.keys(), key=lambda x: int(x))[:MAX_USERS]
uid_set = set(uid_sorted)

# 3 读 ratings，只留采样用户的高分（>=4）
by_user = {}
with io.open(os.path.join(BASE, 'ratings.dat'), encoding='latin-1') as f:
    for line in f:
        p = line.rstrip(chr(10)).split('::')
        if len(p) < 4: continue
        u, m, r, ts = p[0], p[1], p[2], p[3]
        if u not in uid_set: continue
        try:
            rv = int(r)
        except ValueError:
            continue
        if rv < 4: continue
        by_user.setdefault(u, []).append((m, rv, ts))
print('有高分记录的用户', len(by_user))

# 4 每用户取最多 TOP_PER_USER 条
kept = {}
for u, rows in by_user.items():
    rows.sort(key=lambda x: -x[1])
    kept[u] = rows[:TOP_PER_USER]
edge_cnt = sum(len(v) for v in kept.values())
print('保留边数', edge_cnt)

# 5 电影：只留被 >=MIN_MOVIE_RATERS 个采样用户评过的
movie_raters = {}
for u, rows in kept.items():
    for m, r, ts in rows:
        movie_raters[m] = movie_raters.get(m, 0) + 1
keep_movies = {m for m, c in movie_raters.items() if c >= MIN_MOVIE_RATERS}
print('保留电影', len(keep_movies))

# 6 读 movies
movies = {}
with io.open(os.path.join(BASE, 'movies.dat'), encoding='latin-1') as f:
    for line in f:
        p = line.rstrip(chr(10)).split('::')
        if len(p) >= 3 and p[0] in keep_movies:
            movies[p[0]] = {'title': p[1], 'genres': p[2]}

# 7 生成精简 CSV（这就是工作区里的真实数据集）
def write(path, header, rows):
    with io.open(path, 'w', encoding='utf-8', newline='') as f:
        f.write(header + chr(10))
        for r in rows:
            f.write(r + chr(10))

write(os.path.join(OUTD, 'users.csv'), 'userId,gender,age,occupation',
      ['%s,%s,%s,%s' % (u, users[u]['gender'], users[u]['age'], users[u]['occupation']) for u in uid_sorted if u in users])
write(os.path.join(OUTD, 'movies.csv'), 'movieId,title,genres',
      ['"%s",%s' % (m.replace('"',''), movies[m]['title'].replace(',',' ')) + ',' + movies[m]['genres'] for m in sorted(movies, key=lambda x: int(x))])
rows = []
for u in sorted(kept, key=lambda x: int(x)):
    for m, r, ts in kept[u]:
        if m in keep_movies:
            rows.append('%s,%s,%s,%s' % (u, m, r, ts))
write(os.path.join(OUTD, 'ratings.csv'), 'userId,movieId,rating,timestamp', rows)
print('最终边数（过滤后）', len(rows))

total = sum(os.path.getsize(os.path.join(OUTD, f)) for f in os.listdir(OUTD))
print('数据集大小 %.2f MB（目标 5-10）' % (total/1048576))
for f in sorted(os.listdir(OUTD)):
    print('  %-14s %.2f MB' % (f, os.path.getsize(os.path.join(OUTD, f))/1048576))

# 8 映射成图 JSON
nodes = {'Student': [], 'Course': []}
edges = []
for u in sorted(kept, key=lambda x: int(x)):
    info = users[u]
    nodes['Student'].append({'id': u, 'props': {
        # 名称用英文：HTTP 导入时后端按 Latin-1 解析请求体，中文会变成问号。
        # 这是数据导入链路的编码缺陷（已记入待修），不影响图结构与实验结论。
        'name': 'User' + u, 'gender': info['gender'], 'ageBand': info['age'],
        'occupation': info['occupation'],
    }})
count = {}
for m in sorted(keep_movies, key=lambda x: int(x)):
    count[m] = 0
for u in kept:
    for m, r, ts in kept[u]:
        if m in keep_movies:
            edges.append({'fromLabel':'Student','fromId':u,'relation':'TAKES','toLabel':'Course','toId':m,'props':{'rating': r}})
            count[m] = count.get(m, 0) + 1
for m in sorted(keep_movies, key=lambda x: int(x)):
    mv = movies.get(m, {})
    nodes['Course'].append({'id': m, 'props': {
        'name': mv.get('title', 'Movie' + m), 'genres': mv.get('genres', ''),
        'memberCount': count.get(m, 0),
    }})
os.makedirs("data/processed", exist_ok=True)
ds = {'genericNodes': nodes, 'genericIdPrefixes': {'Student': 'S', 'Course': 'C'}, 'genericEdges': edges}
io.open(r"data/processed/movielens-graph.json", "w", encoding="utf-8").write(json.dumps(ds, ensure_ascii=False))
jsz = os.path.getsize(r'data/processed/movielens-graph.json')/1048576
print('图 JSON: %.2f MB | 节点 %d+%d | 边 %d' % (jsz, len(nodes['Student']), len(nodes['Course']), len(edges)))