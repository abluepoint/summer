package example.spring;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/inventory")
public class InventoryController {
    public static int starts, stops;
    @jakarta.annotation.PostConstruct public void start() { starts++; }
    @jakarta.annotation.PreDestroy public void stop() { stops++; }

    @Autowired private InventoryService service;
    @Autowired private RequestIdAccessor requestId;

    public record Edit(String name) {}
    public record Item(String id, String name, String request) {}

    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "name", style = "pluginName")
    @PostMapping(path = "/{id}", name = "update")
    public Item edit(@PathVariable String id, @RequestBody Edit edit) {
        return new Item(id, service.update(id, edit.name()), requestId.currentRequestId());
    }

    @GetMapping("/list")
    @Field(param = "name", style = "pluginName")
    public List<Item> list(@RequestParam String name) {
        return List.of(new Item("1", name, requestId.currentRequestId()));
    }

    @Service
    public static class InventoryService {
        private final InventoryRepository repository;
        public InventoryService(InventoryRepository repository) { this.repository = repository; }

        @Transactional public String update(String id, String name) {
            String suffix = repository.suffix(id);
            if ("rollback".equals(name)) throw new IllegalStateException("rollback");
            return name + suffix;
        }
    }

    @Repository
    public static class InventoryRepository {
        @Autowired private PluginAccess access;
        public String suffix(String id) { return (String) access.read(id).get("suffix"); }
    }
}
