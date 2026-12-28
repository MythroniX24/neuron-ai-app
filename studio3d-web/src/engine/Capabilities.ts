import * as THREE from 'three';
import type { StudioCapabilities } from '../types/studio';

export function probeWebGLCapabilities(renderer: THREE.WebGLRenderer): StudioCapabilities {
  const gl = renderer.getContext() as WebGL2RenderingContext;
  const isWebGL2 = typeof WebGL2RenderingContext !== 'undefined' && gl instanceof WebGL2RenderingContext;

  const hasColorBufferFloat = isWebGL2 && Boolean(gl.getExtension('EXT_color_buffer_float'));
  const hasColorBufferHalfFloat =
    isWebGL2 &&
    Boolean(gl.getExtension('EXT_color_buffer_half_float') || gl.getExtension('EXT_color_buffer_float'));
  const hasFloatLinear = Boolean(gl.getExtension('OES_texture_float_linear'));
  const hasHalfFloatLinear = Boolean(gl.getExtension('OES_texture_half_float_linear') || hasFloatLinear);

  let debugRenderer = 'WebGL2';
  try {
    const dbg = gl.getExtension('WEBGL_debug_renderer_info');
    if (dbg) {
      debugRenderer = String(gl.getParameter(dbg.UNMASKED_RENDERER_WEBGL) || 'WebGL2');
    } else {
      debugRenderer = String(gl.getParameter(gl.RENDERER) || 'WebGL2');
    }
  } catch {
    debugRenderer = 'WebGL2';
  }

  const maxCombinedTextures = Number(gl.getParameter(gl.MAX_COMBINED_TEXTURE_IMAGE_UNITS) || 16);
  const maxTextureSize = Number(gl.getParameter(gl.MAX_TEXTURE_SIZE) || 4096);
  // Ensure three.js sees the real combined unit limit before Ultra-Water binds 17 samplers.
  (renderer.capabilities as unknown as { maxTextures: number }).maxTextures = maxCombinedTextures;

  const webCodecs = typeof VideoEncoder !== 'undefined' && typeof VideoFrame !== 'undefined';

  return {
    webgl2: isWebGL2,
    renderer: debugRenderer,
    floatFBO: hasColorBufferFloat && hasFloatLinear,
    halfFloatFBO: hasColorBufferHalfFloat && hasHalfFloatLinear,
    maxTextureSize,
    maxCombinedTextures,
    webCodecs,
    manifoldReady: false,
    assimpReady: false,
    joltReady: false
  };
}

export function createStudioRenderer(canvas: HTMLCanvasElement, antialias = true): THREE.WebGLRenderer {
  const renderer = new THREE.WebGLRenderer({
    canvas,
    antialias,
    alpha: false,
    preserveDrawingBuffer: true,
    powerPreference: 'high-performance'
  });
  renderer.outputColorSpace = THREE.SRGBColorSpace;
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.05;
  renderer.shadowMap.enabled = true;
  renderer.shadowMap.type = THREE.PCFSoftShadowMap;
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 1.5));
  return renderer;
}
