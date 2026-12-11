package com.campus.file.repository;

import com.campus.file.config.FileProperties;
import com.campus.file.domain.FileObject;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/**
 * file_object 与 upload_quota 的读写。
 *
 * <p>配额用一条 UPSERT 语义的 SQL 维护（先更新、影响行数为 0 再插入），
 * 不走"先查后写"——那样在并发上传下会超卖配额。判断是否超额在 SQL 的 WHERE 里完成，
 * 数据库返回的影响行数就是"是否真的占到额度"的唯一事实。
 */
@Repository
public class FileRepository {

    private static final RowMapper<FileObject> ROW_MAPPER = (rs, rowNum) -> {
        FileObject o = new FileObject();
        o.setId(rs.getLong("id"));
        o.setFileName(rs.getString("file_name"));
        o.setObjectKey(rs.getString("object_key"));
        o.setBucket(rs.getString("bucket"));
        o.setSize(rs.getLong("size"));
        o.setMimeType(rs.getString("mime_type"));
        o.setBizType(rs.getString("biz_type"));
        o.setBizId(rs.getString("biz_id"));
        o.setUploaderId(rs.getLong("uploader_id"));
        o.setThumbKey(rs.getString("thumb_key"));
        o.setMd5(rs.getString("md5"));
        o.setIsDeleted(rs.getInt("is_deleted"));
        Timestamp ts = rs.getTimestamp("created_at");
        o.setCreatedAt(ts == null ? null : ts.toLocalDateTime());
        return o;
    };

    private final JdbcTemplate jdbc;
    private final FileProperties props;

    public FileRepository(JdbcTemplate jdbc, FileProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /**
     * 占用配额。返回 true 表示额度足够且已占用，false 表示会超额。
     *
     * <p>UPDATE 带 {@code used_bytes + ? <= limit_bytes} 条件，由数据库把并发下的判断变成原子操作。
     */
    public boolean tryReserve(long userId, long size) {
        int updated = jdbc.update(
                "UPDATE upload_quota SET used_bytes = used_bytes + ?, file_count = file_count + 1, updated_at = ? "
                        + "WHERE user_id = ? AND used_bytes + ? <= limit_bytes",
                size, Timestamp.valueOf(LocalDateTime.now()), userId, size);
        if (updated > 0) {
            return true;
        }
        // 没有配额行时初始化一行，limit 取配置值
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(1) FROM upload_quota WHERE user_id = ?", Integer.class, userId);
        if (exists != null && exists > 0) {
            return false;
        }
        try {
            jdbc.update("INSERT INTO upload_quota (user_id, used_bytes, limit_bytes, file_count, updated_at) "
                            + "VALUES (?, ?, ?, 0, ?)",
                    userId, 0L, props.getUserQuota(), Timestamp.valueOf(LocalDateTime.now()));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发初始化，另一个线程已插入，继续走 UPDATE 分支
        }
        return jdbc.update(
                "UPDATE upload_quota SET used_bytes = used_bytes + ?, file_count = file_count + 1, updated_at = ? "
                        + "WHERE user_id = ? AND used_bytes + ? <= limit_bytes",
                size, Timestamp.valueOf(LocalDateTime.now()), userId, size) > 0;
    }

    /** 释放配额；配额不足扣减时不写负值。 */
    public void release(long userId, long size) {
        jdbc.update("UPDATE upload_quota SET used_bytes = CASE WHEN used_bytes >= ? THEN used_bytes - ? ELSE 0 END, "
                        + "file_count = CASE WHEN file_count > 0 THEN file_count - 1 ELSE 0 END, updated_at = ? "
                        + "WHERE user_id = ?",
                size, size, Timestamp.valueOf(LocalDateTime.now()), userId);
    }

    /** 配额快照；无记录时按 0 已用、配置上限返回，避免前端首次进入显示 null。 */
    public Quota quota(long userId) {
        List<Quota> list = jdbc.query(
                "SELECT used_bytes, limit_bytes, file_count FROM upload_quota WHERE user_id = ?",
                (rs, i) -> new Quota(rs.getLong("used_bytes"), rs.getLong("limit_bytes"), rs.getInt("file_count")),
                userId);
        if (list.isEmpty()) {
            return new Quota(0L, props.getUserQuota(), 0);
        }
        return list.get(0);
    }

    public long insert(FileObject o) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO file_object (file_name, object_key, bucket, size, mime_type, biz_type, biz_id, "
                            + "uploader_id, thumb_key, md5, is_deleted, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, o.getFileName());
            ps.setString(2, o.getObjectKey());
            ps.setString(3, o.getBucket());
            ps.setLong(4, o.getSize());
            ps.setString(5, o.getMimeType());
            ps.setString(6, o.getBizType());
            ps.setString(7, o.getBizId());
            ps.setLong(8, o.getUploaderId());
            ps.setString(9, o.getThumbKey());
            ps.setString(10, o.getMd5());
            ps.setTimestamp(11, Timestamp.valueOf(LocalDateTime.now()));
            return ps;
        }, kh);
        Number key = kh.getKey();
        return key == null ? -1L : key.longValue();
    }

    /** 按 ID 查未删除的记录；不存在返回 null。 */
    public FileObject findById(long id) {
        List<FileObject> list = jdbc.query(
                "SELECT * FROM file_object WHERE id = ? AND is_deleted = 0", ROW_MAPPER, id);
        return list.isEmpty() ? null : list.get(0);
    }

    public void markDeleted(long id) {
        jdbc.update("UPDATE file_object SET is_deleted = 1 WHERE id = ?", id);
    }

    /** 配额视图。 */
    public static final class Quota {
        private final long usedBytes;
        private final long limitBytes;
        private final int fileCount;

        public Quota(long usedBytes, long limitBytes, int fileCount) {
            this.usedBytes = usedBytes;
            this.limitBytes = limitBytes;
            this.fileCount = fileCount;
        }

        public long getUsedBytes() {
            return usedBytes;
        }

        public long getLimitBytes() {
            return limitBytes;
        }

        public int getFileCount() {
            return fileCount;
        }
    }
}
