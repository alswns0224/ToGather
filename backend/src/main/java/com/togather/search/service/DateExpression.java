package com.togather.search.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 검색어에 든 날짜 표현을 기간으로 바꾼다. ("12월 초에 무슨 일정 있었지?" → 12/1 ~ 12/10)
 * 임베딩 검색은 "12월 초"를 날짜 범위로 이해하지 못하므로, 날짜를 묻는 질문은 이 기간의 일정을 따로 보여 준다.
 * Gemini를 부르지 않고 규칙으로만 읽는다. 읽지 못하면 빈 값.
 *
 * <p>지원: 오늘·내일·모레·어제·그저께, 이번 주·다음 주·지난주, 이번 달·다음 달·지난달,
 * N월, N월 초·중순·말, N월 D일, M/D.
 * 연도가 없으면 올해로 보되, 오늘보다 6달 넘게 앞선 달은 내년으로 본다. (12월에 "1월"은 내년 1월)
 */
public final class DateExpression {

    private static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("M/d");

    /** 찾은 기간 (from·to 모두 포함하는 날짜) */
    public record Range(String label, LocalDate from, LocalDate to) {
        /** "12월 초 (12/1~12/10)" */
        public String describe() {
            String span = from.equals(to) ? MD.format(from) : MD.format(from) + "~" + MD.format(to);
            return label.equals(span) ? span : label + " (" + span + ")";
        }
    }

    private static final Pattern MONTH_DAY = Pattern.compile("(1[0-2]|0?[1-9])\\s*월\\s*([0-9]{1,2})\\s*일");
    private static final Pattern SLASH_DAY = Pattern.compile("(?<![0-9/])(1[0-2]|0?[1-9])/(3[01]|[12][0-9]|0?[1-9])(?![0-9/])");
    private static final Pattern MONTH_PART = Pattern.compile("(1[0-2]|0?[1-9])\\s*월\\s*(초순|초|중순|중|하순|말)?");
    private static final Pattern RELATIVE_WEEK = Pattern.compile("(이번|다음|담|지난|저번)\\s*주");
    private static final Pattern RELATIVE_MONTH = Pattern.compile("(이번|다음|담|지난|저번)\\s*달");

    private DateExpression() {
    }

    public static Optional<Range> parse(String query, LocalDate today) {
        if (query == null || query.isBlank()) {
            return Optional.empty();
        }
        String q = query.strip();

        Matcher m = MONTH_DAY.matcher(q);
        if (m.find()) {
            return day(today, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group());
        }
        m = SLASH_DAY.matcher(q);
        if (m.find()) {
            return day(today, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group());
        }
        m = MONTH_PART.matcher(q);
        if (m.find()) {
            YearMonth month = resolveMonth(today, Integer.parseInt(m.group(1)));
            String part = m.group(2);
            String label = month.getMonthValue() + "월" + (part == null ? "" : " " + part);
            if (part == null) {
                return Optional.of(new Range(label, month.atDay(1), month.atEndOfMonth()));
            }
            return Optional.of(switch (part) {
                case "초", "초순" -> new Range(label, month.atDay(1), month.atDay(10));
                case "중", "중순" -> new Range(label, month.atDay(11), month.atDay(20));
                default -> new Range(label, month.atDay(21), month.atEndOfMonth());
            });
        }
        m = RELATIVE_WEEK.matcher(q);
        if (m.find()) {
            int shift = shift(m.group(1));
            LocalDate monday = today.with(DayOfWeek.MONDAY).plusWeeks(shift);
            return Optional.of(new Range(m.group(1).replace("담", "다음").replace("저번", "지난") + " 주",
                    monday, monday.plusDays(6)));
        }
        m = RELATIVE_MONTH.matcher(q);
        if (m.find()) {
            YearMonth month = YearMonth.from(today).plusMonths(shift(m.group(1)));
            return Optional.of(new Range(m.group(1).replace("담", "다음").replace("저번", "지난") + " 달",
                    month.atDay(1), month.atEndOfMonth()));
        }
        // 긴 낱말부터 본다. ("그저께"를 "어제"보다 먼저)
        if (q.contains("그저께") || q.contains("그제")) {
            return Optional.of(new Range("그저께", today.minusDays(2), today.minusDays(2)));
        }
        if (q.contains("모레")) {
            return Optional.of(new Range("모레", today.plusDays(2), today.plusDays(2)));
        }
        if (q.contains("내일")) {
            return Optional.of(new Range("내일", today.plusDays(1), today.plusDays(1)));
        }
        if (q.contains("어제")) {
            return Optional.of(new Range("어제", today.minusDays(1), today.minusDays(1)));
        }
        if (q.contains("오늘")) {
            return Optional.of(new Range("오늘", today, today));
        }
        return Optional.empty();
    }

    private static Optional<Range> day(LocalDate today, int month, int day, String label) {
        YearMonth ym = resolveMonth(today, month);
        if (day < 1 || day > ym.lengthOfMonth()) {
            return Optional.empty();
        }
        LocalDate date = ym.atDay(day);
        return Optional.of(new Range(label.replaceAll("\\s+", " "), date, date));
    }

    /** 연도가 없는 달: 오늘보다 6달 넘게 앞서면 내년 */
    static YearMonth resolveMonth(LocalDate today, int month) {
        YearMonth ym = YearMonth.of(today.getYear(), month);
        return ym.isBefore(YearMonth.from(today).minusMonths(6)) ? ym.plusYears(1) : ym;
    }

    private static int shift(String word) {
        return switch (word) {
            case "다음", "담" -> 1;
            case "지난", "저번" -> -1;
            default -> 0;
        };
    }
}
