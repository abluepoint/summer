package example.springgreeting;

import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GreetingService {
    private final GreetingRepository repository;
    private final RequestIdAccessor requestIds;

    public GreetingService(GreetingRepository repository, RequestIdAccessor requestIds) {
        this.repository = repository;
        this.requestIds = requestIds;
    }

    @Transactional(readOnly = true)
    public GreetingController.Greeting create(String language, String name) {
        String message = repository.template(language).formatted(name.strip());
        return new GreetingController.Greeting(message, requestIds.currentRequestId());
    }
}
