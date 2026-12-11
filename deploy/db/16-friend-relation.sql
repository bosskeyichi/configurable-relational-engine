-- 好友关系（三场景隔离）
--
-- 为什么建在 campus_notify 而不是各场景库：好友是「谁能给谁发消息」的社交关系，
-- 与业务数据无关；消息表 direct_message 也在这里，两者必须同库才能做「仅好友可发」的校验。
-- 场景隔离靠 scene_id 列，与消息同一口径。
CREATE TABLE IF NOT EXISTS friend_relation (
    id         BIGSERIAL PRIMARY KEY,
    scene_id   VARCHAR(32) NOT NULL,
    user_id    BIGINT      NOT NULL,
    friend_id  BIGINT      NOT NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT NOW()
);

-- 双向关系存两行：查询「我的好友」时只按 user_id 查，避免每次 OR 两个方向
CREATE UNIQUE INDEX IF NOT EXISTS uk_friend_relation
    ON friend_relation (scene_id, user_id, friend_id);

CREATE INDEX IF NOT EXISTS idx_friend_relation_user
    ON friend_relation (scene_id, user_id, created_at DESC);

-- 防止自加好友：数据库层拦一道，应用层也要拦（错误提示更友好）
ALTER TABLE friend_relation DROP CONSTRAINT IF EXISTS ck_friend_not_self;
ALTER TABLE friend_relation ADD CONSTRAINT ck_friend_not_self CHECK (user_id <> friend_id);
