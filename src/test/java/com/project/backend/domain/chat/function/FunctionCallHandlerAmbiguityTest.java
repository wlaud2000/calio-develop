package com.project.backend.domain.chat.function;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.backend.domain.chat.enums.ActionType;
import com.project.backend.domain.event.entity.Event;
import com.project.backend.domain.event.repository.EventRepository;
import com.project.backend.domain.event.service.command.EventCommandService;
import com.project.backend.domain.todo.repository.TodoRepository;
import com.project.backend.domain.todo.service.command.TodoCommandService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 대상 불특정 방어: 후보가 2개 이상이면 수정·삭제를 실행하지 않고 되묻는다.
 */
class FunctionCallHandlerAmbiguityTest {

    private static final Long MEMBER_ID = 1L;

    private EventCommandService eventCommandService;
    private EventRepository eventRepository;
    private FunctionCallHandler handler;

    @BeforeEach
    void setUp() {
        eventCommandService = mock(EventCommandService.class);
        eventRepository = mock(EventRepository.class);
        handler = new FunctionCallHandler(
                eventCommandService,
                mock(TodoCommandService.class),
                eventRepository,
                mock(TodoRepository.class),
                new ObjectMapper(),
                Clock.systemDefaultZone()
        );

        stubEvent(1L, "팀 회의", LocalDateTime.of(2026, 12, 9, 14, 0));
        stubEvent(2L, "프로젝트 회의", LocalDateTime.of(2026, 12, 10, 15, 0));
    }

    private void stubEvent(Long id, String title, LocalDateTime startTime) {
        Event event = mock(Event.class);
        when(event.getTitle()).thenReturn(title);
        when(event.getStartTime()).thenReturn(startTime);
        when(event.getIsAllDay()).thenReturn(false);
        when(eventRepository.findByIdAndMemberId(id, MEMBER_ID)).thenReturn(Optional.of(event));
    }

    @Test
    @DisplayName("후보가 2개면 삭제하지 않고 후보 목록으로 되묻는다")
    void deleteWithTwoCandidatesClarifies() {
        String args = """
                {"scheduleId":1,"scheduleType":"EVENT",
                 "candidates":[{"scheduleId":1,"scheduleType":"EVENT"},{"scheduleId":2,"scheduleType":"EVENT"}]}""";

        ScheduleActionResult result = handler.handle("deleteSchedule", args, MEMBER_ID);

        assertThat(result.action()).isEqualTo(ActionType.CLARIFYING);
        assertThat(result.scheduleId()).isNull();   // 반복 일정용 pendingContext가 저장되지 않아야 한다
        assertThat(result.summary()).contains("팀 회의 (12월 9일 14:00)", "프로젝트 회의 (12월 10일 15:00)");
        verify(eventCommandService, never()).deleteEvent(anyLong(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("후보가 2개면 수정도 실행하지 않는다")
    void updateWithTwoCandidatesClarifies() {
        String args = """
                {"scheduleId":1,"scheduleType":"EVENT","startTime":"2026-12-09T16:00:00",
                 "candidates":[{"scheduleId":1,"scheduleType":"EVENT"},{"scheduleId":2,"scheduleType":"EVENT"}]}""";

        ScheduleActionResult result = handler.handle("updateSchedule", args, MEMBER_ID);

        assertThat(result.action()).isEqualTo(ActionType.CLARIFYING);
        assertThat(result.summary()).startsWith("어떤 일정을 수정할까요?");
    }

    @Test
    @DisplayName("같은 후보가 중복되거나 다른 회원 일정이 섞여 실제 후보가 1개면 되묻지 않는다")
    void duplicateOrForeignCandidatesAreIgnored() {
        // ID:99는 다른 회원 일정 → findByIdAndMemberId가 비어 있음
        when(eventRepository.findByIdAndMemberId(99L, MEMBER_ID)).thenReturn(Optional.empty());
        String args = """
                {"scheduleId":1,"scheduleType":"EVENT",
                 "candidates":[{"scheduleId":1,"scheduleType":"EVENT"},{"scheduleId":1,"scheduleType":"EVENT"},
                               {"scheduleId":99,"scheduleType":"EVENT"}]}""";

        ScheduleActionResult result = handler.handle("deleteSchedule", args, MEMBER_ID);

        assertThat(result.action()).isNotEqualTo(ActionType.CLARIFYING);
    }
}
