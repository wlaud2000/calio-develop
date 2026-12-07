package com.project.backend.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 현재 시각의 출처를 Clock 빈 하나로 모은다.
 * 운영에서는 서울 시간 기준 시스템 시계를 쓰고,
 * 테스트(LLM 평가 등)에서는 고정 시계로 교체해 "오늘/내일" 같은 상대 날짜의 정답을 고정한다.
 */
@Configuration
public class ClockConfig {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Bean
    public Clock clock() {
        return Clock.system(SEOUL);
    }
}
