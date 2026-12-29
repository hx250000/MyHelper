package com.inshot.hx.myhelper.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@Slf4j
@Component
public class TimeTools {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern(
            "uuuu-MM-dd HH:mm:ss EEEE 'UTC'xxx VV", Locale.CHINA);
    private static final String INVALID_ZONE = "无法识别时区。请使用有效的 IANA 时区 ID，地点不明确时请用户补充。";

    private final Clock clock;

    public TimeTools() {
        this(Clock.systemUTC());
    }

    TimeTools(Clock clock) {
        this.clock = clock;
    }

    @Tool(description = "查询当前北京时间、日期和星期。用户未指定地点或时区时默认使用此工具。")
    public String getNowDate() {
        log.info("调用工具：TimeTools.getNowDate");
        return currentTime(BEIJING);
    }

    @Tool(description = "查询指定地点或时区的当前时间、日期和星期，自动处理夏令时。")
    public String getTimeByZone(
            @ToolParam(description = "将地点转换为 IANA 时区 ID，例如纽约用 America/New_York，东京用 Asia/Tokyo，也可传 UTC")
            String zoneId) {
        if (zoneId == null || zoneId.isBlank()) {
            return INVALID_ZONE;
        }
        try {
            ZoneId zone = ZoneId.of(zoneId.strip());
            log.info("调用工具：TimeTools.getTimeByZone zoneId={}", zone);
            return currentTime(zone);
        } catch (DateTimeException e) {
            return INVALID_ZONE;
        }
    }

    private String currentTime(ZoneId zone) {
        return FORMAT.format(clock.instant().atZone(zone));
    }
}
