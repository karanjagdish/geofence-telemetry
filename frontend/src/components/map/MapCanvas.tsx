import {
  forwardRef,
  useCallback,
  useEffect,
  useImperativeHandle,
  useRef,
} from 'react';
import type {
  KeyboardEvent,
  MutableRefObject,
  PointerEvent,
  WheelEvent,
} from 'react';
import {
  ArrowDown,
  ArrowLeft,
  ArrowRight,
  ArrowUp,
  LocateFixed,
  Minus,
  Plus,
} from 'lucide-react';
import { hitTestMarkers } from '../../map/hitTest';
import {
  DEFAULT_CAMERA,
  clampCamera,
  formatBbox,
  panCameraByPixels,
  toLon360,
  viewportToBbox,
  zoomCameraAtPoint,
} from '../../map/projection';
import { MapCanvasRenderer } from '../../map/renderer';
import type { CameraState, MapFilters, ViewportSize } from '../../map/types';
import type { AssetPosition, TrackPoint, ZoneDefinition } from '../../types/api';
import styles from './MapCanvas.module.css';

export interface MapCanvasHandle {
  focusPoint: (lon: number, lat: number, pxPerDeg?: number) => void;
  resetView: () => void;
}

export interface MapCanvasProps {
  zones: readonly ZoneDefinition[];
  assetsRef: MutableRefObject<Map<string, AssetPosition>>;
  subscribeFeed: (listener: () => void) => () => void;
  bboxRef: MutableRefObject<string>;
  selectedAssetId: string | null;
  selectedTrack?: readonly TrackPoint[];
  filters: MapFilters;
  onSelectAsset?: (assetId: string | null) => void;
}

const PAN_STEP_PX = 80;
const ZOOM_STEP_FACTOR = 1.35;
const DRAG_THRESHOLD_PX = 5;

