package com.campus.graph.dto;

import java.util.List;

/**
 * 统一分页出参（docs/API契约.md §4.12）。
 *
 * <p>为什么自带 {@code sizeClamped}：前端按 size 请求 500 时服务端会收敛到 200，
 * 如果只回 items 和 total，前端会以为"只有 200 条"，翻页逻辑与总数对不上。
 * 与第三轮图查询的 {@code limitClamped} 同一做法。
 *
 * <p>{@code total} 必须与 {@code items} 取自同一快照：分两次查询时数据仍在写入，
 * 会出现"总数 415、翻到第 9 页却只有 380 条"的矛盾。
 */
public class PageResult<T> {

    private int page;
    private int size;
    private long total;
    private boolean sizeClamped;
    private List<T> items;

    public PageResult() {
    }

    public PageResult(int page, int size, long total, boolean sizeClamped, List<T> items) {
        this.page = page;
        this.size = size;
        this.total = total;
        this.sizeClamped = sizeClamped;
        this.items = items;
    }

    public int getPage() {
        return page;
    }

    public void setPage(int page) {
        this.page = page;
    }

    public int getSize() {
        return size;
    }

    public void setSize(int size) {
        this.size = size;
    }

    public long getTotal() {
        return total;
    }

    public void setTotal(long total) {
        this.total = total;
    }

    public boolean isSizeClamped() {
        return sizeClamped;
    }

    public void setSizeClamped(boolean sizeClamped) {
        this.sizeClamped = sizeClamped;
    }

    public List<T> getItems() {
        return items;
    }

    public void setItems(List<T> items) {
        this.items = items;
    }
}
