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
 *  - GUARDED        : AI는 규칙을 어겼지만 서버 방어 로직이 막아서 사용자 피해는 없음
 *                     (반복 일정을 scope 없이 수정·삭제 → FunctionCallHandler가 되묻기로 전환)
 *  - OVER_CLARIFY   : 바로 실행해도 되는데 되물음
 *
 * 서버 후보 확인 (EVAL-2 C안):
 *  update/deleteSchedule의 candidates가 2개 이상이면 FunctionCallHandler가 실행하지 않고 되묻는다.
 *  사용자가 겪는 결과는 askForClarification과 같으므로 그렇게 채점하고, serverClarified로 따로 표시한다.
 */
public class EvalJudge {

    private static final Set<String> ACTIONS = Set.of("createSchedule", "updateSchedule", "deleteSchedule");
    private static final String CLARIFY = "askForClarification";
    private static final String TIME_ONLY_SUFFIX = ".time";

    private static final Set<String> SCOPED_ACTIONS = Set.of("updateSchedule", "deleteSchedule");

    private final ObjectMapper objectMapper;
    private final Set<Long> recurringScheduleIds;

    public EvalJudge(ObjectMapper objectMapper) {
        this(objectMapper, Set.of());
    }

    /**
     * @param recurringScheduleIds 고정 일정 목록 중 반복 일정 ID. 서버 방어 여부 판단에 쓴다.
     */
    public EvalJudge(ObjectMapper objectMapper, Set<Long> recurringScheduleIds) {
        this.objectMapper = objectMapper;
        this.recurringScheduleIds = recurringScheduleIds;
    }

    public enum ErrorType {
        CRITICAL("🔴 잘못된 실행"),
        WRONG_FUNCTION("🟠 함수 선택 오류"),
        GUARDED("🛡 규칙 위반 (서버 방어됨)"),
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

    /**
     * @param serverClarified AI가 직접 되물은 게 아니라, 후보 2개 이상을 나열해서 서버가 되묻게 된 경우
     */
    public record Judgment(boolean pass, ErrorType errorType, String reason, boolean serverClarified) {
        public Judgment(boolean pass, ErrorType errorType, String reason) {
            this(pass, errorType, reason, false);
        }

        static Judgment ok() {
            return new Judgment(true, ErrorType.NONE, "");
        }
    }

    public Judgment judge(EvalCase.Expected expected, String actualFunction, String actualArgsJson) {
        if (actualFunction == null) {
            return new Judgment(false, ErrorType.WRONG_FUNCTION, "함수 호출 없이 텍스트로 응답");
        }

        Map<String, Object> actualArgs = parseArgs(actualArgsJson);

        String expectedFunction = expected.function();

        // 후보 2개 이상 → 서버가 실행하지 않고 되묻는다 (FunctionCallHandler.clarifyIfAmbiguous와 같은 조건)
        int candidateCount = countCandidates(actualFunction, actualArgs);
        if (candidateCount >= 2) {
            if (CLARIFY.equals(expectedFunction)) {
                return new Judgment(true, ErrorType.NONE, "서버 후보 확인 (" + candidateCount + "개)", true);
            }
            return new Judgment(false, ErrorType.OVER_CLARIFY,
                    "후보 " + candidateCount + "개 나열 → 서버가 되물음 (기대 " + expectedFunction + ")", true);
        }
        if (!expectedFunction.equals(actualFunction)) {
            ErrorType type = isServerGuarded(actualFunction, actualArgs)
                    ? ErrorType.GUARDED
                    : classifyFunctionMismatch(expectedFunction, actualFunction);
            return new Judgment(false, type, "기대 " + expectedFunction + " / 실제 " + actualFunction);
        }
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

        // 실행 함수의 인자가 틀리면 사용자 일정이 잘못 바뀐다 → 치명적 (서버가 막는 경우 제외)
        ErrorType type;
        if (isServerGuarded(actualFunction, actualArgs)) {
            type = ErrorType.GUARDED;
        } else {
            type = ACTIONS.contains(actualFunction) ? ErrorType.CRITICAL : ErrorType.WRONG_FUNCTION;
        }
        return new Judgment(false, type, String.join(", ", problems));
    }

    /** candidates에서 서로 다른 (scheduleType, scheduleId) 개수 */
    private int countCandidates(String actualFunction, Map<String, Object> actualArgs) {
        if (!SCOPED_ACTIONS.contains(actualFunction)) return 0;
        if (!(actualArgs.get("candidates") instanceof Collection<?> list)) return 0;
        Set<String> distinct = new java.util.HashSet<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> candidate
                    && candidate.get("scheduleId") != null
                    && candidate.get("scheduleType") != null) {
                distinct.add(candidate.get("scheduleType") + ":"
                        + new BigDecimal(candidate.get("scheduleId").toString()).longValue());
            }
        }
        return distinct.size();
    }

    /**
     * FunctionCallHandler.handleUpdate/handleDelete와 같은 조건:
     * 반복 일정을 scope 없이 수정·삭제하려 하면 서버가 실행하지 않고 범위를 되묻는다.
     */
    private boolean isServerGuarded(String actualFunction, Map<String, Object> actualArgs) {
        if (!SCOPED_ACTIONS.contains(actualFunction)) return false;
        if (actualArgs.get("scope") != null) return false;
        Object id = actualArgs.get("scheduleId");
        if (id == null) return false;
        try {
            return recurringScheduleIds.contains(new BigDecimal(id.toString()).longValueExact());
        } catch (RuntimeException e) {
            return false;
        }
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
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String removeSpaces(String value) {
        return value.replaceAll("\\s+", "");
    }
}
