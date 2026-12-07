package com.togather.search.service;

import com.togather.common.ai.GeminiClient;
import com.togather.common.ai.PromptTemplates;
import com.togather.common.enums.Provider;
import com.togather.content.domain.ContentRef;
import com.togather.content.repository.ContentRefRepository;
import com.togather.content.slack.service.SlackMessageFormat;
import com.togather.search.dto.SearchAnswerResponse;
import com.togather.search.dto.SearchResponse;
import com.togather.search.dto.SearchResponse.Item;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 통합 검색 AI 답변. 사용자가 "AI 답변 보기"를 눌렀을 때만 부른다. (검색할 때마다 Gemini를 부르지 않도록)
 * 평소 검색과 같은 결과(내 계정으로 볼 수 있는 자료만)에서 상위 몇 개의 본문 조각만 Gemini에 보내 짧은 답을 받는다.
 * 토큰을 아끼려고 자료 수와 조각 길이를 제한한다. (자료 3개 × 최대 600자, Slack 스레드는 최대 1,200자)
 * Slack 메시지는 답이 답글에 있는 경우가 많아("발표 누가 함?" → "내가 할게") 스레드 전체를 함께 넘긴다.
 */
@Service
@RequiredArgsConstructor
public class SearchAnswerService {

    /** Gemini에 넘기는 자료 수 */
    static final int MAX_SOURCES = 5;
    /** 다시 순서를 매길 후보 수 (기본 검색) */
    static final int CANDIDATE_POOL = 12;
    /** 결정 질문일 때 Slack 대화만 따로 찾는 수 */
    static final int SLACK_POOL = 8;
    static final int RRF_K = 10;
    /** 결정 발언 한 문장마다 (최대 2문장). 1위 하나의 RRF 값(1/11 ≈ 0.09)보다 작게, 두 문장이면 넘게 */
    static final double ANSWER_BONUS = 0.06;
    /** 답 없이 질문만 있는 글. 두 목록에서 함께 1·2위여도(≈0.17) 결정 발언이 있는 스레드보다 앞서지 않게 */
    static final double QUESTION_ONLY_PENALTY = 0.05;
    private static final java.util.regex.Pattern DECISION_QUESTION = java.util.regex.Pattern.compile(
            "누가|누구|담당|맡|하기로|정했|결정|확정");
    /** 담당·결정 발언 ("제가 할게요", "발표는 민준이가 맡기로", "담당: ○○") */
    private static final java.util.regex.Pattern ANSWER_CUE = java.util.regex.Pattern.compile(
            "할게|할께|하겠습니다|하겠어요|할래요|맡(?:을|겠|기로|아|았|는다|을게)|담당(?:자|은|는|:|으로|하기로|할)"
                    + "|하기로|로 정했|으로 정했|로 결정|으로 결정|확정");
    static final int MAX_SOURCE_CHARS = 600;
    static final int MAX_THREAD_CHARS = 1200;
    static final int MAX_THREAD_MESSAGES = 15;
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M/d HH:mm");

    private final SearchService searchService;
    private final ContentRefRepository contentRefRepository;
    private final GeminiClient geminiClient;
    private final PromptTemplates promptTemplates;
    private final SearchScheduleService searchScheduleService;

    /** Gemini 응답 형식 (resources/prompts/search-answer.txt) */
    record AiAnswer(Boolean found, String answer, List<Integer> sources) {
    }

