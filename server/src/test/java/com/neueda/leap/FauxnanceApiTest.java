package com.neueda.leap;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

/**
 * Standalone Fauxnance connectivity check; does not start Spring.
 *
 * Run from the repository root:
 *   java server/src/test/java/com/neueda/leap/FauxnanceApiTest.java
 *
 * Calls GET {base-url}/usage with the X-Api-Key header (documented at
 * https://api.fauxnance.neueda.com/v1/docs). That is the lightest authenticated, read-only
 * endpoint; the docs state it consumes one daily quota unit for student keys.
 * The API key and base URL come from the FAUXNANCE_API_KEY / FAUXNANCE_BASE_URL environment
 * variables or the Git-ignored .env file, and the key is never printed.
 */
public class FauxnanceApiTest {

    private static final String PLACEHOLDER = "YOUR_API_KEY_HERE";
    private static final String DEFAULT_BASE_URL = "https://api.fauxnance.neueda.com/v1";
    private static final String USAGE_PATH = "/usage";
    private static final String API_KEY_HEADER = "X-Api-Key";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Path[] CONFIG_LOCATIONS = {
        Path.of(".env"),
        Path.of("..", ".env"),
    };

    public static void main(String[] args) {
        System.exit(run());
    }

    private static int run() {
        Properties config = loadConfig();
        String apiKey = firstNonBlank(System.getenv("FAUXNANCE_API_KEY"), config.getProperty("FAUXNANCE_API_KEY"));
        String baseUrl = stripTrailingSlash(firstNonBlank(
                System.getenv("FAUXNANCE_BASE_URL"), config.getProperty("FAUXNANCE_BASE_URL"), DEFAULT_BASE_URL));

        if (apiKey == null || apiKey.equals(PLACEHOLDER)) {
            System.out.println("FAILED: no API key configured.");
            System.out.println("Set FAUXNANCE_API_KEY or copy .env.example to .env and fill it in.");
            return 2;
        }
        if (!baseUrl.startsWith("https://")) {
            System.out.println("FAILED: FAUXNANCE_BASE_URL must use https:// so the API key is not sent in clear text.");
            return 2;
        }

        URI uri = URI.create(baseUrl + USAGE_PATH);
        System.out.println("Request URL: " + uri);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header(API_KEY_HEADER, apiKey)
                .header("Accept", "application/json")
                .GET()
                .build();

        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            System.out.println("HTTP status: " + status);
            System.out.println("Response body: " + (response.body().isBlank() ? "(empty)" : response.body()));
            System.out.println("Connection successful: " + (status == 200 ? "YES" : "NO"));
            System.out.println(describe(status));
            return status == 200 ? 0 : 1;
        } catch (HttpConnectTimeoutException e) {
            return failure("Connection timed out after " + CONNECT_TIMEOUT.toSeconds() + "s. Check your network or proxy.");
        } catch (HttpTimeoutException e) {
            return failure("Request timed out after " + REQUEST_TIMEOUT.toSeconds() + "s. The API did not respond in time.");
        } catch (UnknownHostException e) {
            return failure("Host could not be resolved. Check your internet connection and fauxnance.base-url.");
        } catch (ConnectException e) {
            return failure("Could not connect to the API. Check your network, firewall or proxy.");
        } catch (IOException e) {
            return failure("I/O error while calling the API: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure("The request was interrupted.");
        }
    }

    private static String describe(int status) {
        return switch (status) {
            case 200 -> "OK: connected and your API key was accepted.";
            case 401 -> "401 Unauthorized: the key is missing, malformed, unknown or revoked. Re-copy it into the config file.";
            case 403 -> "403 Forbidden: the key or its cohort is inactive or expired. Ask your instructor.";
            case 404 -> "404 Not Found: the endpoint path does not exist. Check fauxnance.base-url (expected .../v1).";
            case 429 -> "429 Too Many Requests: your daily quota is used up. It resets at 00:00 UTC.";
            default -> "Unexpected status " + status + ".";
        };
    }

    private static int failure(String message) {
        System.out.println("Connection successful: NO");
        System.out.println("FAILED: " + message);
        return 1;
    }

    private static Properties loadConfig() {
        Properties properties = new Properties();
        for (Path location : CONFIG_LOCATIONS) {
            if (Files.isRegularFile(location)) {
                try (InputStream in = Files.newInputStream(location)) {
                    properties.load(in);
                    System.out.println("Config file: " + location);
                    return properties;
                } catch (IOException e) {
                    System.out.println("Could not read " + location + ": " + e.getClass().getSimpleName());
                }
            }
        }
        return properties;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
