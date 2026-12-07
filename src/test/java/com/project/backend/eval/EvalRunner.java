package com.project.backend.eval;

import com.project.backend.domain.chat.function.FunctionDefinitionBuilder;
import com.project.backend.domain.chat.service.ChatPromptTemplate;
import com.project.backend.domain.nlp.client.FunctionCallResponse;
import com.project.backend.domain.nlp.client.LlmClient;
import com.project.backend.eval.EvalJudge.ErrorType;
import com.project.backend.eval.EvalJudge.Judgment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * 케이스 하나를 실제 서비스와 같은 순서로 LLM에 보내고 채점한다.
 *
 * 실제 서비스(ChatServiceImpl)와 같은 부분:
 *  - 시스템 프롬프트 생성 (ChatPromptTemplate.getSystemPrompt)
 *  - 함수 정의 생성 (FunctionDefinitionBuilder.build)
 *  - 사용자 메시지 상대 날짜 치환 (ChatPromptTemplate.replaceRelativeDates)
 *  - 1차 Function Calling 호출 (LlmClient.chatWithFunctions)
 *  - 모델 선택 (LlmModelRouter: 수정·삭제 요청이면 상위 모델)
 *
 * 다른 부분 (평가 범위 밖):
 *  - 일정 컨텍스트는 DB·벡터 검색 대신 고정 목록(EvalContextFixture)을 쓴다
 *  - 대화 기록 없이 단일 턴으로 보낸다
 *  - AI가 고른 함수를 실제로 실행하지 않는다 (FunctionCallHandler 호출 안 함)
 */
public class EvalRunner {

    private final LlmClient llmClient;
    private final ChatPromptTemplate promptTemplate;
    private final FunctionDefinitionBuilder functionDefinitionBuilder;
    private final EvalJudge judge;
    private final int runsPerCase;
    private final UnaryOperator<String> modelSelector;

    /**
     * @param modelSelector 사용자 원문 → 사용할 모델 (null이면 기본 모델). 운영의 LlmModelRouter::route와 같게 넘긴다
     */
    public EvalRunner(LlmClient llmClient,
                      ChatPromptTemplate promptTemplate,
                      FunctionDefinitionBuilder functionDefinitionBuilder,
                      EvalJudge judge,
                      int runsPerCase,
                      UnaryOperator<String> modelSelector) {
        this.llmClient = llmClient;
        this.promptTemplate = promptTemplate;
        this.functionDefinitionBuilder = functionDefinitionBuilder;
        this.judge = judge;
        this.runsPerCase = runsPerCase;
        this.modelSelector = modelSelector;
    }

    /**
     * @param model 실제로 응답한 모델 (호출 실패 시 null)
     */
    public record RunResult(String functionName, String arguments, long latencyMs, Judgment judgment,
                            String model, int promptTokens, int completionTokens) {
    }

    /**
     * @param routedModel 라우터가 고른 모델 (null이면 기본 모델)
     */
    public record CaseResult(EvalCase evalCase, String llmMessage, String routedModel, List<RunResult> runs) {

        public long passCount() {
            return runs.stream().filter(r -> r.judgment().pass()).count();
        }

        /** 과반 정답이면 정답 (3회 중 2회 이상) */
        public boolean pass() {
            return passCount() * 2 > runs.size();
        }

        /** 모든 회차가 같은 함수를 고르고 같은 판정을 받았는가 */
        public boolean consistent() {
            long distinct = runs.stream()
                    .map(r -> r.functionName() + "|" + r.judgment().pass())
                    .distinct()
                    .count();
            return distinct == 1;
        }

        public double averageLatencyMs() {
            return runs.stream().mapToLong(RunResult::latencyMs).average().orElse(0);
        }

        /** 오답일 때 대표 오답 유형: 가장 많이 나온 유형, 같으면 더 심각한 유형 */
        public ErrorType errorType() {
            if (pass()) return ErrorType.NONE;
            Map<ErrorType, Long> counts = runs.stream()
                    .map(r -> r.judgment().errorType())
                    .filter(t -> t != ErrorType.NONE)
                    .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
            return counts.entrySet().stream()
                    .max(Comparator.<Map.Entry<ErrorType, Long>>comparingLong(Map.Entry::getValue)
                            .thenComparing(e -> -e.getKey().ordinal()))
                    .map(Map.Entry::getKey)
                    .orElse(ErrorType.WRONG_FUNCTION);
        }

        /** 과반이 "서버 후보 확인"으로 정답 처리됐는가 (AI가 직접 되물은 것과 구분) */
        public boolean passedByServerClarification() {
            long count = runs.stream()
                    .filter(r -> r.judgment().pass() && r.judgment().serverClarified())
                    .count();
            return pass() && count * 2 > runs.size();
        }

        /** 리포트에 보여줄 첫 오답 회차 */
        public RunResult firstFailedRun() {
            return runs.stream().filter(r -> !r.judgment().pass()).findFirst().orElse(null);
        }
    }

    public CaseResult run(EvalCase evalCase) {
        String systemPrompt = promptTemplate.getSystemPrompt(EvalContextFixture.SCHEDULE_CONTEXT, null, null);
        List<Map<String, Object>> tools = functionDefinitionBuilder.build();
        String llmMessage = promptTemplate.replaceRelativeDates(evalCase.input());
        // 운영(ChatServiceImpl)과 같이 치환 전 사용자 원문으로 모델을 고른다
        String routedModel = modelSelector.apply(evalCase.input());

        List<RunResult> runs = new ArrayList<>();
        for (int i = 0; i < runsPerCase; i++) {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "user", "content", llmMessage));

            long start = System.nanoTime();
            try {
                FunctionCallResponse response = llmClient.chatWithFunctions(systemPrompt, messages, tools, routedModel);
                long latencyMs = (System.nanoTime() - start) / 1_000_000;
                Judgment judgment = judge.judge(evalCase.expected(), response.functionName(), response.functionArguments());
                runs.add(new RunResult(response.functionName(), response.functionArguments(), latencyMs, judgment,
                        response.model(), response.promptTokens(), response.completionTokens()));
            } catch (Exception e) {
                long latencyMs = (System.nanoTime() - start) / 1_000_000;
                runs.add(new RunResult(null, null, latencyMs,
                        new Judgment(false, ErrorType.CALL_ERROR, e.getClass().getSimpleName() + ": " + e.getMessage()),
                        null, 0, 0));
            }
        }
        return new CaseResult(evalCase, llmMessage, routedModel, runs);
    }
}