    public SearchAnswerResponse answer(Long workspaceId, Long userId, String query, Collection<Provider> providers) {
        SearchResponse result = searchService.search(workspaceId, userId, query, providers, CANDIDATE_POOL);
        String q = result.query();
        boolean decision = isDecisionQuestion(q);
        // 여러 방식으로 찾은 순위 목록: 기본 검색 + (누가·담당·결정 질문이면) Slack 대화만 따로 찾은 결과
        List<List<Item>> rankings = new ArrayList<>();
        rankings.add(result.items());
        if (decision && (providers == null || providers.isEmpty() || providers.contains(Provider.SLACK))) {
            try {
                rankings.add(searchService.search(workspaceId, userId, q, List.of(Provider.SLACK), SLACK_POOL).items());
            } catch (RuntimeException e) {
                // Slack만 다시 찾기가 실패해도 기본 검색 결과로 답한다.
            }
        }
        List<Item> pool = rankings.stream().flatMap(List::stream)
                .collect(Collectors.toMap(Item::contentRefId, Function.identity(), (a, b) -> a, LinkedHashMap::new))
                .values().stream().toList();
        // 날짜를 묻는 질문이면 그 기간의 일정도 자료로 넘긴다. ("12월 초에 무슨 일정 있었지?")
        Optional<SearchResponse.Schedule> schedule = searchScheduleService.find(workspaceId, userId, q, providers);
        if (pool.isEmpty() && schedule.isEmpty()) {
            return new SearchAnswerResponse(q, false, "찾은 자료가 없어 답할 수 없어요.", List.of());
        }
        Map<Long, ContentRef> refs = contentRefRepository.findAllById(pool.stream().map(Item::contentRefId).toList())
                .stream().collect(Collectors.toMap(ContentRef::getContentRefId, Function.identity()));

        List<Source> ranked = rank(rankings, pool, refs, q, decision);
        List<Item> items = ranked.stream().map(Source::item).toList();
        StringBuilder sources = new StringBuilder();
        // 일정은 [1]로 맨 앞에 둔다. 검색 결과 번호는 그 뒤로 밀린다.
        int offset = schedule.isPresent() ? 1 : 0;
        schedule.ifPresent(s -> sources.append("[1] ").append(SearchScheduleService.describe(s)).append("\n\n"));
        for (int i = 0; i < ranked.size(); i++) {
            sources.append('[').append(i + 1 + offset).append("] ").append(header(ranked.get(i).item())).append('\n')
                    .append(ranked.get(i).text()).append("\n\n");
        }
        String prompt = promptTemplates.render("search-answer", Map.of(
                "today", PromptTemplates.today(LocalDate.now(ZONE)),
                "question", q,
                "sources", sources.toString().strip()));
        AiAnswer ai = geminiClient.generateJson(prompt, AiAnswer.class);

        boolean found = ai.found() == null || ai.found();
        String answer = ai.answer() == null || ai.answer().isBlank()
                ? "찾은 자료에서는 답을 찾지 못했어요." : ai.answer().strip();
        List<Item> cited = new ArrayList<>();
        for (Integer n : ai.sources() == null ? List.<Integer>of() : ai.sources()) {
            // 일정([1])은 검색 결과가 아니라 화면의 일정 카드로 보여 주므로 근거 목록에는 넣지 않는다.
            int at = n == null ? -1 : n - 1 - offset;
            if (at >= 0 && at < items.size() && !cited.contains(items.get(at))) {
                cited.add(items.get(at));
            }
        }
        return new SearchAnswerResponse(q, found, answer, found ? cited : List.of());
    }

    /** Gemini에 넘길 자료 하나: 검색 결과 + 넘길 본문(Slack이면 스레드 전체) */
    record Source(Item item, String text, double score) {
    }

    /**
     * 후보를 합쳐 Gemini에 넘길 순서를 정한다.
     * <ol>
     *   <li>RRF: 순위 목록마다 1/(k+순위)를 더한다. 여러 방식에서 함께 위에 오른 자료가 앞선다.
     *       (순위를 합치는 값이라 화면의 관련도 %와는 뜻이 다르다. 순서를 정할 때만 쓴다)</li>
     *   <li>같은 Slack 스레드에서 나온 메시지는 하나로 합친다. (스레드 전체를 넘기므로 중복이다)</li>
     *   <li>누가·담당·결정을 묻는 질문이면, 스레드·본문에 "할게요", "맡기로", "담당" 같은 결정 발언이 있는 자료를
     *       앞으로 올린다. 질문을 되풀이할 뿐 답이 없는 글(예: "발표 누가 함?"만 있는 메시지)은 뒤로 미룬다.</li>
     * </ol>
     */
    List<Source> rank(List<List<Item>> rankings, List<Item> pool, Map<Long, ContentRef> refs, String query,
                      boolean decision) {
        Map<Long, Double> rrf = new HashMap<>();
        for (List<Item> ranking : rankings) {
            for (int i = 0; i < ranking.size(); i++) {
                rrf.merge(ranking.get(i).contentRefId(), 1.0 / (RRF_K + i + 1), Double::sum);
            }
        }
        Map<Long, String> threadText = new HashMap<>();
        Map<String, Source> byThread = new LinkedHashMap<>();
        for (Item item : pool) {
            ContentRef ref = refs.get(item.contentRefId());
            String key = ref != null && ref.getProvider() == Provider.SLACK
                    ? "thread:" + (ref.getParentRefId() != null ? ref.getParentRefId() : ref.getContentRefId())
                    : "item:" + item.contentRefId();
            String text = ref == null ? item.snippet() : threadText.computeIfAbsent(
                    ref.getParentRefId() != null ? ref.getParentRefId() : ref.getContentRefId(),
                    ignored -> context(ref, query));
            // 같은 스레드의 메시지는 RRF 값을 더한다. (스레드 하나를 여러 메시지가 함께 가리킨 것)
            Source source = new Source(item, text, rrf.getOrDefault(item.contentRefId(), 0.0));
            byThread.merge(key, source, (a, b) -> new Source(a.item(), a.text(), a.score() + b.score()));
        }
        return byThread.values().stream()
                .map(s -> decision ? new Source(s.item(), s.text(), s.score() + answerBonus(s.text())) : s)
                .sorted(Comparator.comparingDouble(Source::score).reversed())
                .limit(MAX_SOURCES)
                .toList();
    }

