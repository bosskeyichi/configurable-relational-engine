// ============================================================================
// Neo4j 约束与索引（依据 docs/数据库设计.md §12.3 与 docs/架构设计.md §6.1）
//
// 归属：T4c（graph）—— graph-service 是 Neo4j 唯一写者（项目负责人裁决 Q-D1 / ADR-07）
// 执行：docker exec -i campus-neo4j cypher-shell -u neo4j -p campus123456 < 01-constraints.cypher
// 幂等：全部使用 IF NOT EXISTS，可重复执行
// ============================================================================

// ---------- 唯一约束 ----------
CREATE CONSTRAINT student_id IF NOT EXISTS FOR (s:Student) REQUIRE s.studentId IS UNIQUE;
CREATE CONSTRAINT course_id  IF NOT EXISTS FOR (c:Course)  REQUIRE c.courseId  IS UNIQUE;
CREATE CONSTRAINT teacher_id IF NOT EXISTS FOR (t:Teacher) REQUIRE t.teacherId IS UNIQUE;
CREATE CONSTRAINT club_id    IF NOT EXISTS FOR (c:Club)    REQUIRE c.clubId    IS UNIQUE;
CREATE CONSTRAINT dorm_id    IF NOT EXISTS FOR (d:Dorm)    REQUIRE d.dormId    IS UNIQUE;
CREATE CONSTRAINT dept_id    IF NOT EXISTS FOR (d:Dept)    REQUIRE d.deptId    IS UNIQUE;
CREATE CONSTRAINT major_id   IF NOT EXISTS FOR (m:Major)   REQUIRE m.majorId   IS UNIQUE;

// 关系唯一性：同一学生对同一课程只保留一条 TAKES 记录
CREATE CONSTRAINT takes_unique IF NOT EXISTS
FOR ()-[r:TAKES]-() REQUIRE r.id IS UNIQUE;

// ---------- 查询索引（对齐 API §4.1 的检索维度） ----------
CREATE INDEX student_dept        IF NOT EXISTS FOR (s:Student) ON (s.deptId);
CREATE INDEX student_community   IF NOT EXISTS FOR (s:Student) ON (s.communityLabel);
CREATE INDEX student_class       IF NOT EXISTS FOR (s:Student) ON (s.classId);
CREATE INDEX student_potential   IF NOT EXISTS FOR (s:Student) ON (s.potentialScore);
CREATE INDEX course_dept         IF NOT EXISTS FOR (c:Course)  ON (c.deptId);
CREATE INDEX course_type         IF NOT EXISTS FOR (c:Course)  ON (c.courseType);
CREATE INDEX club_category       IF NOT EXISTS FOR (c:Club)    ON (c.category);
CREATE INDEX dorm_building       IF NOT EXISTS FOR (d:Dorm)    ON (d.building);

// ---------- 全局 id 冗余索引（接口出参统一用 gid，如 S:20210001） ----------
CREATE INDEX student_gid IF NOT EXISTS FOR (s:Student) ON (s.gid);
CREATE INDEX course_gid  IF NOT EXISTS FOR (c:Course)  ON (c.gid);
CREATE INDEX teacher_gid IF NOT EXISTS FOR (t:Teacher) ON (t.gid);
CREATE INDEX club_gid    IF NOT EXISTS FOR (c:Club)    ON (c.gid);
CREATE INDEX dorm_gid    IF NOT EXISTS FOR (d:Dorm)    ON (d.gid);
CREATE INDEX dept_gid    IF NOT EXISTS FOR (d:Dept)    ON (d.gid);
CREATE INDEX major_gid   IF NOT EXISTS FOR (m:Major)   ON (m.gid);

// ---------- 初始化后可自查 ----------
// SHOW CONSTRAINTS;
// SHOW INDEXES;
