package com.project.backend.domain.chat;

import com.project.backend.domain.chat.function.FunctionDefinitionBuilder;
import com.project.backend.domain.chat.service.ChatPromptTemplate;
import com.project.backend.global.config.ClockConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Clock 주입 후 "오늘/내일/다음 주" 계산이 고정 시계를 따르는지 확인한다.
 * 기준 시각: 2026-12-09(수) 10:00 KST — LLM 평가셋과 같은 기준.
 */
class ClockFixedDateTest {

    private static final Clock FIXED = Clock.fixed(
            ZonedDateTime.of(2026, 12, 9, 10, 0, 0, 0, ClockConfig.SEOUL).toInstant(),
            ClockConfig.SEOUL);

    @Test
    @DisplayName("함수 정의의 날짜 힌트가 고정 시계 기준으로 생성된다")
    void functionDefinitionUsesFixedClock() {
        FunctionDefinitionBuilder builder = new FunctionDefinitionBuilder(FIXED);

        List<Map<String, Object>> tools = builder.build();

        String json = tools.toString();
        assertThat(json).contains("오늘=2026-12-09");
        assertThat(json).contains("내일=2026-12-10");
        assertThat(json).contains("다음주수요일=2026-12-16");
    }

    @Test
    @DisplayName("사용자 메시지의 상대 날짜 치환이 고정 시계 기준으로 동작한다")
    void replaceRelativeDatesUsesFixedClock() {
        ChatPromptTemplate template = new ChatPromptTemplate(FIXED);

        String replaced = template.replaceRelativeDates("다음주 수요일 3시에 팀 회의 잡아줘");

        assertThat(replaced).startsWith("2026-12-16(다음주 수요일)");
    }
}
