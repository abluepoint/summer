package com.abluepoint.summer.sample.plugin;

import org.springframework.data.jpa.repository.JpaRepository;

interface PluginRepository extends JpaRepository<PluginEntity, String> {
    java.util.List<PluginEntity> findAllByOrderByPluginIdAsc();

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select p from PluginEntity p where p.pluginId = :id")
    java.util.Optional<PluginEntity> lock(String id);
}
