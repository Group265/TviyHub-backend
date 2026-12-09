package team.project.TviyHub.config;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;

@RestController
@RequestMapping("/api/schedule")
@RequiredArgsConstructor
public class ScheduleController {

    private final HubSchedule hubSchedule;

    @GetMapping
    public ScheduleResponse getSchedule() {
        return new ScheduleResponse(
                hubSchedule.getOpenTime(),
                hubSchedule.getMiddayTime(),
                hubSchedule.getCloseTime(),
                HubSchedule.CLOSED_DAYS_OF_WEEK
        );
    }

    public record ScheduleResponse(
            LocalTime openTime,
            LocalTime middayTime,
            LocalTime closeTime,
            List<DayOfWeek> closedDaysOfWeek
    ) {}
}
