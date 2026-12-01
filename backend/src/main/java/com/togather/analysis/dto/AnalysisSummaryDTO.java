package com.togather.analysis.dto;

import com.togather.common.enums.AnalysisStatus;
import java.time.LocalDateTime;

/** 검토 대기 목록 한 줄 (스레드별 최신 분석) */
/**
 * @param previous 같은 스레드의 이전 분석 (최신순). 다시 분석해도 이전 결과로 돌아가 이어서 작업할 수 있게 한다.
 */
public record AnalysisSummaryDTO(Long analysisId, Long contentRefId, String threadTitle, String threadPreview,
                                 AnalysisStatus status, boolean auto, long itemCount, LocalDateTime createdAt,
                                 java.util.List<PreviousAnalysis> previous) {

    public AnalysisSummaryDTO(Long analysisId, Long contentRefId, String threadTitle, String threadPreview,
                              AnalysisStatus status, boolean auto, long itemCount, LocalDateTime createdAt) {
        this(analysisId, contentRefId, threadTitle, threadPreview, status, auto, itemCount, createdAt,
                java.util.List.of());
    }

    public record PreviousAnalysis(Long analysisId, AnalysisStatus status, long itemCount, LocalDateTime createdAt) {
    }
}
