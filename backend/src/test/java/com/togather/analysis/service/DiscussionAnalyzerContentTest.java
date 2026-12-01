package com.togather.analysis.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 분석 항목은 개조식이라 끝의 마침표를 뗀다. */
class DiscussionAnalyzerContentTest {

    @Test
    void 끝의_마침표를_뗀다() {
        assertThat(DiscussionAnalyzer.stripTrailingPeriod("발표자 백민준 선정 결정.")).isEqualTo("발표자 백민준 선정 결정");
        assertThat(DiscussionAnalyzer.stripTrailingPeriod(" 질의응답 담당자 미정. . ")).isEqualTo("질의응답 담당자 미정");
        assertThat(DiscussionAnalyzer.stripTrailingPeriod("버전 1.2 배포")).isEqualTo("버전 1.2 배포");
        assertThat(DiscussionAnalyzer.stripTrailingPeriod("...")).isEqualTo("...");
    }
}
