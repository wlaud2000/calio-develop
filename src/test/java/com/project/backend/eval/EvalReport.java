package com.project.backend.eval;

import com.project.backend.eval.EvalJudge.ErrorType;
import com.project.backend.eval.EvalRunner.CaseResult;
import com.project.backend.eval.EvalRunner.RunResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 평가 결과를 마크다운으로 만든다. 노션·옵시디언에 그대로 붙여넣을 수 있다.
 */
public final class EvalReport {

    private static final Pattern CATEGORY_NUMBER = Pattern.compile("^C(\\d+)");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter BASE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd (E) HH:mm", Locale.KOREAN);

    private EvalReport() {
    }

    public record Meta(String model, String mutationModel, int runsPerCase, String casesPath, String commit,
                       Prices prices) {
    }

    /**
     * 모델별 1M 토큰당 단가 (USD). 예: "gpt-4o-mini=0.15/0.60,gpt-4o=2.50/10.00"
     * 응답 모델 이름(gpt-4o-mini-2024-07-18)은 가장 길게 일치하는 접두어로 찾는다.
     */
    public record Prices(String raw, Map<String, double[]> perModel) {

        public static Prices parse(String raw) {
            Map<String, double[]> map = new LinkedHashMap<>();
            if (raw != null && !raw.isBlank()) {
                for (String entry : raw.split(",")) {
                    String[] kv = entry.trim().split("=");
                    if (kv.length != 2) continue;
                    String[] io = kv[1].split("/");
                    if (io.length != 2) continue;
                    map.put(kv[0].trim(), new double[]{Double.parseDouble(io[0]), Double.parseDouble(io[1])});
                }
            }
            return new Prices(raw, map);
        }

        public boolean isEmpty() {
            return perModel.isEmpty();
        }

        /** 1회 호출 비용 (USD) */
        public Double cost(String model, double promptTokens, double completionTokens) {
            double[] price = find(model);
            if (price == null) return null;
            return (promptTokens * price[0] + completionTokens * price[1]) / 1_000_000.0;
        }

        private double[] find(String model) {
            if (model == null) return null;
            return perModel.entrySet().stream()
                    .filter(e -> model.startsWith(e.getKey()))
                    .max(Comparator.comparingInt(e -> e.getKey().length()))
                    .map(Map.Entry::getValue)
                    .orElse(null);
        }
    }

    public static String render(List<CaseResult> results, Meta meta) {
        StringBuilder sb = new StringBuilder();

        sb.append("# Calio LLM 평가 리포트\n\n");
        sb.append("- 실행 시각: ").append(LocalDateTime.now().withNano(0)).append("\n");
        sb.append("- 기준 시각: ").append(EvalContextFixture.BASE_TIME.format(BASE_TIME_FORMAT)).append(" KST\n");
        sb.append("- 모델: ").append(meta.model());
        if (meta.mutationModel() != null && !meta.mutationModel().isBlank()) {
            sb.append(" (수정·삭제 요청 → ").append(meta.mutationModel()).append(")");
        }
        sb.append(" / temperature 0.3 (운영 설정)\n");
        sb.append("- 실행: 케이스당 ").append(meta.runsPerCase()).append("회, 과반 정답이면 정답\n");
        sb.append("- 커밋: `").append(meta.commit()).append("`\n");
        sb.append("- 평가셋: `").append(meta.casesPath()).append("` (").append(results.size()).append("건)\n\n");

        long serverClarified = results.stream().filter(CaseResult::passedByServerClarification).count();
        if (serverClarified > 0) {
            sb.append("> 정답 중 ").append(serverClarified)
                    .append("건은 AI가 후보를 2개 이상 나열해 서버가 되물은 경우 (서버 후보 확인)\n\n");
        }

        appendCategoryTable(sb, results);
        appendErrorTypeTable(sb, results);
        appendFailures(sb, results);
        appendUnstable(sb, results);
        appendRouting(sb, results, meta);
        appendCost(sb, results, meta);

        return sb.toString();
    }

