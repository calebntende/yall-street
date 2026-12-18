package com.neueda.leap.assistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.neueda.leap.assistant.IntentClassifier.Intent;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

class PythonInsightsClientTest {

    @Test
    void disabledClientDoesNotMakeNetworkRequests() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PythonInsightsClient client = new PythonInsightsClient(false, builder.build());

        assertTrue(client.classifyIntent("How is my portfolio performing?").isEmpty());
        server.verify();
    }

    @Test
    void mapsValidPythonClassification() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/api/v1/intelligence/classify-intent"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"intent\":\"ALLOCATION\",\"confidence\":0.86,\"engine\":\"rules-v1\"}",
                        MediaType.APPLICATION_JSON));
        PythonInsightsClient client = new PythonInsightsClient(true, builder.build());

        var classification = client.classifyIntent("How concentrated is my portfolio?").orElseThrow();

        assertEquals(Intent.ALLOCATION, classification.intent());
        assertEquals(0.86, classification.confidence());
        server.verify();
    }

    @Test
    void serviceErrorsReturnEmptyForJavaFallback() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/api/v1/intelligence/classify-intent"))
                .andRespond(withServerError());
        PythonInsightsClient client = new PythonInsightsClient(true, builder.build());

        assertTrue(client.classifyIntent("How concentrated is my portfolio?").isEmpty());
        server.verify();
    }
}
