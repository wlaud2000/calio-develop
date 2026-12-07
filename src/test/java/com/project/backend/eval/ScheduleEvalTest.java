package com.project.backend.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.backend.domain.chat.function.FunctionDefinitionBuilder;
import com.project.backend.domain.chat.service.ChatPromptTemplate;
import com.project.backend.domain.chat.service.LlmModelRouter;
import com.project.backend.domain.nlp.client.OpenAiLlmClient;
import com.project.backend.eval.EvalRunner.CaseResult;
import com.project.backend.global.config.LlmConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Calio 챗봇 LLM 평가.
 *
 * 실제 OpenAI API를 호출하므로 일반 test에서는 제외되고 evalTest 태스크로만 실행된다.
 *   LLM_API_KEY=... ./gradlew evalTest
 *
 * 선택 환경변수:
 *   EVAL_MODEL  (기본 gpt-4o-mini)
 *   EVAL_RUNS   (기본 3)
 *   EVAL_CASES  (기본 eval/schedule-eval.json, test 클래스패스 기준)
 *   EVAL_MUTATION_MODEL (예: gpt-4o) 설정 시 수정·삭제 요청만 이 모델로 보낸다 (운영 LlmModelRouter와 같은 규칙)
 *   EVAL_PRICES (예: gpt-4o-mini=0.15/0.60,gpt-4o=2.50/10.00) 1M 토큰당 입력/출력 USD. 측정일의 공식 가격표 값을 넣는다
 *
 * Spring 컨텍스트를 띄우지 않는다. DB·Redis·Qdrant 없이 프롬프트 생성과 LLM 호출만 사용한다.
 */
@Tag("eval")
class ScheduleEvalTest {

    @Test
    void 평가셋_실행() throws Exception {
        String apiKey = System.getenv("LLM_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            // 조용히 건너뛰면 실행된 것처럼 보이므로 명확하게 실패시킨다
            throw new IllegalStateException(
                    "LLM_API_KEY 환경변수가 없습니다. 'read -s LLM_API_KEY && export LLM_API_KEY' 후 다시 실행하세요.");
        }

        String model = envOrDefault("EVAL_MODEL", "gpt-4o-mini");
        int runsPerCase = Integer.parseInt(envOrDefault("EVAL_RUNS", "3"));
        String casesPath = envOrDefault("EVAL_CASES", "eval/schedule-eval.json");
        String mutationModel = System.getenv("EVAL_MUTATION_MODEL");
        EvalReport.Prices prices = EvalReport.Prices.parse(System.getenv("EVAL_PRICES"));

        ObjectMapper objectMapper = new ObjectMapper();
        List<EvalCase> cases = loadCases(objectMapper, casesPath);

        LlmConfig config = createLlmConfig(apiKey, model, mutationModel);
        LlmModelRouter router = new LlmModelRouter(config);

        EvalRunner runner = new EvalRunner(
                new OpenAiLlmClient(config, config.webClient()),
                createPromptTemplate(),
                new FunctionDefinitionBuilder(EvalContextFixture.CLOCK),
                new EvalJudge(objectMapper, EvalContextFixture.RECURRING_SCHEDULE_IDS),
                runsPerCase,
                router::route
        );

        List<CaseResult> results = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            EvalCase evalCase = cases.get(i);
            CaseResult result = runner.run(evalCase);
            results.add(result);
            System.out.printf("[%d/%d] %s %s (%d/%d) %s%s%n",
                    i + 1, cases.size(),
                    result.pass() ? "✅" : "❌",
                    evalCase.id(), result.passCount(), result.runs().size(),
                    evalCase.input(),
                    result.routedModel() == null ? "" : "  → " + result.routedModel());
        }

        String report = EvalReport.render(results,
                new EvalReport.Meta(model, mutationModel, runsPerCase, casesPath, currentCommit(), prices));
        Path saved = EvalReport.save(report);

        System.out.println();
        System.out.println(report);
        System.out.println("리포트 저장: " + saved);

        // EVAL-1은 기준선 측정이라 정확도 기준선으로 실패시키지 않는다 (EVAL-4에서 추가)
        assertThat(results).hasSize(cases.size());
    }

    private LlmConfig createLlmConfig(String apiKey, String model, String mutationModel) {
        LlmConfig config = new LlmConfig();
        config.setProvider("openai");
        config.setApiKey(apiKey);
        config.setModel(model);
        config.setMutationModel(mutationModel);
        return config;
    }

    private ChatPromptTemplate createPromptTemplate() {
        ChatPromptTemplate template = new ChatPromptTemplate(EvalContextFixture.CLOCK);
        ReflectionTestUtils.setField(template, "systemPromptResource",
                new ClassPathResource("prompts/chat-system-prompt.txt"));
        template.init();
        return template;
    }

    private List<EvalCase> loadCases(ObjectMapper objectMapper, String path) throws Exception {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return objectMapper.readValue(in, new TypeReference<List<EvalCase>>() {
            });
        }
    }

    /** 리포트에 어떤 코드로 측정했는지 남긴다. 커밋 안 된 변경이 있으면 -dirty */
    private String currentCommit() {
        try {
            String hash = runGit("rev-parse", "--short", "HEAD");
            String status = runGit("status", "--porcelain");
            return status.isBlank() ? hash : hash + "-dirty";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String runGit(String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) out.append(line).append("\n");
        }
        process.waitFor();
        return out.toString().trim();
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
