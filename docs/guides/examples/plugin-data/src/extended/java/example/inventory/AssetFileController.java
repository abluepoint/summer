package example.inventory;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.plugin.spi.PluginFileRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/assets/{id}/attachments")
public class AssetFileController {
    public record Upload(String name) {}

    @PostMapping(path = "/upload", consumes = "application/json")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "name", style = "pluginName")
    public PluginFileRequest uploadAttachment(@PathVariable String id, @RequestBody Upload file) {
        return PluginFileRequest.upload(id);
    }

    @PostMapping("/{reference}/link")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "reference", style = "pluginRecordId")
    public PluginFileRequest linkAttachment(@PathVariable String id, @PathVariable String reference) {
        return PluginFileRequest.link(id,reference);
    }

    @GetMapping
    @Field(param = "id", style = "pluginRecordId")
    public PluginFileRequest listAttachments(@PathVariable String id) {
        return PluginFileRequest.list(id);
    }

    @GetMapping("/{reference}")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "reference", style = "pluginRecordId")
    public PluginFileRequest downloadAttachment(@PathVariable String id, @PathVariable String reference) {
        return PluginFileRequest.download(id,reference);
    }

    @DeleteMapping("/{reference}")
    @Field(param = "id", style = "pluginRecordId")
    @Field(param = "reference", style = "pluginRecordId")
    public PluginFileRequest deleteAttachment(@PathVariable String id, @PathVariable String reference) {
        return PluginFileRequest.delete(id,reference);
    }
}
