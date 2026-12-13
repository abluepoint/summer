package com.abluepoint.summer.mvc.error;

import com.abluepoint.summer.common.error.ReturnCode;
import org.springframework.http.HttpStatus;

@FunctionalInterface
public interface ErrorStatusResolver {

    HttpStatus resolve(ReturnCode returnCode);
}