    public static Path save(String report) throws IOException {
        Path dir = Path.of("build", "eval-reports");
        Files.createDirectories(dir);
        Path file = dir.resolve("eval-" + LocalDateTime.now().format(FILE_TIME) + ".md");
        Files.writeString(file, report, StandardCharsets.UTF_8);
        return file.toAbsolutePath();
    }

    private static void appendCategoryTable(StringBuilder sb, List<CaseResult> results) {
        Map<String, List<CaseResult>> byCategory = new LinkedHashMap<>();
        results.stream()
                .sorted(Comparator.comparingInt((CaseResult r) -> categoryNumber(r.evalCase().category()))
                        .thenComparing(r -> r.evalCase().category()))
                .forEach(r -> byCategory.computeIfAbsent(r.evalCase().category(), k -> new ArrayList<>()).add(r));

        sb.append("## 카테고리별 결과\n\n");
        sb.append("| 카테고리 | 건수 | 정답 | 정확도 | 일관성 | 평균 응답(ms) |\n");
        sb.append("|---|---:|---:|---:|---:|---:|\n");
        byCategory.forEach((category, list) -> sb.append(row(category, list)));
        sb.append(row("**전체**", results)).append("\n");
    }

    private static String row(String label, List<CaseResult> list) {
        long total = list.size();
        long passed = list.stream().filter(CaseResult::pass).count();
        long consistent = list.stream().filter(CaseResult::consistent).count();
        double latency = list.stream().mapToDouble(CaseResult::averageLatencyMs).average().orElse(0);
        return String.format("| %s | %d | %d | %s | %s | %.0f |%n",
                label, total, passed, percent(passed, total), percent(consistent, total), latency);
    }

    private static void appendErrorTypeTable(StringBuilder sb, List<CaseResult> results) {
        Map<ErrorType, Long> counts = new EnumMap<>(ErrorType.class);
        results.stream()
                .filter(r -> !r.pass())
                .forEach(r -> counts.merge(r.errorType(), 1L, Long::sum));

        sb.append("## 오답 유형\n\n");
        if (counts.isEmpty()) {
            sb.append("오답 없음\n\n");
            return;
        }
        sb.append("| 유형 | 건수 |\n|---|---:|\n");
        counts.forEach((type, count) -> sb.append("| ").append(type.label()).append(" | ").append(count).append(" |\n"));
        sb.append("\n");
    }

    private static void appendFailures(StringBuilder sb, List<CaseResult> results) {
        List<CaseResult> failures = results.stream().filter(r -> !r.pass()).toList();
        if (failures.isEmpty()) return;

        sb.append("## 오답 목록\n\n");
        sb.append("| ID | 입력 | LLM에 전달된 문장 | 유형 | 정답 회차 | 기대 | 실제 (첫 오답 회차) | 사유 |\n");
        sb.append("|---|---|---|---|---:|---|---|---|\n");
        for (CaseResult r : failures) {
            RunResult failed = r.firstFailedRun();
            String actual = failed == null ? "-"
                    : failed.functionName() + " " + (failed.arguments() == null ? "" : failed.arguments());
            sb.append("| ").append(r.evalCase().id())
                    .append(" | ").append(cell(r.evalCase().input()))
                    .append(" | ").append(cell(r.llmMessage()))
                    .append(" | ").append(r.errorType().label())
                    .append(" | ").append(r.passCount()).append("/").append(r.runs().size())
                    .append(" | ").append(cell(r.evalCase().expected().function()))
                    .append(" | ").append(cell(actual))
                    .append(" | ").append(cell(failed == null ? "" : failed.judgment().reason()))
                    .append(" |\n");
        }
        sb.append("\n");
    }

