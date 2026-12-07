package com.project.backend.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 정답 판정.
 *
 * 원칙: 사용자가 원한 행동을 했으면 정답.
 *  - 함수 이름은 반드시 일치
 *  - expected.args에 적은 인자만 비교 (적지 않은 인자는 무시)
 *  - 제목은 필수 키워드 포함 여부 (공백 무시)
 *  - forbidden 인자가 들어가 있으면 오답
 *
 * 오답 유형:
 *  - CRITICAL       : 일정이 실제로 잘못 바뀌는 경우 (틀린 실행, 하면 안 되는 실행)
 *  - WRONG_FUNCTION : 해야 할 일을 하지 않음 (등록해야 하는데 일반 답변 등)
 *  - OVER_CLARIFY   : 바로 실행해도 되는데 되물음
 */
public class EvalJudge {

    private static final Set<String> ACTIONS = Set.of("createSchedule", "updateSchedule", "deleteSchedule");
    private static final String CLARIFY = "askForClarification";
    private static final String TIME_ONLY_SUFFIX = ".time";

    private final ObjectMapper objectMapper;

    public EvalJudge(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public enum ErrorType {
        CRITICAL("🔴 잘못된 실행"),
        WRONG_FUNCTION("🟠 함수 선택 오류"),
        OVER_CLARIFY("🟡 과잉 확인"),
        CALL_ERROR("⚫ 호출 실패"),
        NONE("정답");

        private final String label;

        ErrorType(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record Judgment(boolean pass, ErrorType errorType, String reason) {
        static Judgment ok() {
            return new Judgment(true, ErrorType.NONE, "");
        }
    }

    public Judgment judge(EvalCase.Expected expected, String actualFunction, String actualArgsJson) {
        if (actualFunction == null) {
            return new Judgment(false, ErrorType.WRONG_FUNCTION, "함수 호출 없이 텍스트로 응답");
        }

        String expectedFunction = expected.function();
        if (!expectedFunction.equals(actualFunction)) {
            return new Judgment(false, classifyFunctionMismatch(expectedFunction, actualFunction),
                    "기대 " + expectedFunction + " / 실제 " + actualFunction);
        }

        Map<String, Object> actualArgs = parseArgs(actualArgsJson);
        List<String> problems = new ArrayList<>();

        expected.argsOrEmpty().forEach((key, expectedValue) -> {
            String problem = compareArg(key, expectedValue, actualArgs);
            if (problem != null) problems.add(problem);
        });

        if (!expected.titleKeywordsOrEmpty().isEmpty()) {
            Object title = actualArgs.get("title");
            String normalizedTitle = title == null ? "" : removeSpaces(title.toString());
            for (String keyword : expected.titleKeywordsOrEmpty()) {
                if (!normalizedTitle.contains(removeSpaces(keyword))) {
                    problems.add("title에 '" + keyword + "' 없음 (실제 " + title + ")");
                }
            }
        }

        for (String forbiddenKey : expected.forbiddenOrEmpty()) {
            if (actualArgs.get(forbiddenKey) != null) {
                problems.add("말하지 않은 " + forbiddenKey + " 포함 (" + actualArgs.get(forbiddenKey) + ")");
            }
        }

        if (problems.isEmpty()) {
            return Judgment.ok();
        }

        // 실행 함수의 인자가 틀리면 사용자 일정이 잘못 바뀐다 → 치명적
        ErrorType type = ACTIONS.contains(actualFunction) ? ErrorType.CRITICAL : ErrorType.WRONG_FUNCTION;
        return new Judgment(false, type, String.join(", ", problems));
    }

    private ErrorType classifyFunctionMismatch(String expected, String actual) {
        // 하면 안 되는 실행을 했거나 다른 실행을 함 → 일정이 잘못 바뀜
        if (ACTIONS.contains(actual)) return ErrorType.CRITICAL;
        // 실행해야 하는데 되물음 → 불편하지만 피해는 없음
        if (ACTIONS.contains(expected) && CLARIFY.equals(actual)) return ErrorType.OVER_CLARIFY;
        return ErrorType.WRONG_FUNCTION;
    }

    private String compareArg(String key, Object expectedValue, Map<String, Object> actualArgs) {
        boolean timeOnly = key.endsWith(TIME_ONLY_SUFFIX);
        String field = timeOnly ? key.substring(0, key.length() - TIME_ONLY_SUFFIX.length()) : key;
        Object actualValue = actualArgs.get(field);

        if (actualValue == null) {
            return field + " 누락 (기대 " + expectedValue + ")";
        }

        boolean matched;
        try {
            matched = matches(field, timeOnly, expectedValue, actualValue);
        } catch (RuntimeException e) {
            matched = false;
        }

        return matched ? null : field + " 불일치 (기대 " + expectedValue + " / 실제 " + actualValue + ")";
    }

    private boolean matches(String field, boolean timeOnly, Object expected, Object actual) {
        if (timeOnly) {
            LocalDateTime actualDateTime = parseDateTime(actual.toString());
            return LocalTime.parse(expected.toString()).equals(actualDateTime.toLocalTime());
        }
        if (field.equals("dueTime")) {
            return LocalTime.parse(expected.toString()).equals(LocalTime.parse(actual.toString()));
        }
        if (field.endsWith("Time")) {
            return parseDateTime(expected.toString()).equals(parseDateTime(actual.toString()));
        }
        if (field.endsWith("Date")) {
            return parseDate(expected.toString()).equals(parseDate(actual.toString()));
        }
        if (expected instanceof Number) {
            return new BigDecimal(expected.toString()).compareTo(new BigDecimal(actual.toString())) == 0;
        }
        if (expected instanceof Collection<?> expectedList) {
            if (!(actual instanceof Collection<?> actualList)) return false;
            return toStringSet(expectedList).equals(toStringSet(actualList));
        }
        return expected.toString().trim().equals(actual.toString().trim());
    }

    /** "2026-12-16T15:00", "2026-12-16T15:00:00", "2026-12-16T15:00:00+09:00" 모두 같은 값으로 본다 */
    static LocalDateTime parseDateTime(String value) {
        try {
            return LocalDateTime.parse(value);
        } catch (RuntimeException e) {
            return OffsetDateTime.parse(value).toLocalDateTime();
        }
    }

    static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException e) {
            return parseDateTime(value).toLocalDate();
        }
    }

    private Set<String> toStringSet(Collection<?> values) {
        return values.stream().map(Object::toString).collect(Collectors.toSet());
    }

    private Map<String, Object> parseArgs(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String removeSpaces(String value) {
        return value.replaceAll("\\s+", "");
    }
}
