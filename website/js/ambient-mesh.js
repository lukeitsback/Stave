/**
 * Sonora Ambient Mesh Canvas
 * Estrae i colori vibranti dalla copertina e anima una mesh fluida a 60 FPS.
 * Architettura a basso carico computazionale (320x180 canvas + blur hardware CSS).
 */
class AmbientMeshCanvas {
  constructor(canvasId = 'ambient-mesh-canvas') {
    if (typeof document === 'undefined') return;

    this.canvas = document.getElementById(canvasId);
    if (!this.canvas) return;

    this.ctx = this.canvas.getContext('2d', { alpha: false });

    // Dimensioni ridotte per garantire massima efficienza computazionale
    this.width = 320;
    this.height = 180;
    this.canvas.width = this.width;
    this.canvas.height = this.height;

    // Palette base di Sonora (ossidiana e verde smeraldo)
    this.currentColors = [
      { r: 18, g: 38, b: 28 },   // Verde profondo
      { r: 24, g: 18, b: 38 },   // Viola scuro d'atmosfera
      { r: 29, g: 185, b: 84 },  // Verde Sonora neon
      { r: 6,  g: 6,  b: 8 }     // Sfondo scuro per contrasto testi WCAG
    ];

    this.targetColors = JSON.parse(JSON.stringify(this.currentColors));

    // Nodi orbe con parametri di traiettoria armonica indipendente
    this.orbs = [
      { x: 0.25, y: 0.30, r: 0.65, speedX: 0.0006, speedY: 0.0008, phase: 0.0 },
      { x: 0.75, y: 0.35, r: 0.70, speedX: 0.0007, speedY: 0.0005, phase: 1.8 },
      { x: 0.50, y: 0.75, r: 0.80, speedX: 0.0005, speedY: 0.0009, phase: 3.4 },
      { x: 0.80, y: 0.80, r: 0.60, speedX: 0.0008, speedY: 0.0006, phase: 4.9 }
    ];

    this.isRunning = false;
    this.reducedMotion = typeof window !== 'undefined' && window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    // Monitora le preferenze di sistema contro la chinetosi
    if (typeof window !== 'undefined' && window.matchMedia) {
      const motionMedia = window.matchMedia('(prefers-reduced-motion: reduce)');
      if (typeof motionMedia.addEventListener === 'function') {
        motionMedia.addEventListener('change', (e) => {
          this.reducedMotion = e.matches;
          if (this.reducedMotion) this.drawFrame(0);
        });
      } else if (typeof motionMedia.addListener === 'function') {
        motionMedia.addListener((e) => {
          this.reducedMotion = e.matches;
          if (this.reducedMotion) this.drawFrame(0);
        });
      }
    }

    this.start();
  }

  /**
   * Campiona la copertina e seleziona i 3 colori più distintivi e saturi
   */
  async extractColorsFromImage(imgUrl) {
    return new Promise((resolve) => {
      if (!imgUrl) return resolve(null);

      const img = new Image();
      img.crossOrigin = 'anonymous';

      img.onload = () => {
        try {
          const offCanvas = document.createElement('canvas');
          const offCtx = offCanvas.getContext('2d', { willReadFrequently: true });
          offCanvas.width = 48;
          offCanvas.height = 48;
          offCtx.drawImage(img, 0, 0, 48, 48);

          const data = offCtx.getImageData(0, 0, 48, 48).data;
          const samples = [];

          for (let i = 0; i < data.length; i += 16) {
            const r = data[i];
            const g = data[i + 1];
            const b = data[i + 2];

            const max = Math.max(r, g, b);
            const min = Math.min(r, g, b);
            const luma = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
            const sat = max === 0 ? 0 : (max - min) / max;

            // Filtra tonalità sature scartando neri opachi e bianchi bruciati
            if (luma > 0.18 && luma < 0.85 && sat > 0.22) {
              samples.push({ r, g, b, score: sat * 1.5 + (1 - Math.abs(luma - 0.5)) });
            }
          }

          if (samples.length < 2) return resolve(null);

          samples.sort((a, b) => b.score - a.score);

          // Raccoglie campioni cromaticamente distanziati
          const selected = [samples[0]];
          for (let i = 1; i < samples.length && selected.length < 3; i++) {
            const candidate = samples[i];
            const isDiverse = selected.every(s =>
              Math.hypot(s.r - candidate.r, s.g - candidate.g, s.b - candidate.b) > 40
            );
            if (isDiverse) selected.push(candidate);
          }

          resolve(selected);
        } catch {
          resolve(null);
        }
      };

      img.onerror = () => resolve(null);
      img.src = imgUrl;
    });
  }

