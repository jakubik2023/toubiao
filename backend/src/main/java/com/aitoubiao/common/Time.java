package com.aitoubiao.common;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class Time {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    public static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    public static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private Time() {}
    public static LocalDateTime now() { return LocalDateTime.now(ZONE).withNano(0); }
    public static String nowStr() { return now().format(FULL); }
    public static String today() { return now().format(DAY); }
    public static String daysAgo(int days) { return now().minusDays(days).format(DAY); }
    public static String dateTimeDaysAgo(int days) { return now().minusDays(days).format(FULL); }
    public static String plusDays(int days) { return now().plusDays(days).format(DAY); }
}
