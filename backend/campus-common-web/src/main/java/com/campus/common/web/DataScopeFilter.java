package com.campus.common.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记需要按数据范围（ADR-06 / Q-C2）过滤的 Service 方法。
 *
 * <p>方法参数中必须包含一个 {@link DataScopeCondition}，切面会就地填充。
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface DataScopeFilter {

    /** 该资源是否支持 SELF 语义（学生查询自己）。默认支持。 */
    boolean selfSupported() default true;
}
