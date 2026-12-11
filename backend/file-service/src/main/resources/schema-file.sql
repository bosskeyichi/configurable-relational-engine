-- campus_file 表结构（docs/数据库设计.md §9，冻结契约）
-- H2 与 MySQL 8 通用语法子集：不使用 JSON 类型、不使用 MySQL 专有 ON UPDATE 子句，
-- updated_at 由应用层写入，便于同一份脚本在自检档与生产档共用。

CREATE TABLE IF NOT EXISTS file_object (
  id            BIGINT       NOT NULL  PRIMARY KEY,
  file_name     VARCHAR(255) NOT NULL,
  object_key    VARCHAR(255) NOT NULL,
  bucket        VARCHAR(64)  NOT NULL,
  size          BIGINT       NOT NULL,
  mime_type     VARCHAR(64)  NOT NULL,
  biz_type      VARCHAR(16)  NOT NULL,
  biz_id        VARCHAR(64),
  uploader_id   BIGINT       NOT NULL,
  thumb_key     VARCHAR(255),
  md5           CHAR(32),
  is_deleted    SMALLINT      NOT NULL DEFAULT 0,
  created_at    TIMESTAMP    NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_file_uploader ON file_object (uploader_id);
CREATE INDEX IF NOT EXISTS idx_file_md5 ON file_object (md5);

CREATE TABLE IF NOT EXISTS upload_quota (
  user_id     BIGINT    NOT NULL PRIMARY KEY,
  used_bytes  BIGINT    NOT NULL DEFAULT 0,
  limit_bytes BIGINT    NOT NULL DEFAULT 209715200,
  file_count  INT       NOT NULL DEFAULT 0,
  updated_at  TIMESTAMP NOT NULL
);
