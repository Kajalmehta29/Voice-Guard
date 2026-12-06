package com.voiceguard.common;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Forwards React Router browser paths to index.html when the built SPA is served
 * by Spring Boot inside the unified Docker runtime image. API (/api/**) and
 * actuator (/actuator/**) routes are never intercepted here.
 */
@Controller
public class SpaForwardingController {

    @GetMapping({
            "/login",
            "/calls",
            "/calls/{callId:[^\\.]*}",
            "/violations",
            "/policies",
            "/monitoring",
            "/audit-logs"
    })
    public String forwardToIndex() {
        return "forward:/index.html";
    }
}
