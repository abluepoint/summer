package example.tasks;

import com.abluepoint.summer.plugin.spi.PluginTask;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

@Component
public final class DateCheck implements PluginTask {
    @Override public void execute(Context context) {
        var deadline = LocalDate.parse((String) context.parameters().get("deadline"));
        if (!LocalDate.now(ZoneOffset.UTC).isBefore(deadline)) throw new IllegalStateException("Expired");
    }
}
