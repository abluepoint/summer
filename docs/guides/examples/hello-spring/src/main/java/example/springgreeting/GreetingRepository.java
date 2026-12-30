package example.springgreeting;

import org.springframework.stereotype.Repository;

/** Read-only templates bundled with the example. No host database credentials. */
@Repository
public class GreetingRepository {
    public String template(String language) {
        return "en".equals(language) ? "Hello, %s!" : "你好，%s！";
    }
}
