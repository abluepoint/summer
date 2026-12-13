@org.springframework.modulith.ApplicationModule(
        displayName = "System parameters",
        allowedDependencies = {"customer", "authorization", "cache", "configuration", "resilience", "resource", "persistence"}
)
package com.abluepoint.summer.sample.systemparameter;
