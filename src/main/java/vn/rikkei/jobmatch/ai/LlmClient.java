package vn.rikkei.jobmatch.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.jobmatch.common.BusinessException;

@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final int MAX_RETRY_AFTER_SECONDS = 3;

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;

    public LlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public String chatCompletion(String systemPrompt, String userPrompt) {
        int timeoutSec = Math.max(1, properties.getTimeoutSeconds());
        Duration timeout = Duration.ofSeconds(timeoutSec);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();

        String endpoint = buildEndpoint(properties.getBaseUrl());
        String requestBody = buildRequestBody(systemPrompt, userPrompt);

        HttpResponse<String> response = sendWithRetryOn429(client, endpoint, requestBody, timeout);
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.warn("LLM provider returned HTTP status {}", status);
            throw unavailableException();
        }

        return extractAssistantContent(response.body());
    }

    private HttpResponse<String> sendWithRetryOn429(HttpClient client, String endpoint,
                                                     String requestBody, Duration timeout) {
        HttpResponse<String> response = sendOnce(client, endpoint, requestBody, timeout);
        if (response.statusCode() == 429) {
            long waitMillis = parseRetryAfterMillis(response.headers().firstValue("Retry-After").orElse(null));
            if (waitMillis > 0) {
                try {
                    Thread.sleep(waitMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw unavailableException();
                }
            }
            response = sendOnce(client, endpoint, requestBody, timeout);
        }
        return response;
    }

    private HttpResponse<String> sendOnce(HttpClient client, String endpoint,
                                          String requestBody, Duration timeout) {
        String apiKey = properties.getApiKey() == null ? "" : properties.getApiKey().trim();
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("Invalid LLM endpoint configuration");
            throw unavailableException();
        }

        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailableException();
        } catch (IOException e) {
            log.warn("LLM request failed: {}", e.getClass().getSimpleName());
            throw unavailableException();
        }
    }

    private String buildRequestBody(String systemPrompt, String userPrompt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", properties.getModel());
        payload.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        ));
        payload.put("response_format", Map.of("type", "json_object"));
        payload.put("temperature", 0.2);

        try {
            return objectMapper.writeValueAsString(payload);
        } catch (IOException e) {
            throw unavailableException();
        }
    }

    private String extractAssistantContent(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw unavailableException();
        }
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw unavailableException();
            }
            JsonNode contentNode = choices.get(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.isNull() || !contentNode.isTextual()) {
                throw unavailableException();
            }
            return contentNode.asText();
        } catch (IOException e) {
            log.warn("Unreadable response from LLM provider");
            throw unavailableException();
        }
    }

    private long parseRetryAfterMillis(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return 1000L;
        }
        String trimmed = headerValue.trim();
        try {
            long seconds = Long.parseLong(trimmed);
            long clamped = Math.max(0L, Math.min(MAX_RETRY_AFTER_SECONDS, seconds));
            return clamped * 1000L;
        } catch (NumberFormatException ignored) {
            try {
                ZonedDateTime retryAt = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
                long seconds = Duration.between(ZonedDateTime.now(), retryAt).getSeconds();
                long clamped = Math.max(0L, Math.min(MAX_RETRY_AFTER_SECONDS, seconds));
                return clamped * 1000L;
            } catch (Exception ignoredDate) {
                return 1000L;
            }
        }
    }

    private String buildEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw unavailableException();
        }
        String normalized = baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized + "/chat/completions";
    }

    private BusinessException unavailableException() {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE", "Dịch vụ AI tạm thời không khả dụng");
    }
}
