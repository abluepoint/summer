package example.tasks;

import com.abluepoint.summer.plugin.spi.PluginTask;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;

@Component
public final class TextLength implements PluginTask {
    @Override public void execute(Context context) {
        var args = context.parameters();
        var text = (String) args.get("text");
        if ((boolean) args.get("trim")) text = text.strip();
        context.progress().accept(50);
        int size = switch ((String) args.get("unit")) {
            case "character" -> text.codePointCount(0, text.length());
            case "byte" -> text.getBytes(StandardCharsets.UTF_8).length;
            default -> throw new IllegalArgumentException();
        };
        if (size > (int) args.get("limit")) throw new IllegalStateException("Length exceeded");
    }
}
