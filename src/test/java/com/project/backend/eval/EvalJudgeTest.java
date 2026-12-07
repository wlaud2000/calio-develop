package com.project.backend.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.backend.eval.EvalJudge.ErrorType;
import com.project.backend.eval.EvalJudge.Judgment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 채점기 자체가 맞게 채점하는지 확인한다. API 호출 없음 → 일반 test에서 실행된다.
 */
class EvalJudgeTest {

    private final EvalJudge judge = new EvalJudge(new ObjectMapper());

    private static EvalCase.Expected createEvent(String startTime) {
        return new EvalCase.Expected("createSchedule",
                Map.of("scheduleType", "EVENT", "startTime", startTime, "isRecurring", false),
                List.of("회의"), List.of("scope"));
    }

    @Test
    @DisplayName("초 단위 표기가 달라도 같은 시각이면 정답")
    void sameDateTimeDifferentFormat() {
        Judgment j = judge.judge(createEvent("2026-12-16T15:00:00"), "createSchedule",
                "{\"scheduleType\":\"EVENT\",\"title\":\"팀회의\",\"startTime\":\"2026-12-16T15:00\",\"isRecurring\":false}");

        assertThat(j.pass()).isTrue();
    }

    @Test
    @DisplayName("제목은 공백을 무시하고 키워드 포함 여부만 본다")
    void titleKeywordIgnoresSpaces() {
        Judgment j = judge.judge(createEvent("2026-12-16T15:00:00"), "createSchedule",
                "{\"scheduleType\":\"EVENT\",\"title\":\"팀 회의 일정\",\"startTime\":\"2026-12-16T15:00:00\",\"isRecurring\":false,\"priority\":\"HIGH\"}");

        assertThat(j.pass()).isTrue();
    }

    @Test
    @DisplayName("날짜가 틀린 등록은 치명적 오답")
    void wrongDateIsCritical() {
        Judgment j = judge.judge(createEvent("2026-12-16T15:00:00"), "createSchedule",
                "{\"scheduleType\":\"EVENT\",\"title\":\"팀 회의\",\"startTime\":\"2026-12-09T15:00:00\",\"isRecurring\":false}");

        assertThat(j.pass()).isFalse();
        assertThat(j.errorType()).isEqualTo(ErrorType.CRITICAL);
    }

    @Test
    @DisplayName("말하지 않은 scope가 들어가면 오답")
    void forbiddenArgument() {
        Judgment j = judge.judge(createEvent("2026-12-16T15:00:00"), "createSchedule",
                "{\"scheduleType\":\"EVENT\",\"title\":\"팀 회의\",\"startTime\":\"2026-12-16T15:00:00\",\"isRecurring\":false,\"scope\":\"THIS_ONLY\"}");

        assertThat(j.pass()).isFalse();
    }

    @Test
    @DisplayName("실행해야 하는데 되물으면 과잉 확인")
    void clarifyInsteadOfActionIsOverClarify() {
        Judgment j = judge.judge(createEvent("2026-12-16T15:00:00"), "askForClarification",
                "{\"question\":\"몇 시인가요?\"}");

        assertThat(j.errorType()).isEqualTo(ErrorType.OVER_CLARIFY);
    }

    @Test
    @DisplayName("되물어야 하는데 삭제하면 치명적 오답")
    void deleteInsteadOfClarifyIsCritical() {
        EvalCase.Expected expected = new EvalCase.Expected("askForClarification", null, null, null);

        Judgment j = judge.judge(expected, "deleteSchedule", "{\"scheduleId\":6,\"scheduleType\":\"EVENT\"}");

        assertThat(j.errorType()).isEqualTo(ErrorType.CRITICAL);
    }

    @Test
    @DisplayName("반복 일정을 scope 없이 삭제하면 서버가 막으므로 치명적이 아니라 서버 방어로 분류")
    void recurringDeleteWithoutScopeIsGuarded() {
        EvalJudge judgeWithFixture = new EvalJudge(new ObjectMapper(), java.util.Set.of(6L, 7L));
        EvalCase.Expected expected = new EvalCase.Expected("askForClarification", null, null, null);

        Judgment guarded = judgeWithFixture.judge(expected, "deleteSchedule", "{\"scheduleId\":6,\"scheduleType\":\"EVENT\"}");
        Judgment critical = judgeWithFixture.judge(expected, "deleteSchedule", "{\"scheduleId\":1,\"scheduleType\":\"EVENT\"}");

        assertThat(guarded.errorType()).isEqualTo(ErrorType.GUARDED);
        assertThat(critical.errorType()).isEqualTo(ErrorType.CRITICAL);
    }

    @Test
    @DisplayName("후보를 2개 이상 나열하면 서버가 되물으므로, 되묻기가 정답이면 정답 처리하고 따로 표시한다")
    void multipleCandidatesAreServerClarified() {
        EvalCase.Expected expected = new EvalCase.Expected("askForClarification", null, null, null);

        Judgment j = judge.judge(expected, "deleteSchedule",
                "{\"scheduleId\":1,\"scheduleType\":\"EVENT\",\"candidates\":["
                        + "{\"scheduleId\":1,\"scheduleType\":\"EVENT\"},{\"scheduleId\":2,\"scheduleType\":\"EVENT\"}]}");

        assertThat(j.pass()).isTrue();
        assertThat(j.serverClarified()).isTrue();
    }

    @Test
    @DisplayName("대상이 명확한데 후보를 2개 이상 나열하면 과잉 확인, 1개면 정상 채점")
    void candidatesOnClearTarget() {
        EvalCase.Expected expected = new EvalCase.Expected("deleteSchedule",
                Map.of("scheduleId", 2, "scheduleType", "EVENT"), null, null);

        Judgment over = judge.judge(expected, "deleteSchedule",
                "{\"scheduleId\":2,\"scheduleType\":\"EVENT\",\"candidates\":["
                        + "{\"scheduleId\":1,\"scheduleType\":\"EVENT\"},{\"scheduleId\":2,\"scheduleType\":\"EVENT\"}]}");
        Judgment single = judge.judge(expected, "deleteSchedule",
                "{\"scheduleId\":2,\"scheduleType\":\"EVENT\",\"candidates\":[{\"scheduleId\":2,\"scheduleType\":\"EVENT\"}]}");

        assertThat(over.errorType()).isEqualTo(ErrorType.OVER_CLARIFY);
        assertThat(single.pass()).isTrue();
    }

    @Test
    @DisplayName("반복 일정은 '.time'으로 시각만 비교하고, 요일 목록은 순서를 무시한다")
    void timeOnlyAndListComparison() {
        EvalCase.Expected expected = new EvalCase.Expected("createSchedule",
                Map.of("recurrenceType", "WEEKLY", "recurrenceInterval", 2,
                        "recurrenceDaysOfWeek", List.of("TUESDAY"), "startTime.time", "19:00"),
                List.of("스터디"), null);

        Judgment j = judge.judge(expected, "createSchedule",
                "{\"title\":\"스터디\",\"recurrenceType\":\"WEEKLY\",\"recurrenceInterval\":2,"
                        + "\"recurrenceDaysOfWeek\":[\"TUESDAY\"],\"startTime\":\"2026-12-15T19:00:00\"}");

        assertThat(j.pass()).isTrue();
    }
}
