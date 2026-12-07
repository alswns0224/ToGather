package com.togather.perf;

import com.togather.analysis.dto.AnalysisResultDTO;
import com.togather.analysis.service.AnalysisService;
import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.ContentRefService.ContentRefUpsert;
import com.togather.content.slack.client.SlackApiClient;
import com.togather.search.client.EmbeddingClient;
import com.togather.search.client.VectorStore;
import com.togather.support.EmbeddedPostgresConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 성능 시험 P3: Slack 논의 분석 30초 이내 (p95 ≤ 30,000ms, 실패율 ≤ 10%).
 * 실제 Gemini(기본 + 예비 모델)를 부른다. 그래서 평소 테스트에서는 건너뛰고, P3_PERF=true일 때만 돈다.
 * 시험용 스레드 15개를 내장 DB에 넣고 ① 하나씩 10건 → ② 동시 5건을 분석한다. (Gemini 호출 15회)
 * 결과는 표준 출력과 perf/results/p3_*.md에 남긴다.
 *
 * <pre>P3_PERF=true ./gradlew test --tests '*P3AnalysisPerfTest*'</pre>
 */
@EnabledIfEnvironmentVariable(named = "P3_PERF", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://unused",
        "spring.datasource.username=unused",
        "spring.datasource.password=unused",
        "togather.app-url=http://localhost:5173",
        "togather.token-key=integration-test-key",
        "togather.scheduling.enabled=false",
        "togather.member-access.enabled=false"
})
@Import(EmbeddedPostgresConfig.class)
class P3AnalysisPerfTest {

    private static final long TARGET_MS = 30_000;

    @Autowired AnalysisService analysisService;
    @Autowired ContentRefService contents;
    @Autowired JdbcTemplate jdbc;
    @Value("${togather.gemini.model}") String model;
    @Value("${togather.gemini.fallback-model:}") String fallbackModel;
    @Value("${togather.gemini.timeout-seconds}") int timeoutSeconds;

    // 분석 외의 외부 호출(Slack·검색 색인)은 막는다.
    @MockitoBean SlackApiClient slackApi;
    @MockitoBean EmbeddingClient embedding;
    @MockitoBean VectorStore vectorStore;

    record Run(String phase, int no, String topic, int messages, long ms, String result) {
        boolean ok() {
            return result.equals("REVIEWING") || result.equals("NO_CONTENT");
        }
    }

