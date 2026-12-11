// ============================================================================
// Neo4j 全量图导入（学生-课程-教师-社团-宿舍-院系 六类实体 + 八类关系）
//
// 归属：T4c（graph）—— graph-service 是 Neo4j 唯一写者（项目负责人裁决 Q-D1 / ADR-07），
//       本脚本是"由 Spark 导出 CSV 后的一次性全量重建"路径，由运维在 graph-service
//       停机窗口执行；日常增量一律走 Kafka campus.graph.sync。
//
// 前置：Spark 作业把关系导出到 /var/lib/neo4j/import/ 目录（见 spark/README.md）
//   students.csv       studentId,name,deptId,deptName,classId,grade,potentialScore,activityLevel,communityLabel
//   courses.csv        courseId,name,credit,deptId,courseType
//   teachers.csv       teacherId,name,deptId,title
//   clubs.csv          clubId,name,category,memberCount
//   dorms.csv          dormId,building,room,gender
//   depts.csv          deptId,name
//   majors.csv         majorId,name,deptId
//   takes.csv          studentId,courseId,term,score,isFail
//   teaches.csv        teacherId,courseId,term
//   joins.csv          studentId,clubId,joinAt,role
//   lives_in.csv       studentId,dormId,since
//   belongs_to.csv     studentId,majorId
//   course_dept.csv    courseId,deptId
//   prerequisite.csv   courseId,preCourseId
//
// 执行：docker exec -i campus-neo4j cypher-shell -u neo4j -p campus123456 < 02-load-all.cypher
// ============================================================================

// ---------- 0. 先建约束（幂等） ----------
CREATE CONSTRAINT student_id IF NOT EXISTS FOR (s:Student) REQUIRE s.studentId IS UNIQUE;
CREATE CONSTRAINT course_id  IF NOT EXISTS FOR (c:Course)  REQUIRE c.courseId  IS UNIQUE;
CREATE CONSTRAINT teacher_id IF NOT EXISTS FOR (t:Teacher) REQUIRE t.teacherId IS UNIQUE;
CREATE CONSTRAINT club_id    IF NOT EXISTS FOR (c:Club)    REQUIRE c.clubId    IS UNIQUE;
CREATE CONSTRAINT dorm_id    IF NOT EXISTS FOR (d:Dorm)    REQUIRE d.dormId    IS UNIQUE;
CREATE CONSTRAINT dept_id    IF NOT EXISTS FOR (d:Dept)    REQUIRE d.deptId    IS UNIQUE;
CREATE CONSTRAINT major_id   IF NOT EXISTS FOR (m:Major)   REQUIRE m.majorId   IS UNIQUE;

// ---------- 1. 节点：院系 / 专业 ----------
LOAD CSV WITH HEADERS FROM 'file:///depts.csv' AS row
MERGE (d:Dept {deptId: toInteger(row.deptId)})
SET d.name = row.name, d.gid = 'DP:' + row.deptId;

LOAD CSV WITH HEADERS FROM 'file:///majors.csv' AS row
MERGE (m:Major {majorId: toInteger(row.majorId)})
SET m.name = row.name, m.deptId = toInteger(row.deptId), m.gid = 'M:' + row.majorId;

// ---------- 2. 节点：学生（含画像快照，供 G6 展示） ----------
LOAD CSV WITH HEADERS FROM 'file:///students.csv' AS row
MERGE (s:Student {studentId: toInteger(row.studentId)})
SET s.name            = row.name,
    s.deptId          = toInteger(row.deptId),
    s.deptName        = row.deptName,
    s.classId         = toInteger(row.classId),
    s.grade           = row.grade,
    s.potentialScore  = toFloat(row.potentialScore),
    s.activityLevel   = row.activityLevel,
    s.communityLabel  = row.communityLabel,
    s.gid             = 'S:' + row.studentId;

// ---------- 3. 节点：教师 / 课程 / 社团 / 宿舍 ----------
LOAD CSV WITH HEADERS FROM 'file:///teachers.csv' AS row
MERGE (t:Teacher {teacherId: toInteger(row.teacherId)})
SET t.name = row.name, t.deptId = toInteger(row.deptId), t.title = row.title,
    t.gid = 'T:' + row.teacherId;