    private static void appendUnstable(StringBuilder sb, List<CaseResult> results) {
        List<CaseResult> unstable = results.stream().filter(r -> !r.consistent()).toList();
        if (unstable.isEmpty()) return;

        sb.append("## 흔들린 케이스 (회차마다 결과가 다름)\n\n");
        sb.append("| ID | 입력 | 회차별 결과 | 틀린 회차 상세 |\n|---|---|---|---|\n");
        for (CaseResult r : unstable) {
            StringBuilder runs = new StringBuilder();
            StringBuilder failures = new StringBuilder();
            for (int i = 0; i < r.runs().size(); i++) {
                RunResult run = r.runs().get(i);
                if (!runs.isEmpty()) runs.append(" / ");
                runs.append(run.judgment().pass() ? "✅ " : "❌ ").append(run.functionName());

                // 과반이 정답이면 오답 목록에 안 나오므로, 틀린 회차의 사유와 인자를 여기서 보여준다
                if (!run.judgment().pass()) {
                    if (!failures.isEmpty()) failures.append(" / ");
                    failures.append(i + 1).append("회차: ").append(run.judgment().reason())
                            .append(" → ").append(run.arguments() == null ? "-" : run.arguments());
                }
            }
            sb.append("| ").append(r.evalCase().id())
                    .append(" | ").append(cell(r.evalCase().input()))
                    .append(" | ").append(cell(runs.toString()))
                    .append(" | ").append(cell(failures.toString(), 400))
                    .append(" |\n");
        }
        sb.append("\n");
    }

    /** 라우터가 어떤 케이스를 상위 모델로 보냈는지. 키워드 규칙이 빠뜨리거나 잘못 잡은 케이스를 확인한다 */
    private static void appendRouting(StringBuilder sb, List<CaseResult> results, Meta meta) {
        if (meta.mutationModel() == null || meta.mutationModel().isBlank()) return;

        long routed = results.stream().filter(r -> r.routedModel() != null).count();
        sb.append("## 라우팅 (수정·삭제 → ").append(meta.mutationModel()).append(")\n\n");
        sb.append("- 상위 모델로 보낸 케이스: ").append(routed).append(" / ").append(results.size()).append("\n");

        // C6~C8은 모두 수정·삭제 요청 → 기본 모델로 갔으면 키워드 누락
        List<String> missed = results.stream()
                .filter(r -> r.routedModel() == null && isMutationCategory(r.evalCase().category()))
                .map(r -> r.evalCase().id() + " " + r.evalCase().input())
                .toList();
        // C1~C5, C10은 수정·삭제가 아님 → 상위 모델로 갔으면 오탐
        List<String> falsePositive = results.stream()
                .filter(r -> r.routedModel() != null && isNonMutationCategory(r.evalCase().category()))
                .map(r -> r.evalCase().id() + " " + r.evalCase().input())
                .toList();

        sb.append("- 수정·삭제인데 기본 모델로 간 케이스 (키워드 누락): ")
                .append(missed.isEmpty() ? "없음" : String.join(" / ", missed)).append("\n");
        sb.append("- 수정·삭제가 아닌데 상위 모델로 간 케이스 (오탐): ")
                .append(falsePositive.isEmpty() ? "없음" : String.join(" / ", falsePositive)).append("\n\n");
    }

    private static boolean isMutationCategory(String category) {
        int n = categoryNumber(category);
        return n >= 6 && n <= 8;
    }

    private static boolean isNonMutationCategory(String category) {
        int n = categoryNumber(category);
        return (n >= 1 && n <= 5) || n == 10;
    }

