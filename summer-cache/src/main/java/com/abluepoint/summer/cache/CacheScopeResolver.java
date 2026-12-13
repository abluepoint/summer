package com.abluepoint.summer.cache;

/** Resolves the already verified scope of a call. Must not initiate authentication or perform I/O. */
@FunctionalInterface
public interface CacheScopeResolver {
    CacheScope resolve(String region);
}
