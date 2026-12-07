package com.togather.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.togather.common.ai.GeminiClient;
import com.togather.common.ai.PromptTemplates;
import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.content.domain.ContentRef;
import com.togather.content.repository.ContentRefRepository;
import com.togather.search.dto.SearchAnswerResponse;
import com.togather.search.dto.SearchResponse;
import com.togather.search.dto.SearchResponse.Item;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SearchAnswerServiceTest {

    @Mock SearchService searchService;
    @Mock ContentRefRepository contentRefRepository;
    @Mock GeminiClient geminiClient;
    @Mock PromptTemplates promptTemplates;
    @Mock SearchScheduleService searchScheduleService;
    @InjectMocks SearchAnswerService service;

    private static Item item(long id, Provider provider, String title, String snippet) {
        return new Item(id, provider, title, snippet, null, LocalDateTime.of(2026, 12, 1, 23, 57), "백민준", 0.8,
                "", List.of());
    }

    private static ContentRef slack(long id, String text) {
        ContentRef ref = ContentRef.builder().workspaceId(1L).provider(Provider.SLACK).contentType(ContentType.MESSAGE)
                .originId("C1:" + id).channelId("C1").title("#최종발표").content(text).build();
        ReflectionTestUtils.setField(ref, "contentRefId", id);
        return ref;
    }

    @Test
    void 상위_자료만_보내고_AI가_고른_근거만_돌려준다() {
        List<Item> items = List.of(item(1, Provider.SLACK, "#최종발표", "발표 내가 할게"),
                item(2, Provider.NOTION, "발표 Q&A", "예상 질문"), item(3, Provider.SLACK, "#최종발표", "리허설"));
        when(searchService.search(eq(1L), eq(9L), eq("발표 담당"), any(), eq(SearchAnswerService.CANDIDATE_POOL)))
                .thenReturn(new SearchResponse("발표 담당", items, 0));
        when(contentRefRepository.findAllById(any())).thenReturn(List.of(slack(1, "발표 내가 할게 ㅇㅇ")));
        when(promptTemplates.render(eq("search-answer"), anyMap())).thenReturn("prompt");
        when(geminiClient.generateJson(anyString(), eq(SearchAnswerService.AiAnswer.class)))
                .thenReturn(new SearchAnswerService.AiAnswer(true, "백민준이 발표를 맡기로 했어요.", List.of(1, 1, 7)));

        SearchAnswerResponse res = service.answer(1L, 9L, "발표 담당", null);

        assertThat(res.found()).isTrue();
        assertThat(res.answer()).isEqualTo("백민준이 발표를 맡기로 했어요.");
        assertThat(res.sources()).extracting(Item::contentRefId).containsExactly(1L); // 중복·범위 밖 번호는 버린다
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
        verify(promptTemplates).render(eq("search-answer"), vars.capture());
        assertThat(vars.getValue().get("sources")).contains("[1] (Slack · #최종발표 · 백민준", "발표 내가 할게 ㅇㅇ",
                "[2] (Notion · 발표 Q&A", "[3]");
    }

    @Test
    void 찾은_자료가_없으면_AI를_부르지_않는다() {
        when(searchService.search(eq(1L), eq(9L), eq("없는 내용"), any(), eq(SearchAnswerService.CANDIDATE_POOL)))
                .thenReturn(new SearchResponse("없는 내용", List.of(), 0));

        SearchAnswerResponse res = service.answer(1L, 9L, "없는 내용", null);

        assertThat(res.found()).isFalse();
        assertThat(res.sources()).isEmpty();
        verify(geminiClient, never()).generateJson(anyString(), any());
    }

    @Test
    void 자료로_답할_수_없다고_하면_근거를_보여주지_않는다() {
        when(searchService.search(eq(1L), eq(9L), eq("점심 메뉴"), any(), eq(SearchAnswerService.CANDIDATE_POOL)))
                .thenReturn(new SearchResponse("점심 메뉴", List.of(item(1, Provider.SLACK, "#최종발표", "발표")), 0));
        when(contentRefRepository.findAllById(any())).thenReturn(List.of(slack(1, "발표 내가 할게")));
        when(promptTemplates.render(eq("search-answer"), anyMap())).thenReturn("prompt");
        when(geminiClient.generateJson(anyString(), eq(SearchAnswerService.AiAnswer.class)))
                .thenReturn(new SearchAnswerService.AiAnswer(false, "찾은 자료에서는 답을 찾지 못했어요.", List.of(1)));

        SearchAnswerResponse res = service.answer(1L, 9L, "점심 메뉴", null);

        assertThat(res.found()).isFalse();
        assertThat(res.sources()).isEmpty();
    }

    @Test
    void Slack_자료는_답글까지_스레드_전체를_넘긴다() {
        ContentRef root = slack(10, "발표 누가 함?");
        ContentRef reply = slack(11, "발표는 내가 할게");
        ReflectionTestUtils.setField(reply, "parentRefId", 10L);
        ReflectionTestUtils.setField(root, "authorName", "이찬서");
        ReflectionTestUtils.setField(reply, "authorName", "백민준");
        when(contentRefRepository.findAllByParentRefIdOrderByCreatedAtAsc(10L)).thenReturn(List.of(reply));
        when(contentRefRepository.findById(10L)).thenReturn(java.util.Optional.of(root));

        assertThat(service.context(root, "발표 담당")).isEqualTo("이찬서: 발표 누가 함?\n백민준: 발표는 내가 할게");
        assertThat(service.context(reply, "발표 담당")).isEqualTo("이찬서: 발표 누가 함?\n백민준: 발표는 내가 할게");
    }

    @Test
    void 담당_질문은_결정_발언이_있는_스레드를_질문만_있는_자료보다_앞에_둔다() {
        // 기본 검색: 질문을 되풀이한 시연 문서·질문 메시지가 위, 답글이 달린 스레드는 아래
        Item demoDoc = item(1, Provider.NOTION, "시연 문서", "발표는 누가 담당하기로 했나요?");
        Item question = item(2, Provider.SLACK, "#잡담", "발표 누가 하기로 했지?");
        Item threadRoot = item(3, Provider.SLACK, "#최종발표", "최종 발표 준비");
        when(searchService.search(eq(1L), eq(9L), eq("발표 누가 담당하기로 했었지?"), any(),
                eq(SearchAnswerService.CANDIDATE_POOL)))
                .thenReturn(new SearchResponse("발표 누가 담당하기로 했었지?", List.of(demoDoc, question, threadRoot), 0));
        // Slack만 다시 찾으면 스레드의 답글이 나온다 (같은 스레드라 하나로 합쳐진다)
        Item threadReply = item(4, Provider.SLACK, "#최종발표", "제가 할게요");
        when(searchService.search(eq(1L), eq(9L), eq("발표 누가 담당하기로 했었지?"), eq(List.of(Provider.SLACK)),
                eq(SearchAnswerService.SLACK_POOL)))
                .thenReturn(new SearchResponse("발표 누가 담당하기로 했었지?", List.of(question, threadReply), 0));
        ContentRef doc = ContentRef.builder().workspaceId(1L).provider(Provider.NOTION).contentType(ContentType.PAGE)
                .originId("p1").title("시연 문서").content("발표는 누가 담당하기로 했나요?").build();
        ReflectionTestUtils.setField(doc, "contentRefId", 1L);
        ContentRef q = slack(2, "발표 누가 하기로 했지?");
        ContentRef root = slack(3, "최종 발표 준비");
        ContentRef reply = slack(4, "제가 할게요");
        ReflectionTestUtils.setField(reply, "parentRefId", 3L);
        ReflectionTestUtils.setField(root, "authorName", "이찬서");
        ReflectionTestUtils.setField(reply, "authorName", "백민준");
        when(contentRefRepository.findAllById(any())).thenReturn(List.of(doc, q, root, reply));
        when(contentRefRepository.findById(3L)).thenReturn(java.util.Optional.of(root));
        when(contentRefRepository.findAllByParentRefIdOrderByCreatedAtAsc(3L)).thenReturn(List.of(reply));
        when(promptTemplates.render(eq("search-answer"), anyMap())).thenReturn("prompt");
        when(geminiClient.generateJson(anyString(), eq(SearchAnswerService.AiAnswer.class)))
                .thenReturn(new SearchAnswerService.AiAnswer(true, "백민준이 발표를 맡기로 했어요.", List.of(1)));

        SearchAnswerResponse res = service.answer(1L, 9L, "발표 누가 담당하기로 했었지?", null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
        verify(promptTemplates).render(eq("search-answer"), vars.capture());
        String sources = vars.getValue().get("sources");
        assertThat(sources).startsWith("[1] (Slack · #최종발표").contains("이찬서: 최종 발표 준비\n백민준: 제가 할게요");
        assertThat(sources).doesNotContain("[4]"); // 같은 스레드의 두 메시지는 자료 하나
        assertThat(res.sources()).hasSize(1);
    }

    @Test
    void 질문_문장은_결정_발언으로_세지_않는다() {
        assertThat(SearchAnswerService.answerBonus("발표 누가 담당하기로 했었지?")).isNegative();
        assertThat(SearchAnswerService.answerBonus("이찬서: 발표 누가 함?\n백민준: 제가 할게요")).isPositive();
        assertThat(SearchAnswerService.isDecisionQuestion("발표 누가 담당하기로 했었지?")).isTrue();
        assertThat(SearchAnswerService.isDecisionQuestion("회의록 어디 있어?")).isFalse();
    }

    @Test
    void 긴_자료는_600자로_자른다() {
        ContentRef ref = slack(1, "가".repeat(2000));
        assertThat(SearchAnswerService.excerpt(ref, "가")).hasSize(SearchAnswerService.MAX_SOURCE_CHARS + 1);
    }
}