    /**
     * 함수 호출 단계(1회 호출)의 토큰과 예상 비용.
     * 실제 메시지 하나는 날짜 추출·응답 문장 생성까지 LLM을 최대 3번 부르므로 전체 비용이 아니다.
     */
    private static void appendCost(StringBuilder sb, List<CaseResult> results, Meta meta) {
        List<RunResult> runs = results.stream()
                .flatMap(r -> r.runs().stream())
                .filter(run -> run.model() != null)
                .toList();
        if (runs.isEmpty()) return;

        sb.append("## 토큰·비용 (함수 호출 단계, 1회 호출 기준)\n\n");
        sb.append("| 응답 모델 | 호출 수 | 평균 입력 토큰 | 평균 출력 토큰 | 1,000회당 예상 비용 |\n");
        sb.append("|---|---:|---:|---:|---:|\n");

        Map<String, List<RunResult>> byModel = new LinkedHashMap<>();
        runs.forEach(run -> byModel.computeIfAbsent(run.model(), k -> new ArrayList<>()).add(run));
        byModel.forEach((model, list) -> {
            double in = list.stream().mapToInt(RunResult::promptTokens).average().orElse(0);
            double out = list.stream().mapToInt(RunResult::completionTokens).average().orElse(0);
            Double cost = meta.prices().cost(model, in, out);
            sb.append(String.format("| %s | %d | %.0f | %.0f | %s |%n",
                    model, list.size(), in, out, cost == null ? "단가 없음" : String.format("$%.2f", cost * 1000)));
        });
        sb.append("\n");

        if (meta.prices().isEmpty()) {
            sb.append("> EVAL_PRICES를 넣으면 비용이 계산된다.\n\n");
            return;
        }
        sb.append("- 단가 (1M 토큰당 입력/출력 USD): `").append(meta.prices().raw()).append("`\n\n");

        appendRoutingCostSimulation(sb, runs, meta);
    }

    /**
     * 실제 사용자의 수정·삭제 비율은 모른다 (대화 로그가 Redis TTL로 만료).
     * 비율을 가정해 범위로 보여준다. 두 모델은 같은 토크나이저를 쓰므로 평균 토큰 수는 공통으로 쓴다.
     */
    private static void appendRoutingCostSimulation(StringBuilder sb, List<RunResult> runs, Meta meta) {
        if (meta.mutationModel() == null || meta.mutationModel().isBlank()) return;

        double in = runs.stream().mapToInt(RunResult::promptTokens).average().orElse(0);
        double out = runs.stream().mapToInt(RunResult::completionTokens).average().orElse(0);
        Double base = meta.prices().cost(meta.model(), in, out);
        Double upper = meta.prices().cost(meta.mutationModel(), in, out);
        if (base == null || upper == null) {
            sb.append("> 기본 모델과 상위 모델의 단가가 모두 있어야 라우팅 비용을 계산할 수 있다.\n\n");
            return;
        }

        sb.append("### 라우팅 비용 시뮬레이션 (수정·삭제 비율 가정)\n\n");
        sb.append("| 구성 | 1,000회당 예상 비용 | 전부 기본 모델 대비 |\n|---|---:|---:|\n");
        sb.append(String.format("| 전부 %s | $%.2f | 1.00x |%n", meta.model(), base * 1000));
        for (int ratio : new int[]{10, 20, 30}) {
            double blended = base * (100 - ratio) / 100.0 + upper * ratio / 100.0;
            sb.append(String.format("| 수정·삭제 %d%%만 %s | $%.2f | %.2fx |%n",
                    ratio, meta.mutationModel(), blended * 1000, blended / base));
        }
        sb.append(String.format("| 전부 %s | $%.2f | %.2fx |%n%n", meta.mutationModel(), upper * 1000, upper / base));
        sb.append(String.format("> 평균 입력 %.0f / 출력 %.0f 토큰 기준. 실제 비율은 운영 로그(LLM usage)로 확인해야 한다.%n%n", in, out));
    }

    private static int categoryNumber(String category) {
        if (category == null) return Integer.MAX_VALUE;
        Matcher m = CATEGORY_NUMBER.matcher(category);
        return m.find() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    private static String percent(long part, long total) {
        return total == 0 ? "-" : String.format("%.1f%%", part * 100.0 / total);
    }

    /** 마크다운 표 안에서 깨지지 않게 정리 */
    private static String cell(String value) {
        return cell(value, 160);
    }

    private static String cell(String value, int maxLength) {
        if (value == null) return "";
        String oneLine = value.replace("|", "\\|").replace("\n", " ");
        return oneLine.length() > maxLength ? oneLine.substring(0, maxLength - 3) + "..." : oneLine;
    }
}
