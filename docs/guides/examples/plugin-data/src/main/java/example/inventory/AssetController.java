package example.inventory;

import com.abluepoint.summer.mvc.annotation.Field;
import example.inventory.AssetRepository.Asset;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/assets")
public class AssetController {
    public record Create(String name) {}
    public record Rename(String name, long version) {}
    public record Change(boolean changed, Asset item) {}
    private final AssetRepository assets;

    public AssetController(AssetRepository assets) { this.assets = assets; }

    @GetMapping("/list")
    @Transactional(readOnly = true)
    public List<Asset> list() { return assets.list(); }

    @PostMapping("/create")
    @Field(param = "name", style = "pluginName")
    @Transactional(rollbackFor = SQLException.class)
    public Asset create(@RequestBody Create form) throws SQLException {
        String id = UUID.randomUUID().toString();
        assets.create(id, form.name().strip());
        return assets.find(id);
    }

    @PutMapping("/{id}")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "name", style = "pluginName")
    @Field(param = "version", style = "pluginVersion")
    @Transactional
    public Change rename(@PathVariable String id, @RequestBody Rename form) {
        if (!assets.rename(id, form.name().strip(), form.version())) return new Change(false, null);
        return new Change(true, assets.find(id));
    }

    @DeleteMapping("/{id}")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "version", style = "pluginVersion")
    @Transactional
    public Change remove(@PathVariable String id, @RequestParam long version) {
        return new Change(assets.remove(id, version), null);
    }
}