export const MapCanvas = forwardRef<MapCanvasHandle, MapCanvasProps>(
  function MapCanvas(
    {
      zones,
      assetsRef,
      subscribeFeed,
      bboxRef,
      selectedAssetId,
      selectedTrack = [],
      filters,
      onSelectAsset,
    },
    ref,
  ) {
    const containerRef = useRef<HTMLDivElement | null>(null);
    const canvasRef = useRef<HTMLCanvasElement | null>(null);
    const rendererRef = useRef<MapCanvasRenderer>(new MapCanvasRenderer());
    const cameraRef = useRef<CameraState>({ ...DEFAULT_CAMERA });
    const viewportRef = useRef<ViewportSize>({ width: 1000, height: 600 });
    const dirtyRef = useRef<boolean>(true);
    const rafIdRef = useRef<number | null>(null);

    const latestPropsRef = useRef({
      zones,
      selectedAssetId,
      selectedTrack,
      filters,
    });
    latestPropsRef.current = {
      zones,
      selectedAssetId,
      selectedTrack,
      filters,
    };

    const dragStateRef = useRef<{
      active: boolean;
      pointerId: number;
      startX: number;
      startY: number;
      lastX: number;
      lastY: number;
      moved: boolean;
    } | null>(null);

    const updateBboxRef = useCallback(() => {
      bboxRef.current = formatBbox(
        viewportToBbox(cameraRef.current, viewportRef.current),
      );
    }, [bboxRef]);

    const scheduleRender = useCallback(() => {
      dirtyRef.current = true;
      if (rafIdRef.current !== null) {
        return;
      }
      rafIdRef.current = window.requestAnimationFrame(() => {
        rafIdRef.current = null;
        if (!dirtyRef.current) return;
        dirtyRef.current = false;

        const canvas = canvasRef.current;
        if (!canvas) return;
        const ctx = canvas.getContext('2d');
        if (!ctx) return;

        const dpr = window.devicePixelRatio || 1;
        const { width, height } = viewportRef.current;
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

        const propsSnapshot = latestPropsRef.current;
        rendererRef.current.render(ctx, {
          camera: cameraRef.current,
          viewport: { width, height },
          zones: propsSnapshot.zones,
          assets: assetsRef.current,
          selectedAssetId: propsSnapshot.selectedAssetId,
          selectedTrack: propsSnapshot.selectedTrack,
          filters: propsSnapshot.filters,
        });
      });
    }, [assetsRef]);

    useImperativeHandle(
      ref,
      () => ({
        focusPoint(lon: number, lat: number, pxPerDeg?: number) {
          cameraRef.current = clampCamera({
            centerLon360: toLon360(lon),
            centerLat: lat,
            pxPerDeg: pxPerDeg ?? Math.max(cameraRef.current.pxPerDeg, 60),
          });
          updateBboxRef();
          scheduleRender();
        },
        resetView() {
          cameraRef.current = { ...DEFAULT_CAMERA };
          updateBboxRef();
          scheduleRender();
        },
      }),
      [scheduleRender, updateBboxRef],
    );

    useEffect(() => {
      scheduleRender();
    }, [zones, selectedAssetId, selectedTrack, filters, scheduleRender]);

    useEffect(() => {
      return subscribeFeed(() => {
        scheduleRender();
      });
    }, [subscribeFeed, scheduleRender]);

    useEffect(() => {
      const container = containerRef.current;
      const canvas = canvasRef.current;
      if (!container || !canvas) return;

      const syncSize = () => {
        const rect = container.getBoundingClientRect();
        const width = Math.max(1, Math.floor(rect.width));
        const height = Math.max(1, Math.floor(rect.height));
        const dpr = window.devicePixelRatio || 1;

        viewportRef.current = { width, height };
        canvas.width = Math.floor(width * dpr);
        canvas.height = Math.floor(height * dpr);
        canvas.style.width = `${width}px`;
        canvas.style.height = `${height}px`;
        updateBboxRef();
        scheduleRender();
      };

      syncSize();
      const observer = new ResizeObserver(syncSize);
      observer.observe(container);

      return () => {
        observer.disconnect();
        if (rafIdRef.current !== null) {
          window.cancelAnimationFrame(rafIdRef.current);
          rafIdRef.current = null;
        }
      };
    }, [scheduleRender, updateBboxRef]);

    const applyPan = useCallback(
      (dx: number, dy: number) => {
        cameraRef.current = panCameraByPixels(cameraRef.current, dx, dy);
        updateBboxRef();
        scheduleRender();
      },
      [scheduleRender, updateBboxRef],
    );

    const applyZoom = useCallback(
      (factor: number, anchorX?: number, anchorY?: number) => {
        const vp = viewportRef.current;
        cameraRef.current = zoomCameraAtPoint(
          cameraRef.current,
          vp,
          factor,
          anchorX ?? vp.width / 2,
          anchorY ?? vp.height / 2,
        );
        updateBboxRef();
        scheduleRender();
      },
      [scheduleRender, updateBboxRef],
    );

    const handlePointerDown = (event: PointerEvent<HTMLCanvasElement>) => {
      if (event.button !== 0) return;
      event.currentTarget.setPointerCapture(event.pointerId);
      dragStateRef.current = {
        active: true,
        pointerId: event.pointerId,
        startX: event.clientX,
        startY: event.clientY,
        lastX: event.clientX,
        lastY: event.clientY,
        moved: false,
      };
    };

    const handlePointerMove = (event: PointerEvent<HTMLCanvasElement>) => {
      const drag = dragStateRef.current;
      if (!drag || !drag.active || drag.pointerId !== event.pointerId) return;

      const dx = event.clientX - drag.lastX;
      const dy = event.clientY - drag.lastY;
      if (
        !drag.moved &&
        Math.hypot(event.clientX - drag.startX, event.clientY - drag.startY) >
          DRAG_THRESHOLD_PX
      ) {
        drag.moved = true;
      }
      drag.lastX = event.clientX;
      drag.lastY = event.clientY;

      if (drag.moved) {
        applyPan(dx, dy);
      }
    };

    const handlePointerUp = (event: PointerEvent<HTMLCanvasElement>) => {
      const drag = dragStateRef.current;
      dragStateRef.current = null;
      if (event.currentTarget.hasPointerCapture(event.pointerId)) {
        event.currentTarget.releasePointerCapture(event.pointerId);
      }

      if (!drag || drag.moved) return;

      const rect = event.currentTarget.getBoundingClientRect();
      const pointerX = event.clientX - rect.left;
      const pointerY = event.clientY - rect.top;
      const hitAssetId = hitTestMarkers(
        rendererRef.current.getMarkers(),
        pointerX,
        pointerY,
      );
      onSelectAsset?.(hitAssetId);
    };

    const handleWheel = (event: WheelEvent<HTMLCanvasElement>) => {
      event.preventDefault();
      const rect = event.currentTarget.getBoundingClientRect();
      const anchorX = event.clientX - rect.left;
      const anchorY = event.clientY - rect.top;
      const factor = event.deltaY < 0 ? 1.15 : 1 / 1.15;
      applyZoom(factor, anchorX, anchorY);
    };

    const handleKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
      if (event.target !== event.currentTarget) return;
      switch (event.key) {
        case 'ArrowLeft':
          event.preventDefault();
          applyPan(PAN_STEP_PX, 0);
          break;
        case 'ArrowRight':
          event.preventDefault();
          applyPan(-PAN_STEP_PX, 0);
          break;
        case 'ArrowUp':
          event.preventDefault();
          applyPan(0, PAN_STEP_PX);
          break;
        case 'ArrowDown':
          event.preventDefault();
          applyPan(0, -PAN_STEP_PX);
          break;
        case '+':
        case '=':
          event.preventDefault();
          applyZoom(ZOOM_STEP_FACTOR);
          break;
        case '-':
        case '_':
          event.preventDefault();
          applyZoom(1 / ZOOM_STEP_FACTOR);
          break;
        case '0':
          event.preventDefault();
          cameraRef.current = { ...DEFAULT_CAMERA };
          updateBboxRef();
          scheduleRender();
          break;
        default:
          break;
      }
    };

    return (
      <div
        ref={containerRef}
        className={styles.viewport}
        tabIndex={0}
        role="region"
        aria-label="Pacific tactical map viewport. Use arrow keys to pan, plus and minus to zoom, 0 to reset view."
        onKeyDown={handleKeyDown}
      >
        <canvas
          ref={canvasRef}
          className={styles.canvas}
          onPointerDown={handlePointerDown}
          onPointerMove={handlePointerMove}
          onPointerUp={handlePointerUp}
          onPointerCancel={handlePointerUp}
          onWheel={handleWheel}
        />

        <div className={styles.controls} role="toolbar" aria-label="Map navigation controls">
          <div className={styles.panPad}>
            <button
              type="button"
              className={`${styles.controlBtn} ${styles.panUp}`}
              aria-label="Pan map north"
              onClick={() => applyPan(0, PAN_STEP_PX)}
            >
              <ArrowUp size={16} aria-hidden="true" />
            </button>
            <button
              type="button"
              className={`${styles.controlBtn} ${styles.panLeft}`}
              aria-label="Pan map west"
              onClick={() => applyPan(PAN_STEP_PX, 0)}
            >
              <ArrowLeft size={16} aria-hidden="true" />
            </button>
            <button
              type="button"
              className={`${styles.controlBtn} ${styles.panReset}`}
              aria-label="Reset map view to Pacific sector"
              onClick={() => {
                cameraRef.current = { ...DEFAULT_CAMERA };
                updateBboxRef();
                scheduleRender();
              }}
            >
              <LocateFixed size={16} aria-hidden="true" />
            </button>
            <button
              type="button"
              className={`${styles.controlBtn} ${styles.panRight}`}
              aria-label="Pan map east"
              onClick={() => applyPan(-PAN_STEP_PX, 0)}
            >
              <ArrowRight size={16} aria-hidden="true" />
            </button>
            <button
              type="button"
              className={`${styles.controlBtn} ${styles.panDown}`}
              aria-label="Pan map south"
              onClick={() => applyPan(0, -PAN_STEP_PX)}
            >
              <ArrowDown size={16} aria-hidden="true" />
            </button>
          </div>

          <div className={styles.zoomGroup}>
            <button
              type="button"
              className={styles.controlBtn}
              aria-label="Zoom in"
              onClick={() => applyZoom(ZOOM_STEP_FACTOR)}
            >
              <Plus size={16} aria-hidden="true" />
            </button>
            <button
              type="button"
              className={styles.controlBtn}
              aria-label="Zoom out"
              onClick={() => applyZoom(1 / ZOOM_STEP_FACTOR)}
            >
              <Minus size={16} aria-hidden="true" />
            </button>
          </div>
        </div>

        <div className={styles.legend} aria-label="Map legend">
          <span className={styles.legendItem}>
            <span className={`${styles.swatch} ${styles.swatchNormal}`} aria-hidden="true" />
            Normal
          </span>
          <span className={styles.legendItem}>
            <span className={`${styles.swatch} ${styles.swatchBreach}`} aria-hidden="true" />
            Zone Breach
          </span>
          <span className={styles.legendItem}>
            <span className={`${styles.swatch} ${styles.swatchRestricted}`} aria-hidden="true" />
            Restricted
          </span>
          <span className={styles.legendItem}>
            <span className={`${styles.swatch} ${styles.swatchAdvisory}`} aria-hidden="true" />
            Advisory
          </span>
        </div>
      </div>
    );
  },
);
