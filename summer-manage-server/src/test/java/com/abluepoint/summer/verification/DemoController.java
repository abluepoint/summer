package com.abluepoint.summer.verification;

import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class DemoController {
    private final RequestIdAccessor requests;

    public DemoController(RequestIdAccessor requests) { this.requests = requests; }

    @GetMapping("/echo")
    public Map<String, String> echo() { return Map.of("request", requests.currentRequestId()); }
}
