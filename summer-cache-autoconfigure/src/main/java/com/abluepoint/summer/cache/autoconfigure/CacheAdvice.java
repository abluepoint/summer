package com.abluepoint.summer.cache.autoconfigure;

import com.abluepoint.summer.cache.*;
import java.lang.reflect.Method;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Resolve only named scalar parameters. No application-provided expression execution. */
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE - 100)
final class CacheAdvice {
    private final SummerCache cache;
    private final ObjectProvider<PlatformTransactionManager> transactions;

    CacheAdvice(SummerCache cache, ObjectProvider<PlatformTransactionManager> transactions) {
        this.cache = cache;
        this.transactions = transactions;
    }

    @Around("@annotation(annotation)")
    public Object cached(ProceedingJoinPoint call, SummerCacheable annotation) {
        Method method = target(call);
        if (!(method.getGenericReturnType() instanceof Class<?> type) || type.isPrimitive())
            throw new IllegalArgumentException("Use an immutable concrete return type for @SummerCacheable");
        return read(call,annotation,type);
    }

    private <T> T read(ProceedingJoinPoint call, SummerCacheable annotation, Class<T> type) {
        return cache.get(annotation.name(),key(call,annotation.key()),type, () -> type.cast(invoke(call)));
    }

    @Around("@annotation(annotation)")
    public Object evict(ProceedingJoinPoint call, SummerCacheEvict annotation) {
        String key = key(call,annotation.key());
        return new TransactionTemplate(transactions.getObject()).execute(status -> {
            Object result = invoke(call);
            cache.evict(annotation.name(),key);
            return result;
        });
    }

    private static Method target(ProceedingJoinPoint call) {
        return AopUtils.getMostSpecificMethod(((MethodSignature)call.getSignature()).getMethod(),
                call.getTarget().getClass());
    }

    private static String key(ProceedingJoinPoint call,String name) {
        if (name.matches("[a-zA-Z0-9_.-]+")) return name;
        var parameters = target(call).getParameters();
        for (int i=0;i<parameters.length;i++) {
            if (name.equals("#" + parameters[i].getName())) {
                Object arg = call.getArgs()[i];
                if (arg instanceof String || arg instanceof Number || arg instanceof java.util.UUID)
                    return arg.toString();
            }
        }
        throw new IllegalArgumentException("A named scalar cache parameter is required");
    }

    private static Object invoke(ProceedingJoinPoint call) {
        try { return call.proceed(); }
        catch (RuntimeException | Error ex) { throw ex; }
        catch (Throwable checked) { throw new IllegalStateException("Cache operation failed",checked); }
    }
}
