package com.inshot.hx.myhelper.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class TimeToolsTest {

    private final TimeTools tools = at("2026-12-31T16:30:00Z");

    @Test
    void defaultsToBeijingAndReportsTheLocalCalendarDate() {
        assertThat(tools.getNowDate()).isEqualTo("2027-01-01 00:30:00 星期五 UTC+08:00 Asia/Shanghai");
        assertThat(tools.getTimeByZone("UTC")).isEqualTo("2026-12-31 16:30:00 星期四 UTC+00:00 UTC");
    }

    @Test
    void followsNewYorkDaylightSavingRules() {
        assertThat(tools.getTimeByZone("America/New_York"))
                .isEqualTo("2026-12-31 11:30:00 星期四 UTC-05:00 America/New_York");
        assertThat(at("2026-07-01T16:30:00Z").getTimeByZone("America/New_York"))
                .isEqualTo("2026-07-01 12:30:00 星期三 UTC-04:00 America/New_York");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "Invalid/Zone", "纽约"})
    void reportsUnknownZonesWithoutFallingBackToBeijing(String zoneId) {
        assertThat(tools.getTimeByZone(zoneId)).contains("无法识别时区");
    }

    private static TimeTools at(String instant) {
        return new TimeTools(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }
}