LOAD CSV WITH HEADERS FROM 'file:///courses.csv' AS row
MERGE (c:Course {courseId: toInteger(row.courseId)})
SET c.name = row.name, c.credit = toFloat(row.credit), c.deptId = toInteger(row.deptId),
    c.courseType = row.courseType, c.gid = 'C:' + row.courseId;

LOAD CSV WITH HEADERS FROM 'file:///clubs.csv' AS row
MERGE (b:Club {clubId: toInteger(row.clubId)})
SET b.name = row.name, b.category = row.category, b.memberCount = toInteger(row.memberCount),
    b.gid = 'B:' + row.clubId;

LOAD CSV WITH HEADERS FROM 'file:///dorms.csv' AS row
MERGE (d:Dorm {dormId: toInteger(row.dormId)})
SET d.building = row.building, d.room = row.room, d.gender = row.gender,
    d.gid = 'D:' + row.dormId;

// ---------- 4. 关系：TAKES（选课，60 万量级） ----------
LOAD CSV WITH HEADERS FROM 'file:///takes.csv' AS row
MATCH (s:Student {studentId: toInteger(row.studentId)})
MATCH (c:Course  {courseId: toInteger(row.courseId)})
MERGE (s)-[r:TAKES {term: row.term}]->(c)
SET r.score = toFloat(row.score), r.isFail = (row.isFail = '1');

// ---------- 5. 关系：TEACHES ----------
LOAD CSV WITH HEADERS FROM 'file:///teaches.csv' AS row
MATCH (t:Teacher {teacherId: toInteger(row.teacherId)})
MATCH (c:Course  {courseId: toInteger(row.courseId)})
MERGE (t)-[r:TEACHES {term: row.term}]->(c);

// ---------- 6. 关系：JOINS ----------
LOAD CSV WITH HEADERS FROM 'file:///joins.csv' AS row
MATCH (s:Student {studentId: toInteger(row.studentId)})
MATCH (b:Club    {clubId: toInteger(row.clubId)})
MERGE (s)-[r:JOINS]->(b)
SET r.joinAt = row.joinAt, r.role = row.role;

// ---------- 7. 关系：LIVES_IN ----------
LOAD CSV WITH HEADERS FROM 'file:///lives_in.csv' AS row
MATCH (s:Student {studentId: toInteger(row.studentId)})
MATCH (d:Dorm    {dormId: toInteger(row.dormId)})
MERGE (s)-[r:LIVES_IN]->(d)
SET r.since = row.since;

// ---------- 8. 关系：BELONGS_TO / IN_DEPT / PREREQUISITE ----------
LOAD CSV WITH HEADERS FROM 'file:///belongs_to.csv' AS row
MATCH (s:Student {studentId: toInteger(row.studentId)})
MATCH (m:Major   {majorId: toInteger(row.majorId)})
MERGE (s)-[:BELONGS_TO]->(m);

LOAD CSV WITH HEADERS FROM 'file:///course_dept.csv' AS row
MATCH (c:Course {courseId: toInteger(row.courseId)})
MATCH (d:Dept   {deptId: toInteger(row.deptId)})
MERGE (c)-[:IN_DEPT]->(d);

LOAD CSV WITH HEADERS FROM 'file:///prerequisite.csv' AS row
MATCH (c:Course {courseId: toInteger(row.courseId)})
MATCH (p:Course {courseId: toInteger(row.preCourseId)})
MERGE (c)-[:PREREQUISITE]->(p);

// ---------- 9. 派生：ROOMMATE（同宿舍两人互为室友，双向 6 万条） ----------
MATCH (a:Student)-[:LIVES_IN]->(d:Dorm)<-[:LIVES_IN]-(b:Student)
WHERE a.studentId < b.studentId
MATCH (a)-[:LIVES_IN]->(d2:Dorm)
WITH a, b, d AS dorm
MERGE (a)-[r1:ROOMMATE]->(b) SET r1.dormId = dorm.dormId
MERGE (b)-[r2:ROOMMATE]->(a) SET r2.dormId = dorm.dormId;

// ---------- 10. 导入后自检 ----------
// MATCH (n) RETURN labels(n)[0] AS label, count(*) AS cnt ORDER BY cnt DESC;
// MATCH ()-[r]->() RETURN type(r) AS rel, count(*) AS cnt ORDER BY cnt DESC;
