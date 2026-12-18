package com.neueda.leap.fauxnance;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings for the Fauxnance market-data API; the key comes from the FAUXNANCE_API_KEY environment variable. */
@ConfigurationProperties(prefix = "fauxnance")
public class FauxnanceProperties {

    private String baseUrl = "https://api.fauxnance.neueda.com/v1";
    private String apiKey = "";
    private Duration requestTimeout = Duration.ofSeconds(5);
    private int dailyCap = 1000;
    private int batchSize = 25;
    private int pollIntervalSeconds = 30;

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public Duration getRequestTimeout() { return requestTimeout; }
    public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
    public int getDailyCap() { return dailyCap; }
    public void setDailyCap(int dailyCap) { this.dailyCap = dailyCap; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public int getPollIntervalSeconds() { return pollIntervalSeconds; }
    public void setPollIntervalSeconds(int pollIntervalSeconds) { this.pollIntervalSeconds = pollIntervalSeconds; }
}
