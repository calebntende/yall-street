// CONTROLLER: the simple hello endpoint from the first setup (kept as a quick health check).
package com.neueda.leap.controller;

import com.neueda.leap.service.UserService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HelloController {

    private final UserService userService;

    public HelloController(UserService userService) {
        this.userService = userService;
    }

    // GET /yall/hello/alice -> {"message":"Hello, alice!"} (404 if the user doesn't exist)
    @GetMapping("/yall/hello/{username}")
    public Map<String, String> hello(@PathVariable String username) {
        return Map.of("message", userService.greet(username));
    }
}
                                                                                                