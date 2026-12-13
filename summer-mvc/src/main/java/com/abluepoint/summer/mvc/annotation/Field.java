package com.abluepoint.summer.mvc.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Repeatable(Fields.class)
public @interface Field {

    String param();

    String name() default "";

    boolean required() default true;

    boolean nullable() default false;

    String style();

    /** Restrict binding when the same key has distinct path and body meanings. */
    FieldSource[] sources() default {FieldSource.PARAM, FieldSource.JSON, FieldSource.PATH};
}
