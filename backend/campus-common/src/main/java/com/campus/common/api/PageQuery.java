package com.campus.common.api;

import com.campus.common.exception.BizException;

/**
 * 分页请求参数校验（契约 §0.3：page ≥ 1、size 1–200）。
 */
public final class PageQuery {

    public static final long MAX_SIZE = 200L;

    private PageQuery() {
    }

    public static long checkPage(Integer page) {
        long value = page == null ? 1L : page;
        if (value < 1) {
            throw new BizException(ErrorCode.PAGE_INVALID, "page 必须 ≥ 1");
        }
        return value;
    }

    public static long checkSize(Integer size) {
        long value = size == null ? 20L : size;
        if (value < 1 || value > MAX_SIZE) {
            throw new BizException(ErrorCode.PAGE_INVALID, "size 必须在 1–200 之间");
        }
        return value;
    }
}
