package com.abluepoint.summer.sample.operationlog;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Record an operation without a business link by default. To link a business row,
 * supply both table and field identifying the column that stores summer_op_log.event_id.
 * Bind the ID supplied by {@link OperationLog#write} in the business mutation.
 * A method declaration takes precedence over its controller's declaration.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface Logable {
    String table() default "";
    String field() default "";
}
