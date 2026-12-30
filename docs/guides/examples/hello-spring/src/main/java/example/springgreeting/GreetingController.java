package example.springgreeting;

import com.abluepoint.summer.mvc.annotation.Field;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/greetings")
public class GreetingController {
    @Autowired private GreetingService greetings;

    public record Input(String name) {}
    public record Greeting(String message, String requestId) {}

    @GetMapping("/hello")
    @Field(param = "name", style = "pluginName")
    public Greeting greet(@RequestParam String name) {
        return greetings.create("zh", name);
    }

    @PostMapping(path = "/{language}", consumes = "application/json")
    @Field(param = "language", style = "pluginRecordId")
    @Field(param = "name", style = "pluginName")
    public Greeting translate(@PathVariable String language, @RequestBody Input input) {
        return greetings.create(language, input.name());
    }
}
