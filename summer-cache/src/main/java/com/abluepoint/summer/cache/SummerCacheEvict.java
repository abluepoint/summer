package com.abluepoint.summer.cache;

import java.lang.annotation.*;

/** Use on a public service method. The key names one scalar parameter, e.g. "#code". */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface SummerCacheEvict {
    String name();
    String key();
}
