package com.geofence.telemetry.controller;

import com.geofence.telemetry.controller.dto.LiveAssetPositionResponse;
import com.geofence.telemetry.controller.dto.LiveAssetsResponse;
import com.geofence.telemetry.service.AlertOutboxSseService;
import com.geofence.telemetry.service.LiveAssetService;
import com.geofence.telemetry.service.LiveAssetService.LiveAssetsPage;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/live")
public class LiveController {

    private final LiveAssetService liveAssetService;
    private final AlertOutboxSseService alertOutboxSseService;

    public LiveController(
            LiveAssetService liveAssetService, AlertOutboxSseService alertOutboxSseService) {
        this.liveAssetService = liveAssetService;
        this.alertOutboxSseService = alertOutboxSseService;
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
                                                item.sourceType(),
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

    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        return alertOutboxSseService.subscribe(lastEventId);
    }
}
