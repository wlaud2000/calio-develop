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

    public record Meta(String model, int runsPerCase, String casesPath, String commit) {
    }

    public static String render(List<CaseResult> results, Meta meta) {
        StringBuilder sb = new StringBuilder();

        sb.append("# Calio LLM 평가 리포트\n\n");
        sb.append("- 실행 시각: ").append(LocalDateTime.now().withNano(0)).append("\n");
        sb.append("- 기준 시각: ").append(EvalContextFixture.BASE_TIME.format(BASE_TIME_FORMAT)).append(" KST\n");
        sb.append("- 모델: ").append(meta.model()).append(" / temperature 0.3 (운영 설정)\n");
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