    @Test
    void P3_논의_분석_시간() throws Exception {
        Long user = jdbc.queryForObject("""
                INSERT INTO users (google_sub, email, name, created_at, updated_at)
                VALUES (?, 'perf@example.com', '시험', now(), now()) RETURNING user_id
                """, Long.class, UUID.randomUUID().toString());
        Long ws = jdbc.queryForObject("""
                INSERT INTO workspace (name, created_at, updated_at) VALUES ('P3 시험', now(), now())
                RETURNING workspace_id
                """, Long.class);
        jdbc.update("""
                INSERT INTO workspace_member (workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, 'OWNER', now(), now())
                """, ws, user);

        List<Discussion> threads = Discussions.all();
        List<Long> roots = new ArrayList<>();
        for (int i = 0; i < threads.size(); i++) {
            roots.add(seed(ws, i, threads.get(i)));
        }

        List<Run> runs = new ArrayList<>();
        // ① 하나씩 10건
        for (int i = 0; i < 10; i++) {
            runs.add(analyze("하나씩", i + 1, ws, user, roots.get(i), threads.get(i)));
            System.out.println("[P3] " + runs.getLast());
        }
        // ② 동시 5건
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<Run>> futures = new ArrayList<>();
            for (int i = 10; i < 15; i++) {
                int idx = i;
                Callable<Run> task = () -> analyze("동시 5", idx + 1, ws, user, roots.get(idx), threads.get(idx));
                futures.add(pool.submit(task));
            }
            for (Future<Run> f : futures) {
                runs.add(f.get());
                System.out.println("[P3] " + runs.getLast());
            }
        } finally {
            pool.shutdown();
        }
        report(runs);
    }

    private Run analyze(String phase, int no, Long ws, Long user, Long root, Discussion thread) {
        long start = System.nanoTime();
        String result;
        try {
            AnalysisResultDTO dto = analysisService.analyzeThread(ws, root, user);
            result = String.valueOf(dto.status());
        } catch (RuntimeException e) {
            result = "ERROR(" + e.getClass().getSimpleName() + ")";
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        return new Run(phase, no, thread.topic(), thread.messages().size(), ms, result);
    }

    private Long seed(Long ws, int index, Discussion thread) {
        LocalDateTime base = LocalDateTime.now().minusHours(2).plusMinutes(index);
        String channel = "CPERF";
        ContentRefDTO root = null;
        for (int m = 0; m < thread.messages().size(); m++) {
            String[] msg = thread.messages().get(m);
            LocalDateTime at = base.plusSeconds(m * 40L);
            String ts = "1700000" + String.format("%03d", index) + "." + String.format("%06d", m);
            ContentRefDTO saved = contents.upsert(new ContentRefUpsert(ws, null, Provider.SLACK, ContentType.MESSAGE,
                    channel + ":" + ts + ":" + ws, channel, root == null ? null : root.contentRefId(), "#p3-시험",
                    msg[1], null, at, at, "U" + msg[0].hashCode(), msg[0]));
            if (root == null) {
                root = saved;
            }
        }
        return root.contentRefId();
    }

    private void report(List<Run> runs) throws IOException {
        List<Long> sorted = runs.stream().map(Run::ms).sorted().toList();
        long p50 = percentile(sorted, 50);
        long p95 = percentile(sorted, 95);
        long max = sorted.getLast();
        long failed = runs.stream().filter(r -> !r.ok()).count();
        long over = runs.stream().filter(r -> r.ms() > TARGET_MS).count();
        boolean pass = p95 <= TARGET_MS && failed * 10 <= runs.size();

        StringBuilder sb = new StringBuilder();
        sb.append("# P3 Slack 논의 분석 — ").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
                .append("\n\n");
        sb.append("- 모델: ").append(model).append(" / 예비: ").append(fallbackModel.isBlank() ? "(없음)" : fallbackModel)
                .append(" / 제한 시간 ").append(timeoutSeconds).append("초\n");
        sb.append("- 방법: 시험용 스레드 15개(메시지 6~10개)를 내장 DB에 넣고 AnalysisService.analyzeThread를 직접 호출 ")
                .append("(POST /analyses와 같은 처리, HTTP 제외). 하나씩 10건 → 동시 5건.\n\n");
        sb.append("| 판정 | p50 | p95 | 최대 | 실패 | 30초 초과 |\n|---|---|---|---|---|---|\n");
        sb.append(String.format("| %s | %.1f초 | %.1f초 | %.1f초 | %d/%d | %d건 |%n%n", pass ? "합격" : "불합격",
                p50 / 1000.0, p95 / 1000.0, max / 1000.0, failed, runs.size(), over));
        sb.append("| 구분 | # | 주제 | 메시지 | 시간 | 결과 |\n|---|---|---|---|---|---|\n");
        runs.stream().sorted(Comparator.comparingInt(Run::no)).forEach(r -> sb.append(String.format(
                "| %s | %d | %s | %d | %.1f초 | %s |%n", r.phase(), r.no(), r.topic(), r.messages(), r.ms() / 1000.0,
                r.result())));
        System.out.println("\n" + sb);

        Path dir = Path.of("..", "perf", "results");
        Files.createDirectories(dir);
        Path file = dir.resolve("p3_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")) + ".md");
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        System.out.println("[P3] 결과 파일: " + file.toAbsolutePath().normalize());
    }

    /** 가장 가까운 순위 방식 백분위수 */
    private static long percentile(List<Long> sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.size());
        return sorted.get(Math.max(0, rank - 1));
    }

    record Discussion(String topic, List<String[]> messages) {
    }
}
