package com.project.backend.eval;

import com.project.backend.global.config.ClockConfig;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * 평가 고정 조건.
 * 모든 케이스가 같은 기준 시각과 같은 기존 일정 목록 위에서 채점된다.
 */
public final class EvalContextFixture {

    private EvalContextFixture() {
    }

    /** 기준 시각: 2026-12-09(수) 10:00 KST */
    public static final ZonedDateTime BASE_TIME =
            ZonedDateTime.of(2026, 12, 9, 10, 0, 0, 0, ClockConfig.SEOUL);

    public static final Clock CLOCK = Clock.fixed(BASE_TIME.toInstant(), ClockConfig.SEOUL);

    /** 고정 일정 목록 중 반복 일정·반복 할 일 ID (서버 방어 판단용) */
    public static final Set<Long> RECURRING_SCHEDULE_IDS = Set.of(6L, 7L);

    /**
     * 기존 일정 목록. ScheduleContextBuilder가 만드는 형식과 같게 맞춘다.
     * 함정:
     *  - "회의"가 2개 (ID:1, ID:2) → 대상 불특정 되묻기 테스트
     *  - 반복 일정 (ID:6), 반복 할 일 (ID:7) → 범위 되묻기 테스트
     */
    public static final String SCHEDULE_CONTEXT = """
            [일정]
            - [ID:6, TYPE:EVENT] 12월 8일 (화) 19:00~21:00: 알고리즘 스터디 (반복일정)
            - [ID:1, TYPE:EVENT] 12월 9일 (수) 14:00~15:00: 팀 회의
            - [ID:2, TYPE:EVENT] 12월 10일 (목) 15:00~16:00: 프로젝트 회의
            - [ID:5, TYPE:EVENT] 12월 10일 (목) 19:00~21:00: 회식
            - [ID:3, TYPE:EVENT] 12월 11일 (금) 15:00~16:00: 치과
            [할 일]
            • [ID:7, TYPE:TODO] 12월 9일 (수): 운동하기 (반복할일)
            • [ID:4, TYPE:TODO] 12월 10일 (목): 보고서 제출""";
}
