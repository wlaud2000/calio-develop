package com.project.backend.domain.chat.service;

import com.project.backend.global.config.LlmConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class LlmModelRouterTest {

    private LlmModelRouter router(String mutationModel) {
        LlmConfig config = new LlmConfig();
        config.setModel("gpt-4o-mini");
        config.setMutationModel(mutationModel);
        return new LlmModelRouter(config);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "회의 취소해줘", "치과 일정 지워줘", "보고서 제출 할 일 삭제해줘", "다음 주 스터디만 빼줘",
            "회의 4시로 바꿔줘", "회식 장소 강남역으로 변경해줘", "내일 일정 7시로 옮겨줘",
            "보고서 제출 금요일로 미뤄줘", "내일 프로젝트 회의 30분 앞당겨줘", "오늘 팀 회의 없어졌어",
            "오늘 운동은 건너뛸게, 오늘 것만 삭제해줘"
    })
    @DisplayName("수정·삭제 요청은 상위 모델로 보낸다")
    void mutationGoesToUpperModel(String message) {
        assertThat(router("gpt-4o").route(message)).isEqualTo("gpt-4o");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "다음 주 수요일 3시에 팀 회의 잡아줘", "내일까지 기획서 쓰기", "이번 주 일정 뭐 있어?",
            "회식 어디서 해?", "고마워!", "격주 화요일 저녁 7시에 스터디 등록해줘"
    })
    @DisplayName("등록·조회·대화는 기본 모델 (null)")
    void othersUseDefaultModel(String message) {
        assertThat(router("gpt-4o").route(message)).isNull();
    }

    @Test
    @DisplayName("상위 모델 설정이 없으면 라우팅하지 않는다")
    void noRoutingWithoutMutationModel() {
        assertThat(router(null).route("회의 취소해줘")).isNull();
        assertThat(router("").route("회의 취소해줘")).isNull();
    }
}
