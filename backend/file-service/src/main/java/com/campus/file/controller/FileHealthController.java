package com.campus.file.controller;

import com.campus.common.api.R;
import com.campus.file.config.FileProperties;
import com.campus.file.storage.StorageClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 运维自检：确认存储实现、限额与白名单在运行期真的生效。
 *
 * <p>不返回任何凭据，只回配置的"形状"（布尔/数值/扩展名列表），便于联调时一眼看出接的是 MinIO 还是本地盘。
 */
@RestController
@RequestMapping("/api/files")
public class FileHealthController {

    private final FileProperties props;
    private final StorageClient storage;

    public FileHealthController(FileProperties props, StorageClient storage) {
        this.props = props;
        this.storage = storage;
    }

    @GetMapping("/status")
    public R<Map<String, Object>> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("storageType", storage.type());
        m.put("maxFileSize", props.getMaxFileSize());
        m.put("userQuota", props.getUserQuota());
        m.put("imageMaxEdge", props.getImageMaxEdge());
        m.put("thumbnailSize", props.getThumbnailSize());
        m.put("urlExpireSeconds", props.getUrlExpireSeconds());
        m.put("urlExpireMaxSeconds", props.getUrlExpireMaxSeconds());
        m.put("allowedExtensions", props.getAllowedExtensions());
        m.put("refererCheckEnabled", props.isRefererCheckEnabled());
        m.put("watermarkEnabled", props.getWatermarkText() != null && !props.getWatermarkText().isBlank());
        return R.ok(m);
    }
}
