package vn.rikkei.jobmatch.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import vn.rikkei.jobmatch.job.Job;

@Component
public class AiOutputParser {

    private static final int MAX_SKILLS = 20;
    private static final Set<String> VALID_LEVELS = Set.of("INTERN", "FRESHER", "JUNIOR", "MIDDLE");
    private static final Pattern CODE_FENCE_PATTERN =
            Pattern.compile("```(?:json|JSON)?\\s*([\\s\\S]*?)\\s*```");

    private final ObjectMapper objectMapper;

    public AiOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public AiMatchResponse parseAndNormalize(String rawContent,
                                             Map<Long, Job> openJobsById,
                                             int limit,
                                             String model) {
        JsonNode root = extractJsonObject(rawContent);

        List<String> skills = normalizeSkills(root.get("skills"));
        String level = normalizeLevel(root.get("level"));
        List<AiMatchResponse.JobMatchItem> matches = normalizeMatches(root.get("matches"), openJobsById, limit);

        return new AiMatchResponse(skills, level, matches, model);
    }

    private JsonNode extractJsonObject(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new InvalidAiJsonException("Empty AI response");
        }

        // 1. Try direct JSON parse
        JsonNode direct = tryParseObject(rawContent.trim());
        if (direct != null) {
            return direct;
        }

        // 2. Try markdown code fence blocks
        Matcher fenceMatcher = CODE_FENCE_PATTERN.matcher(rawContent);
        while (fenceMatcher.find()) {
            JsonNode fenced = tryParseObject(fenceMatcher.group(1).trim());
            if (fenced != null) {
                return fenced;
            }
        }

        // 3. Scan for balanced JSON object { ... } ignoring braces inside string literals
        int len = rawContent.length();
        for (int start = 0; start < len; start++) {
            if (rawContent.charAt(start) != '{') {
                continue;
            }
            int end = findBalancedObjectEnd(rawContent, start);
            if (end > start) {
                JsonNode candidate = tryParseObject(rawContent.substring(start, end + 1));
                if (candidate != null) {
                    return candidate;
                }
            }
        }

        throw new InvalidAiJsonException("Could not extract valid JSON object from AI response");
    }

    private int findBalancedObjectEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private JsonNode tryParseObject(String json) {
        if (json == null || !json.startsWith("{")) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isObject()) {
                return null;
            }
            if (node.has("skills") && !node.get("skills").isNull() && !node.get("skills").isArray()) {
                return null;
            }
            if (node.has("matches") && !node.get("matches").isNull() && !node.get("matches").isArray()) {
                return null;
            }
            return node;
        } catch (IOException e) {
            return null;
        }
    }

    private List<String> normalizeSkills(JsonNode skillsNode) {
        if (skillsNode == null || skillsNode.isNull() || !skillsNode.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        Set<String> seenLower = new HashSet<>();
        for (JsonNode item : skillsNode) {
            if (!item.isTextual()) {
                continue;
            }
            String trimmed = item.asText().trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String key = trimmed.toLowerCase();
            if (seenLower.add(key)) {
                result.add(trimmed);
                if (result.size() >= MAX_SKILLS) {
                    break;
                }
            }
        }
        return result;
    }

    private String normalizeLevel(JsonNode levelNode) {
        if (levelNode == null || levelNode.isNull() || !levelNode.isTextual()) {
            return null;
        }
        String normalized = levelNode.asText().trim().toUpperCase();
        return VALID_LEVELS.contains(normalized) ? normalized : null;
    }

    private List<AiMatchResponse.JobMatchItem> normalizeMatches(JsonNode matchesNode,
                                                                Map<Long, Job> openJobsById,
                                                                int limit) {
        if (matchesNode == null || matchesNode.isNull() || !matchesNode.isArray()) {
            return List.of();
        }
        List<AiMatchResponse.JobMatchItem> result = new ArrayList<>();
        Set<Long> seenJobIds = new HashSet<>();

        for (JsonNode item : matchesNode) {
            if (!item.isObject()) {
                continue;
            }
            Long jobId = parseJobId(item.get("jobId"));
            if (jobId == null || !openJobsById.containsKey(jobId) || !seenJobIds.add(jobId)) {
                continue;
            }

            Job dbJob = openJobsById.get(jobId);
            int score = normalizeScore(item.get("score"));
            String reason = item.has("reason") && item.get("reason").isTextual()
                    ? item.get("reason").asText().trim()
                    : "";

            result.add(new AiMatchResponse.JobMatchItem(
                    dbJob.getId(),
                    dbJob.getTitle(),
                    dbJob.getCompany(),
                    score,
                    reason
            ));
        }

        result.sort(Comparator.comparingInt(AiMatchResponse.JobMatchItem::score).reversed()
                .thenComparingLong(AiMatchResponse.JobMatchItem::jobId));

        if (result.size() > limit) {
            return new ArrayList<>(result.subList(0, limit));
        }
        return result;
    }

    private Long parseJobId(JsonNode idNode) {
        if (idNode == null || idNode.isNull()) {
            return null;
        }
        if (idNode.isIntegralNumber()) {
            return idNode.asLong();
        }
        if (idNode.isTextual()) {
            try {
                return Long.parseLong(idNode.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private int normalizeScore(JsonNode scoreNode) {
        if (scoreNode == null || scoreNode.isNull()) {
            return 0;
        }
        double value;
        if (scoreNode.isNumber()) {
            value = scoreNode.asDouble();
        } else if (scoreNode.isTextual()) {
            try {
                value = Double.parseDouble(scoreNode.asText().trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        } else {
            return 0;
        }
        long rounded = Math.round(value);
        return (int) Math.max(0L, Math.min(100L, rounded));
    }

    public static class InvalidAiJsonException extends RuntimeException {
        public InvalidAiJsonException(String message) {
            super(message);
        }
    }
}
