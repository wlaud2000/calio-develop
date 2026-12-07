package com.project.backend.domain.nlp.client;

import java.util.List;
import java.util.Map;

public interface LlmClient {
    String chat(String systemPrompt, String userPrompt);

    String chatWithHistory(String systemPrompt, List<Map<String, String>> messages);

    // tool_calls 메시지는 "tool_calls" 키에 List 형태의 중첩 구조가 필요 -> messages를 Map<String, Object>로 받는 이유
    FunctionCallResponse chatWithFunctions(String systemPrompt,
                                           List<Map<String, Object>> messages,
                                           List<Map<String, Object>> tools);

    /**
     * 모델을 지정해서 호출한다. model이 null이면 설정된 기본 모델을 쓴다.
     * 수정·삭제처럼 틀리면 피해가 큰 요청만 상위 모델로 보내기 위해 사용한다 (LlmModelRouter).
     */
    FunctionCallResponse chatWithFunctions(String systemPrompt,
                                           List<Map<String, Object>> messages,
                                           List<Map<String, Object>> tools,
                                           String model);
}
