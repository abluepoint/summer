package example.inventory;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/assets")
public class AssetDetailController {
    @GetMapping("/{id}/detail")
    @Field(param = "id", style = "pluginRecordId")
    public Map<String, ?> detail(@PathVariable String id, PluginAccess records) {
        return records.read(id);
    }
}
