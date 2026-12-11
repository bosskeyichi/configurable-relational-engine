package com.campus.file.storage;

/**
 * 对象存储操作失败。上层统一转 50001 下游不可用，不把存储实现细节暴露给调用方。
 */
public class StorageException extends RuntimeException {

    public StorageException(String message) {
        super(message);
    }

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
