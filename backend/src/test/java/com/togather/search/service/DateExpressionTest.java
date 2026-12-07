package com.togather.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class DateExpressionTest {

    /** 2026-12-02 (수) */
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    private static DateExpression.Range parse(String q) {
        return DateExpression.parse(q, TODAY).orElseThrow();
    }

    @Test
    void 달의_초_중순_말() {
        assertThat(parse("12월 초에 무슨 일정 있었지 않나?"))
                .isEqualTo(new DateExpression.Range("12월 초", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10)));
        assertThat(parse("12월 중순 회의").from()).isEqualTo(LocalDate.of(2026, 12, 11));
        assertThat(parse("12월 말 일정").to()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(parse("12월 초에 무슨 일정").describe()).isEqualTo("12월 초 (12/1~12/10)");
    }

    @Test
    void 달_전체와_내년_달() {
        assertThat(parse("11월 일정")).isEqualTo(
                new DateExpression.Range("11월", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)));
        assertThat(parse("1월 계획").from()).isEqualTo(LocalDate.of(2027, 1, 1)); // 12월에 말하는 1월은 내년
    }

    @Test
    void 특정_날짜() {
        assertThat(parse("12월 8일에 뭐 있어?").from()).isEqualTo(LocalDate.of(2026, 12, 8));
        assertThat(parse("12/9 회의").to()).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(parse("12월 8일에 뭐 있어?").describe()).isEqualTo("12월 8일 (12/8)");
    }

    @Test
    void 상대_날짜() {
        assertThat(parse("다음 주 일정")).isEqualTo(
                new DateExpression.Range("다음 주", LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13)));
        assertThat(parse("지난주에 뭐 했지").from()).isEqualTo(LocalDate.of(2026, 11, 23));
        assertThat(parse("이번 달 일정").to()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(parse("내일 회의").from()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(parse("그저께 회의").from()).isEqualTo(LocalDate.of(2026, 11, 30));
    }

    @Test
    void 날짜가_없으면_빈_값() {
        assertThat(DateExpression.parse("발표 누가 담당하기로 했었지?", TODAY)).isEmpty();
        assertThat(DateExpression.parse("3개월 계획", TODAY)).isEmpty();
        assertThat(DateExpression.parse("12월 32일", TODAY)).isEmpty();
    }
}