    /** 결정·담당을 묻는 질문인지 ("발표 누가 담당하기로 했었지?") */
    static boolean isDecisionQuestion(String query) {
        return query != null && DECISION_QUESTION.matcher(query).find();
    }

    /**
     * 본문에 결정 발언이 있으면 더하는 점수. 결정 발언이 없고 물음표로 끝나는 글(질문만 있는 글)은 뺀다.
     * RRF 값(1위 약 0.09, 12위 약 0.045)과 견줘, 결정 발언이 있으면 하위 후보도 상위로 올라오게 정했다.
     * (임시값: 실제 질문 몇 개로 비교해 맞춘 것이 아니다)
     */
    static double answerBonus(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        // 물음표가 있는 문장은 질문이므로 결정 발언으로 세지 않는다. ("담당하기로 했었지?")
        int cues = 0;
        for (String sentence : text.split("\\n|(?<=[.!?。])\\s+")) {
            if (!sentence.contains("?") && ANSWER_CUE.matcher(sentence).find()) {
                cues++;
            }
        }
        if (cues > 0) {
            return ANSWER_BONUS * Math.min(2, cues);
        }
        return text.strip().endsWith("?") ? -QUESTION_ONLY_PENALTY : 0;
    }

    /** 자료 머리말: 출처 · 제목 · 작성자 · 날짜 */
    private static String header(Item item) {
        String source = switch (item.provider()) {
            case SLACK -> "Slack";
            case NOTION -> "Notion";
            case GOOGLE_DRIVE -> "Drive";
            default -> item.provider().name();
        };
        StringBuilder sb = new StringBuilder("(").append(source);
        if (item.title() != null && !item.title().isBlank()) {
            sb.append(" · ").append(item.title());
        }
        if (item.authorName() != null) {
            sb.append(" · ").append(item.authorName());
        }
        if (item.createdAt() != null) {
            sb.append(" · ").append(DATE.format(item.createdAt()));
        }
        return sb.append(')').toString();
    }

    /** Slack이면 그 메시지가 속한 스레드 전체(첫 메시지 + 답글), 아니면 가장 잘 맞는 조각 */
    String context(ContentRef ref, String query) {
        if (ref.getProvider() != Provider.SLACK) {
            return excerpt(ref, query);
        }
        ContentRef root = ref.getParentRefId() == null ? ref
                : contentRefRepository.findById(ref.getParentRefId()).orElse(ref);
        List<ContentRef> thread = new ArrayList<>();
        thread.add(root);
        if (root.getContentRefId() != null) {
            contentRefRepository.findAllByParentRefIdOrderByCreatedAtAsc(root.getContentRefId()).stream()
                    .filter(reply -> !reply.isOriginDeleted())
                    .limit(MAX_THREAD_MESSAGES)
                    .forEach(thread::add);
        }
        if (thread.size() == 1) {
            return excerpt(ref, query);
        }
        StringBuilder sb = new StringBuilder();
        for (ContentRef m : thread) {
            String text = SlackMessageFormat.parse(m.getContent()).text();
            String line = (m.getAuthorName() == null ? "?" : m.getAuthorName()) + ": "
                    + (text == null ? "" : text.strip().replaceAll("\\s+", " "));
            if (sb.length() + line.length() > MAX_THREAD_CHARS) {
                sb.append('…');
                break;
            }
            sb.append(line).append('\n');
        }
        return sb.toString().strip();
    }

    /** 검색어 낱말이 가장 많이 들어 있는 조각을 최대 600자로. Slack은 메시지 글 전체(대개 짧다) */
    static String excerpt(ContentRef ref, String query) {
        String text;
        if (ref.getProvider() == Provider.SLACK) {
            text = SlackMessageFormat.parse(ref.getContent()).text();
        } else {
            List<String> chunks = ContentIndexService.chunksOf(ref);
            text = chunks.isEmpty() ? ref.getContent() : bestChunk(chunks, query);
        }
        String flat = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return flat.length() <= MAX_SOURCE_CHARS ? flat : flat.substring(0, MAX_SOURCE_CHARS) + "…";
    }

    private static String bestChunk(List<String> chunks, String query) {
        String[] words = query == null ? new String[0] : query.toLowerCase().split("\\s+");
        String best = chunks.get(0);
        int bestHits = -1;
        for (String chunk : chunks) {
            String lower = chunk.toLowerCase();
            int hits = 0;
            for (String w : words) {
                if (w.length() >= 2 && lower.contains(w)) {
                    hits++;
                }
            }
            if (hits > bestHits) {
                best = chunk;
                bestHits = hits;
            }
        }
        return best;
    }
}
