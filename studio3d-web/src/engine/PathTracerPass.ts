import * as THREE from 'three';
import { WebGLPathTracer } from 'three-gpu-pathtracer';

export interface PathTraceOptions {
  samples?: number;
  bounces?: number;
  renderScale?: number;
  transmissiveBounces?: number;
  maxTimeMs?: number;
}

/**
 * Progressive GPU BVH Path Tracer powered directly by gkjohnson/three-gpu-pathtracer + three-mesh-bvh.
 */
export class PathTracerPass {
  private tracer: WebGLPathTracer | null = null;

  constructor(private renderer: THREE.WebGLRenderer) {}

  async renderProgressive(
    scene: THREE.Scene,
    camera: THREE.PerspectiveCamera,
    opts: PathTraceOptions = {}
  ): Promise<{ samplesRendered: number; elapsedMs: number; fallbackUsed: boolean; error?: string }> {
    const t0 = performance.now();
    const targetSamples = Math.max(2, Math.min(128, opts.samples ?? 16));
    const maxTimeMs = Math.max(1500, Math.min(20000, opts.maxTimeMs ?? 9000));

    try {
      if (!this.tracer) {
        this.tracer = new WebGLPathTracer(this.renderer);
        this.tracer.multipleImportanceSampling = true;
        this.tracer.filterGlossyFactor = 0.5;
        this.tracer.renderDelay = 0;
        this.tracer.fadeDuration = 0;
      }
      this.tracer.bounces = Math.max(1, Math.min(8, opts.bounces ?? 4));
      this.tracer.transmissiveBounces = Math.max(1, Math.min(6, opts.transmissiveBounces ?? 3));
      this.tracer.renderScale = Math.max(0.4, Math.min(1.0, opts.renderScale ?? 0.75));
      this.tracer.rasterizeScene = false;
      this.tracer.enablePathTracing = true;

      // Hide helper non-traceables if needed, then build BVH cleanly
      await this.tracer.setSceneAsync(scene, camera);
      this.tracer.reset();

      let rendered = 0;
      while (rendered < targetSamples && performance.now() - t0 < maxTimeMs) {
        this.tracer.renderSample();
        rendered = this.tracer.samples;
        // Yield every 4 samples to keep WebView UI thread responsive
        if (rendered % 4 === 0) {
          await new Promise((r) => setTimeout(r, 0));
        }
      }

      return {
        samplesRendered: rendered,
        elapsedMs: Math.round(performance.now() - t0),
        fallbackUsed: false
      };
    } catch (err) {
      return {
        samplesRendered: 0,
        elapsedMs: Math.round(performance.now() - t0),
        fallbackUsed: true,
        error: err instanceof Error ? err.message : String(err)
      };
    }
  }

  dispose() {
    this.tracer?.dispose();
    this.tracer = null;
  }
}
