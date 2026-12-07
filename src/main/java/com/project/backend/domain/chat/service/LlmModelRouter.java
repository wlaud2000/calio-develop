package com.project.backend.domain.chat.service;

import com.project.backend.global.config.LlmConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 요청 종류에 따라 Function Calling에 쓸 모델을 고른다.
 *
 * 배경 (EVAL-2 측정, 평가셋 89건):
 *  - gpt-4o-mini는 "회의 취소해줘"처럼 대상이 여러 개인 수정·삭제에서 확인 없이 하나를 골라 실행했다.
 *    프롬프트 강화, 후보 나열 + 서버 판단으로도 개선이 미미했다 (대상 불특정 🔴 7 → 6 → 5건).
 *  - 같은 평가셋에서 gpt-4o는 대상 불특정 케이스를 모두 맞혔다.
 *  - 반면 등록(일정/할 일 구분)은 gpt-4o-mini가 더 정확했고, gpt-4o는 토큰 단가가 훨씬 비싸다.
 *
 * 그래서 틀리면 기존 일정이 망가지는 수정·삭제 요청만 상위 모델로 보낸다.
 * LLM으로 의도를 분류하면 호출이 하나 더 늘어나므로 키워드 규칙으로 판단한다.
 * 키워드를 놓친 요청은 기본 모델로 가고, 대상 불특정은 FunctionCallHandler의 후보 확인이 한 번 더 막는다.
 */
@Component
@RequiredArgsConstructor
public class LlmModelRouter {

    /** 수정·삭제 의도를 나타내는 표현 (어간 기준으로 활용형까지 잡는다) */
    static final List<String> MUTATION_KEYWORDS = List.of(
            "취소", "삭제", "지워", "지우", "빼줘", "빼 줘",
            "바꿔", "바꾸", "변경", "수정", "옮겨", "옮기",
            "미뤄", "미루", "당겨", "없어졌", "건너뛸", "건너뛰"
    );

    private final LlmConfig llmConfig;

    /**
     * @return 수정·삭제 요청이면 상위 모델, 아니면 null (클라이언트가 기본 모델 사용)
     */
    public String route(String userMessage) {
        String mutationModel = llmConfig.getMutationModel();
        if (mutationModel == null || mutationModel.isBlank() || userMessage == null) {
            return null;
        }
        return isMutation(userMessage) ? mutationModel : null;
    }

    static boolean isMutation(String userMessage) {
        return MUTATION_KEYWORDS.stream().anyMatch(userMessage::contains);
    }
}
