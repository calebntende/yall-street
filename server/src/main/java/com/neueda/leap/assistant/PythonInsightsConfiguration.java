package com.neueda.leap.assistant;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
class PythonInsightsConfiguration {

    @Bean
    RestClient pythonInsightsRestClient(
            @Value("${app.python-intelligence.url:http://localhost:8000}") String url,
            @Value("${app.python-intelligence.timeout-seconds:5}") long timeoutSeconds) {
        if (timeoutSeconds < 1) {
            throw new IllegalArgumentException("Python intelligence timeout must be at least one second.");
        }
        Duration timeout = Duration.ofSeconds(timeoutSeconds);
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        requestFactory.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(url).requestFactory(requestFactory).build();
    }
}
