package com.geofence.telemetry.controller;

import com.geofence.telemetry.controller.dto.LiveAssetPositionResponse;
import com.geofence.telemetry.controller.dto.LiveAssetsResponse;
import com.geofence.telemetry.service.LiveAssetService;
import com.geofence.telemetry.service.LiveAssetService.LiveAssetsPage;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/live")
public class LiveController {

    private final LiveAssetService liveAssetService;

    public LiveController(LiveAssetService liveAssetService) {
        this.liveAssetService = liveAssetService;
    }

    @GetMapping("/assets")
    public ResponseEntity<LiveAssetsResponse> listLiveAssets(
            @RequestParam String bbox,
            @RequestParam(required = false) String since,
            @RequestParam(defaultValue = "3000") int limit) {
        LiveAssetsPage page = liveAssetService.queryViewport(bbox, since, limit);
        List<LiveAssetPositionResponse> items =
                page.items().stream()
                        .map(
                                item ->
                                        new LiveAssetPositionResponse(
                                                item.assetId(),
                                                item.kind(),
                                                item.reportId(),
                                                item.observedAt(),
                                                item.lat(),
                                                item.lon(),
                                                item.speedKn(),
                                                item.headingDeg(),
                                                item.source(),
                                                item.zoneIds(),
                                                item.updatedAt()))
                        .toList();
        return ResponseEntity.ok(
                new LiveAssetsResponse(
                        page.serverTime(),
                        page.cursor(),
                        page.snapshot(),
                        items,
                        page.truncated()));
    }
}
