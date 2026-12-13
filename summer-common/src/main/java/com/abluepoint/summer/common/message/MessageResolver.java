package com.abluepoint.summer.common.message;

import com.abluepoint.summer.common.error.ReturnCode;

import java.util.Locale;

@FunctionalInterface
public interface MessageResolver {

    String resolve(ReturnCode returnCode, Object[] arguments, Locale locale);
}
