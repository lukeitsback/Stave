<script lang="ts">
  import { playbackSetFftSubscription } from '../lib/api';

  interface Props {
    isPlaying: boolean;
    active?: boolean;
    nativeBars?: readonly number[] | null;
  }

  let {
    isPlaying,
    active = true,
    nativeBars = null,
  }: Props = $props();

  let canvasEl: HTMLCanvasElement | undefined = $state();
  let documentHidden = $state(typeof document !== 'undefined' ? document.hidden : false);
  const BAR_COUNT = 24;
  const MIN_FRAME_INTERVAL_MS = 33;
  const DECAY_DURATION_MS = 150;
  let lastBars = new Float32Array(BAR_COUNT);

  $effect(() => {
    if (typeof document === 'undefined') return;
    const onVisibility = () => {
      documentHidden = document.hidden;
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
    };
  });

  function applyCanvasSize(
    canvas: HTMLCanvasElement,
    width: number,
    height: number,
  ): { width: number; height: number } {
    const safeW = Math.max(1, Math.round(width));
    const safeH = Math.max(1, Math.round(height));
    const dpr = Math.max(1, window.devicePixelRatio || 1);
    const targetW = Math.round(safeW * dpr);
    const targetH = Math.round(safeH * dpr);
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }
    const ctx = canvas.getContext('2d');
    if (ctx) {
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }
    return { width: safeW, height: safeH };
  }

  $effect(() => {
    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    const wantSub = isPlaying && active && !reducedMotion && !documentHidden;
    void playbackSetFftSubscription(wantSub).catch(() => {});
    return () => {
      if (wantSub) {
        void playbackSetFftSubscription(false).catch(() => {});
      }
    };
  });

  $effect(() => {
    const canvas = canvasEl;
    if (!canvas) return;

    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const initialRect = canvas.getBoundingClientRect();
    let cachedW = Math.max(1, Math.round(initialRect.width));
    let cachedH = Math.max(1, Math.round(initialRect.height));
    let cachedColor = getComputedStyle(canvas).color;
    applyCanvasSize(canvas, cachedW, cachedH);

    const refreshColor = () => {
      cachedColor = getComputedStyle(canvas).color;
    };

    const resizeObserver =
      typeof ResizeObserver !== 'undefined'
        ? new ResizeObserver((entries) => {
            const entry = entries[0];
            if (!entry) return;
            cachedW = Math.max(1, Math.round(entry.contentRect.width));
            cachedH = Math.max(1, Math.round(entry.contentRect.height));
            applyCanvasSize(canvas, cachedW, cachedH);
          })
        : undefined;
    resizeObserver?.observe(canvas);

    const meta = document.querySelector('meta[name="color-scheme"]');
    const metaObserver =
      typeof MutationObserver !== 'undefined' && meta
        ? new MutationObserver(refreshColor)
        : undefined;
    if (meta && metaObserver) {
      metaObserver.observe(meta, { attributes: true, attributeFilter: ['content'] });
    }
    const darkMq = window.matchMedia?.('(prefers-color-scheme: dark)');
    darkMq?.addEventListener?.('change', refreshColor);

    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

    const drawNormalized = (values: Float32Array) => {
      ctx.clearRect(0, 0, cachedW, cachedH);
      ctx.fillStyle = cachedColor;
      const gap = 2;
      const barWidth = Math.max(2, (cachedW - gap * (BAR_COUNT - 1)) / BAR_COUNT);
      let anyDrawn = false;

      for (let i = 0; i < BAR_COUNT; i++) {
        const normalized = Math.max(0, Math.min(1, values[i] ?? 0));
        if (normalized <= 0.005) continue;
        anyDrawn = true;
        const barHeight = Math.max(2, Math.round(normalized * (cachedH - 2)));
        const x = i * (barWidth + gap);
        const y = cachedH - barHeight;
        const radius = Math.min(2, barWidth / 2, barHeight / 2);

        ctx.globalAlpha = 0.35 + normalized * 0.65;
        ctx.beginPath();
        ctx.roundRect(x, y, barWidth, barHeight, radius);
        ctx.fill();
      }
      ctx.globalAlpha = 1;
      return anyDrawn;
    };

    const drawBars = (values: readonly number[]) => {
      for (let i = 0; i < BAR_COUNT; i++) {
        lastBars[i] = values.length > 0 ? Math.max(0, Math.min(1, (values[i] ?? 0) / 255)) : 0;
      }
      if (values.length === 0) {
        ctx.clearRect(0, 0, cachedW, cachedH);
        return;
      }
      drawNormalized(lastBars);
    };

    if (!active || reducedMotion || documentHidden) {
      lastBars.fill(0);
      ctx.clearRect(0, 0, cachedW, cachedH);
      return () => {
        resizeObserver?.disconnect();
        metaObserver?.disconnect();
        darkMq?.removeEventListener?.('change', refreshColor);
      };
    }

    if (!isPlaying) {
      let hasEnergy = false;
      for (let i = 0; i < BAR_COUNT; i++) {
        if (lastBars[i] > 0.01) {
          hasEnergy = true;
          break;
        }
      }
      if (!hasEnergy) {
        lastBars.fill(0);
        ctx.clearRect(0, 0, cachedW, cachedH);
        return () => {
          resizeObserver?.disconnect();
          metaObserver?.disconnect();
          darkMq?.removeEventListener?.('change', refreshColor);
        };
      }

      const startSnapshot = Float32Array.from(lastBars);
      const decayStart = performance.now();
      let rafId = 0;
      let running = true;
      let lastDrawMs = 0;

      const decayStep = (now: number) => {
        if (!running) return;
        const elapsed = now - decayStart;
        const progress = Math.min(1, elapsed / DECAY_DURATION_MS);
        if (progress >= 1) {
          lastBars.fill(0);
          ctx.clearRect(0, 0, cachedW, cachedH);
          running = false;
          return;
        }
        if (lastDrawMs === 0 || now - lastDrawMs >= MIN_FRAME_INTERVAL_MS) {
          lastDrawMs = now;
          const factor = 1 - progress;
          const eased = factor * factor;
          for (let i = 0; i < BAR_COUNT; i++) {
            lastBars[i] = startSnapshot[i] * eased;
          }
          drawNormalized(lastBars);
        }
        rafId = requestAnimationFrame(decayStep);
      };

      rafId = requestAnimationFrame(decayStep);

      return () => {
        running = false;
        cancelAnimationFrame(rafId);
        resizeObserver?.disconnect();
        metaObserver?.disconnect();
        darkMq?.removeEventListener?.('change', refreshColor);
      };
    }

    let rafId = 0;
    let running = true;
    let lastDrawMs = 0;

    const draw = (now: number) => {
      if (!running) return;
      if (lastDrawMs !== 0 && now - lastDrawMs < MIN_FRAME_INTERVAL_MS) {
        rafId = requestAnimationFrame(draw);
        return;
      }
      lastDrawMs = now;

      drawBars(nativeBars ?? []);

      rafId = requestAnimationFrame(draw);
    };

    rafId = requestAnimationFrame(draw);

    return () => {
      running = false;
      cancelAnimationFrame(rafId);
      resizeObserver?.disconnect();
      metaObserver?.disconnect();
      darkMq?.removeEventListener?.('change', refreshColor);
    };
  });
</script>

<canvas
  bind:this={canvasEl}
  class="visualizer"
  aria-hidden="true"
></canvas>

<style>
  .visualizer {
    display: block;
    inline-size: 96px;
    block-size: 28px;
    color: var(--stave-accent);
    flex-shrink: 0;
  }
</style>
