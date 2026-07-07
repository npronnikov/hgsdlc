package ru.hgd.sdlc.adapters.rest.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.settings.CatalogService;

import java.time.Instant;
import java.util.List;

class SettingsRestMapperTest {

    @Test
    void repairResponseIncludesScannedSubagents() {
        SettingsRestMapper mapper = new SettingsRestMapper();
        Instant startedAt = Instant.parse("2026-07-08T00:00:00Z");
        Instant finishedAt = Instant.parse("2026-07-08T00:00:01Z");
        CatalogService.RepairResult result = new CatalogService.RepairResult(
                "completed",
                "ok",
                startedAt,
                finishedAt,
                "pull_remote",
                "admin",
                1,
                2,
                3,
                4,
                5,
                6,
                7,
                List.of()
        );

        SettingsController.RepairResponse response = mapper.toRepairResponse(result);

        Assertions.assertEquals(3, response.scannedSubagents());
    }
}
