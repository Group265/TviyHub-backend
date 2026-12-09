package team.project.TviyHub.config;

import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

@Component
public class HubSchedule {

    public static final ZoneId KYIV_ZONE = ZoneId.of("Europe/Kyiv");
    public static final LocalTime OPEN_TIME = LocalTime.of(9, 0);
    public static final LocalTime MIDDAY_TIME = LocalTime.of(14, 0);
    public static final LocalTime CLOSE_TIME = LocalTime.of(19, 0);
    public static final List<DayOfWeek> CLOSED_DAYS_OF_WEEK = List.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);

    public LocalTime getOpenTime() {
        return OPEN_TIME;
    }

    public LocalTime getMiddayTime() {
        return MIDDAY_TIME;
    }

    public LocalTime getCloseTime() {
        return CLOSE_TIME;
    }

    public boolean isWeekend(LocalDate date) {
        return date != null && CLOSED_DAYS_OF_WEEK.contains(date.getDayOfWeek());
    }

    public boolean isWithinWorkingHours(LocalTime start, LocalTime end) {
        return start != null
                && end != null
                && !start.isBefore(OPEN_TIME)
                && !end.isAfter(CLOSE_TIME)
                && start.isBefore(end);
    }
}
