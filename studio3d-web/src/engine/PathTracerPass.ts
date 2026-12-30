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
      const gl = this.renderer.getContext() as WebGL2RenderingContext | null;
      const isWebGL2 = typeof WebGL2RenderingContext !== 'undefined' && gl instanceof WebGL2RenderingContext;
      const hasFloat = Boolean(gl && (gl.getExtension('EXT_color_buffer_float') || gl.getExtension('EXT_color_buffer_half_float')));
      const maxTexUnits = gl ? Number(gl.getParameter(gl.MAX_COMBINED_TEXTURE_IMAGE_UNITS) || 16) : 0;
      if (!isWebGL2 || !hasFloat || maxTexUnits < 16) {
        return {
          samplesRendered: 0,
          elapsedMs: Math.round(performance.now() - t0),
          fallbackUsed: true,
          error: `PathTracer capability check skipped (webgl2=${isWebGL2}, floatFBO=${hasFloat}, texUnits=${maxTexUnits}) — using calibrated PBR fallback.`
        };
      }

      // Normalize attributes so WebGLPathTracer BVH generation never crashes on missing UVs/normals
      const hiddenStudio: Array<{ obj: THREE.Object3D; visible: boolean }> = [];
      scene.traverse((obj) => {
        if (obj.name.startsWith('__studio_contact') || obj.name.startsWith('__studio_water')) {
          hiddenStudio.push({ obj, visible: obj.visible });
          obj.visible = false;
          return;
        }
        const mesh = obj as THREE.Mesh;
        if (mesh.isMesh && mesh.geometry) {
          if (!mesh.geometry.getAttribute('normal')) mesh.geometry.computeVertexNormals();
          if (!mesh.geometry.getAttribute('uv')) {
            const p = mesh.geometry.getAttribute('position');
            if (p) mesh.geometry.setAttribute('uv', new THREE.Float32BufferAttribute(new Float32Array(p.count * 2), 2));
          }
        }
      });

      try {
        if (!this.tracer) {
          this.tracer = new WebGLPathTracer(this.renderer);
          this.tracer.multipleImportanceSampling = true;
          this.tracer.filterGlossyFactor = 0.5;
          this.tracer.renderDelay = 0;
          this.tracer.fadeDuration = 0;
        }
        this.tracer.bounces = Math.max(1, Math.min(6, opts.bounces ?? 3));
        this.tracer.transmissiveBounces = Math.max(1, Math.min(4, opts.transmissiveBounces ?? 2));
        this.tracer.renderScale = Math.max(0.35, Math.min(0.75, opts.renderScale ?? 0.5));
        this.tracer.rasterizeScene = false;
        this.tracer.enablePathTracing = true;

        await this.tracer.setSceneAsync(scene, camera);
        this.tracer.reset();

        const minGuarantee = Math.min(targetSamples, 4);
        let rendered = 0;
        while ((rendered < minGuarantee || (rendered < targetSamples && performance.now() - t0 < maxTimeMs))) {
          this.tracer.renderSample();
          rendered = this.tracer.samples;
          await new Promise((r) => setTimeout(r, 0));
          if (rendered === 0 && performance.now() - t0 > 1800) break;
        }

        // Verify the backbuffer actually received illuminated pixels rather than driver blank output
        let nonDark = 0;
        if (gl) {
          gl.finish();
          const bw = gl.drawingBufferWidth || 512;
          const bh = gl.drawingBufferHeight || 512;
          const px = new Uint8Array(4);
          for (const [fx, fy] of [[0.5, 0.5], [0.4, 0.5], [0.6, 0.5], [0.5, 0.35]]) {
            gl.readPixels(Math.floor(bw * fx), Math.floor(bh * fy), 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
            if (0.2126 * px[0] + 0.7152 * px[1] + 0.0722 * px[2] > 32) nonDark++;
          }
        }
        if (rendered === 0 || (gl && nonDark === 0)) {
          return {
            samplesRendered: 0,
            elapsedMs: Math.round(performance.now() - t0),
            fallbackUsed: true,
            error: rendered === 0 ? 'PathTracer produced 0 samples — using calibrated PBR fallback.' : 'PathTracer frame blank on mobile driver — using calibrated PBR fallback.'
          };
        }

        return {
          samplesRendered: rendered,
          elapsedMs: Math.round(performance.now() - t0),
          fallbackUsed: false
        };
      } finally {
        hiddenStudio.forEach((h) => { h.obj.visible = h.visible; });
      }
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
