package com.campus.graph.common;

/**
 * 结果库不可用时的受控异常（lite 档未建 campus_graph 库）。
 */
public class OptionalPersistenceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public OptionalPersistenceException(String message, Throwable cause) {
        super(message, cause);
    }
}
