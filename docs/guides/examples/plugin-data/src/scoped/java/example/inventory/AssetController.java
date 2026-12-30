package example.inventory;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import example.inventory.AssetRepository.Asset;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/assets")
public class AssetController {
    public record Create(String name, String category) {}
    public record Rename(String name, long version) {}
    public record Change(boolean changed, Asset item) {}
    private final AssetRepository assets;

    private final PublishedConfiguration published;

    public AssetController(AssetRepository assets, PublishedConfiguration published) {
        this.assets = assets;
        this.published = published;
    }

    public record Settings(List<PublishedConfiguration.Option> categories, int maxLength) {}

    @GetMapping("/settings")
    public Settings settings() {
        return new Settings(published.dictionary("asset-category"), published.integer("asset.name.max-length"));
    }

    private String name(String input) {
        String name = input.strip();
        int limit = published.integer("asset.name.max-length");
        if (name.length() > limit) throw PluginRequest.invalid("name", "资产名称最多 " + limit + " 个字符");
        return name;
    }

    public record Page(List<Asset> items, long total, int page, int size) {}
    @GetMapping("/list")
    @Field(param = "page", style = "pluginPage", required = false)
    @Field(param = "size", style = "pluginSize", required = false)
    @Transactional(readOnly = true)
    public Page list(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        int number = page == null ? 0 : page;
        int limit = size == null ? 10 : size;
        return new Page(assets.list(limit, (long) number * limit), assets.total(), number, limit);
    }

    @PostMapping("/create")
    @Field(param = "name", style = "pluginName")
    @Field(param = "category", style = "pluginOption")
    @Transactional(rollbackFor = SQLException.class)
    public Asset create(@RequestBody Create form) throws SQLException {
        if (published.dictionary("asset-category").stream().noneMatch(option -> option.value().equals(form.category())))
            throw PluginRequest.invalid("category", "请选择当前可用的资产分类");
        String id = UUID.randomUUID().toString();
        assets.create(id, name(form.name()), form.category());
        return assets.find(id);
    }

    @PutMapping("/{id}")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "name", style = "pluginName")
    @Field(param = "version", style = "pluginVersion")
    @Transactional
    public Change rename(@PathVariable String id, @RequestBody Rename form) {
        if (!assets.rename(id, name(form.name()), form.version())) return new Change(false, null);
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