  /**
   * Transizione cromatica progressiva in base ai metadati della traccia
   */
  async updateFromTrack(track) {
    if (!track) return;
    const coverUrl = track.cover_url || track.coverUrl || track.album_cover || track.cover;
    if (!coverUrl) return;

    const extracted = await this.extractColorsFromImage(coverUrl);
    if (!extracted || extracted.length < 2) return;

    // Assegna le tinte d'accento modulando la luminosità
    this.targetColors[0] = {
      r: Math.round(extracted[0].r * 0.75),
      g: Math.round(extracted[0].g * 0.75),
      b: Math.round(extracted[0].b * 0.75)
    };
    this.targetColors[1] = extracted[1] || { r: 35, g: 25, b: 45 };
    this.targetColors[2] = extracted[2] || extracted[0];
    this.targetColors[3] = { r: 6, g: 6, b: 8 }; // Base scura fissa

    if (this.reducedMotion) {
      this.currentColors = JSON.parse(JSON.stringify(this.targetColors));
      this.drawFrame(0);
    }
  }

  start() {
    this.isRunning = true;
    const loop = (currentTime) => {
      if (!this.isRunning) return;

      if (!this.reducedMotion) {
        this.interpolateColors(0.04);
        this.drawFrame(currentTime);
      }

      if (typeof requestAnimationFrame === 'function') {
        this.rafId = requestAnimationFrame(loop);
      }
    };

    if (typeof requestAnimationFrame === 'function') {
      this.rafId = requestAnimationFrame(loop);
    } else {
      this.drawFrame(0);
    }
  }

  stop() {
    this.isRunning = false;
    if (this.rafId && typeof cancelAnimationFrame === 'function') {
      cancelAnimationFrame(this.rafId);
      this.rafId = null;
    }
  }

  interpolateColors(factor) {
    for (let i = 0; i < 4; i++) {
      this.currentColors[i].r += (this.targetColors[i].r - this.currentColors[i].r) * factor;
      this.currentColors[i].g += (this.targetColors[i].g - this.currentColors[i].g) * factor;
      this.currentColors[i].b += (this.targetColors[i].b - this.currentColors[i].b) * factor;
    }
  }

  drawFrame(time) {
    const ctx = this.ctx;
    if (!ctx) return;
    const w = this.width;
    const h = this.height;

    // Sfondo base
    const base = this.currentColors[3];
    ctx.fillStyle = `rgb(${base.r | 0}, ${base.g | 0}, ${base.b | 0})`;
    ctx.fillRect(0, 0, w, h);

    // Modalità 'screen' per sovrapposizioni luminose organiche
    ctx.globalCompositeOperation = 'screen';

    for (let i = 0; i < 3; i++) {
      const orb = this.orbs[i];
      const col = this.currentColors[i];

      const ox = (orb.x + Math.sin(time * orb.speedX + orb.phase) * 0.16) * w;
      const oy = (orb.y + Math.cos(time * orb.speedY + orb.phase) * 0.16) * h;
      const radius = orb.r * Math.min(w, h);

      const grad = ctx.createRadialGradient(ox, oy, 0, ox, oy, radius);
      grad.addColorStop(0, `rgba(${col.r | 0}, ${col.g | 0}, ${col.b | 0}, 0.85)`);
      grad.addColorStop(0.5, `rgba(${col.r | 0}, ${col.g | 0}, ${col.b | 0}, 0.30)`);
      grad.addColorStop(1, 'rgba(0, 0, 0, 0)');

      ctx.fillStyle = grad;
      ctx.beginPath();
      ctx.arc(ox, oy, radius, 0, Math.PI * 2);
      ctx.fill();
    }

    ctx.globalCompositeOperation = 'source-over';
  }
}

if (typeof window !== 'undefined') {
  window.AmbientMesh = AmbientMeshCanvas;
}
if (typeof module !== 'undefined' && module.exports) {
  module.exports = { AmbientMeshCanvas };
}
