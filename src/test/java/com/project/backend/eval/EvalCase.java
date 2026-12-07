package com.project.backend.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * 평가셋 한 건.
 *
 * @param id       케이스 ID (예: C2-001)
 * @param category 카테고리 (예: C2_상대날짜)
 * @param input    사용자 입력 문장
 * @param style    말투 (반말, 정중체, 붙여쓰기, 생략형 등)
 * @param source   입력 출처 (self, survey, friend, generated)
 * @param expected 정답
 * @param note     왜 이게 정답인지
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvalCase(
        String id,
        String category,
        String input,
        String style,
        String source,
        Expected expected,
        String note
) {

    /**
     * @param function      정답 함수 이름
     * @param args          채점할 인자만 적는다. 적지 않은 인자는 무시한다.
     *                      키 뒤에 ".time"을 붙이면 날짜는 무시하고 시각만 비교한다 (예: "startTime.time": "19:00")
     * @param titleKeywords title에 반드시 포함되어야 하는 키워드 (공백 무시)
     * @param forbidden     들어가 있으면 오답인 인자 (예: 사용자가 말하지 않은 scope)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Expected(
            String function,
            Map<String, Object> args,
            List<String> titleKeywords,
            List<String> forbidden
    ) {
        public Map<String, Object> argsOrEmpty() {
            return args == null ? Map.of() : args;
        }

        public List<String> titleKeywordsOrEmpty() {
            return titleKeywords == null ? List.of() : titleKeywords;
        }

        public List<String> forbiddenOrEmpty() {
            return forbidden == null ? List.of() : forbidden;
        }
    }
}
