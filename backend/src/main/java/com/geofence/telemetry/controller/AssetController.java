package com.geofence.telemetry.controller;

import com.geofence.telemetry.controller.dto.AssetPositionResponse;
import com.geofence.telemetry.controller.dto.AssetTrackPointResponse;
import com.geofence.telemetry.controller.dto.AssetTrackResponse;
import com.geofence.telemetry.controller.dto.AssetsPageResponse;
import com.geofence.telemetry.service.AssetService;
import com.geofence.telemetry.service.AssetService.AssetPositionView;
import com.geofence.telemetry.service.AssetService.AssetTrackPageView;
import com.geofence.telemetry.service.AssetService.AssetsPageView;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/assets")
public class AssetController {

    private final AssetService assetService;

    public AssetController(AssetService assetService) {
        this.assetService = assetService;
    }

    @GetMapping
    public ResponseEntity<AssetsPageResponse> listAssets(
            @RequestParam(name = "bbox") String bbox,
            @RequestParam(name = "limit", defaultValue = "1000") int limit) {
        AssetsPageView page = assetService.listAssets(bbox, limit);
        List<AssetPositionResponse> items =
                page.items().stream().map(AssetController::toResponse).toList();
        return ResponseEntity.ok(new AssetsPageResponse(items, page.truncated()));
    }

    @GetMapping("/{assetId}")
    public ResponseEntity<AssetPositionResponse> getAsset(@PathVariable String assetId) {
        AssetPositionView asset = assetService.getAsset(assetId);
        return ResponseEntity.ok(toResponse(asset));
    }

    @GetMapping("/{assetId}/track")
    public ResponseEntity<AssetTrackResponse> getAssetTrack(
            @PathVariable String assetId,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "sourceType", required = false) String sourceType,
            @RequestParam(name = "limit", defaultValue = "500") int limit) {
        AssetTrackPageView track = assetService.getAssetTrack(assetId, from, to, sourceType, limit);
        List<AssetTrackPointResponse> items =
                track.items().stream()
                        .map(
                                p ->
                                        new AssetTrackPointResponse(
                                                p.reportId(),
                                                p.observedAt(),
                                                p.lat(),
                                                p.lon(),
                                                p.source(),
                                                p.sourceType()))
                        .toList();
        return ResponseEntity.ok(new AssetTrackResponse(items, track.truncated()));
    }

    private static AssetPositionResponse toResponse(AssetPositionView view) {
        return new AssetPositionResponse(
                view.assetId(),
                view.kind(),
                view.reportId(),
                view.observedAt(),
                view.lat(),
                view.lon(),
                view.speedKn(),
                view.headingDeg(),
                view.source(),
                view.sourceType(),
                view.zoneIds(),
                view.updatedAt());
    }
}
