import * as THREE from 'three';
import { OceanSim, defaultOceanParams } from '../vendor/ultra-water/water/OceanSim.js';
import { OceanSurface } from '../vendor/ultra-water/water/OceanSurface.js';
import { bakeShoreMap } from '../vendor/ultra-water/water/shoreMap.js';
import { bakeWaterTextures } from '../vendor/ultra-water/water/bakeTextures.js';
import { FloaterShadow } from '../vendor/ultra-water/scene/floaterShadow.js';
import type { StudioCapabilities, WaterSpec } from '../types/studio';

/**
 * Unified Realistic Water & Ocean System:
 * - High-tier WebGL2 (float/halfFloat FBOs): runs IanCadle/Ultra-Water 4-cascade Tessendorf FFT waves,
 *   caustic dispersion, foam textures, Fresnel sky reflection & absorption.
 * - Mobile Fallback tier (when float FBO missing or calm pool mode): multi-octave Gerstner ShaderMaterial
 *   with Fresnel reflection & sun specular glints — zero blank screens on any Android GPU.
 */
export class WaterSystem {
  private spec: WaterSpec = { enabled: false, mode: 'ocean', levelY: 0, size: 160, windSpeed: 10, waveScale: 1.0, swellDirectionDeg: 25 };
  private sim: OceanSim | null = null;
  private surface: OceanSurface | null = null;
  private fallbackMesh: THREE.Mesh | null = null;
  private fallbackUniforms: Record<string, THREE.IUniform> | null = null;
  private simTime = 0;

  constructor(
    private renderer: THREE.WebGLRenderer,
    private scene: THREE.Scene,
    private caps: StudioCapabilities
  ) {}

  isEnabled(): boolean {
    return this.spec.enabled;
  }

  getSpec(): WaterSpec {
    return this.spec;
  }

  configure(newSpec: WaterSpec, sunDir: THREE.Vector3, sunColor: THREE.Color) {
    this.spec = { ...this.spec, ...newSpec };
    this.clearMeshes();
    if (!this.spec.enabled) return;

    const useUltraOcean = this.spec.mode !== 'pool' && this.caps.floatFBO && this.caps.halfFloatFBO && this.caps.maxCombinedTextures >= 16;
    if (useUltraOcean) {
      try {
        this.initUltraWater(sunDir, sunColor);
        return;
      } catch {
        this.disposeUltraWater();
      }
    }
    this.initGerstnerWater(sunDir, sunColor);
  }

  private initUltraWater(sunDir: THREE.Vector3, sunColor: THREE.Color) {
    const levelY = this.spec.levelY ?? 0;
    const params = defaultOceanParams();
    params.windSpeed = this.spec.windSpeed ?? 11;
    params.waveScale = this.spec.waveScale ?? 1.0;
    params.swellDirection = this.spec.swellDirectionDeg ?? 25;

    this.sim = new OceanSim(this.renderer, params);
    const shore = bakeShoreMap(() => -12.0, 400, 128);
    const baked = bakeWaterTextures(this.renderer);
    const skyShim = {
      cube: this.scene.environment,
      cubeSize: 256,
      sunDir: sunDir.clone().normalize(),
      sunColor: new THREE.Vector3(sunColor.r, sunColor.g, sunColor.b).multiplyScalar(3.0)
    };
    const floatShadow = new FloaterShadow();
    this.surface = new OceanSurface(this.sim, shore, skyShim, floatShadow.uniforms);
    this.surface.uniforms.uFoamTex.value = baked.foam;
    if (this.spec.waterColor) {
      this.surface.uniforms.uScatterColor.value.set(this.spec.waterColor);
    }
    if (this.spec.foamTint) {
      this.surface.uniforms.uFoamTint.value.set(this.spec.foamTint);
    }
    // Scale ocean grid so it fits studio scenes cleanly around levelY
    this.surface.mesh.position.y = levelY;
    this.surface.mesh.name = '__studio_ultra_water';
    this.surface.mesh.userData.isEnvironmentHelper = true;
    this.scene.add(this.surface.mesh);

    // Pre-warm FFT once so frame 0 already has displaced ocean geometry
    this.sim.update(0.016);
  }

  private initGerstnerWater(sunDir: THREE.Vector3, sunColor: THREE.Color) {
    const size = this.spec.size ?? 160;
    const levelY = this.spec.levelY ?? 0;
    const segs = this.spec.mode === 'calm' || this.spec.mode === 'pool' ? 64 : 128;
    const geo = new THREE.PlaneGeometry(size, size, segs, segs);
    geo.rotateX(-Math.PI / 2);

    const amp = this.spec.mode === 'calm' || this.spec.mode === 'pool' ? 0.08 : 0.45 * (this.spec.waveScale ?? 1.0);
    const baseColor = new THREE.Color(this.spec.waterColor ?? '#035373');
    const foamColor = new THREE.Color(this.spec.foamTint ?? '#e2f1f8');

    this.fallbackUniforms = {
      uTime: { value: 0 },
      uAmp: { value: amp },
      uSunDir: { value: sunDir.clone().normalize() },
      uSunColor: { value: sunColor.clone() },
      uWaterColor: { value: baseColor },
      uFoamColor: { value: foamColor },
      uSkyTop: { value: new THREE.Color('#60a5fa') },
      uSkyHorizon: { value: new THREE.Color('#dbeafe') }
    };

    const mat = new THREE.ShaderMaterial({
      uniforms: this.fallbackUniforms,
      transparent: true,
      side: THREE.DoubleSide,
      vertexShader: /* glsl */ `
        uniform float uTime;
        uniform float uAmp;
        varying vec3 vWorldPos;
        varying vec3 vNormal;
        varying float vCrest;

        vec3 gerstner(vec2 pos, float k, float s, vec2 d, float a, inout vec3 tangent, inout vec3 binormal) {
          float w = sqrt(9.8 * k);
          float f = k * dot(d, pos) - w * uTime;
          float c = cos(f), si = sin(f);
          tangent += vec3(-d.x * d.x * (s * sin(f)), d.x * (s * cos(f)), -d.x * d.y * (s * sin(f)));
          binormal += vec3(-d.x * d.y * (s * sin(f)), d.y * (s * cos(f)), -d.y * d.y * (s * sin(f)));
          return vec3(d.x * (a * cos(f)), a * sin(f), d.y * (a * cos(f)));
        }

        void main() {
          vec3 p = position;
          vec3 t = vec3(1.0, 0.0, 0.0);
          vec3 b = vec3(0.0, 0.0, 1.0);
          vec3 disp = vec3(0.0);
          disp += gerstner(p.xz, 0.22, 0.35, normalize(vec2(1.0, 0.35)), uAmp * 0.55, t, b);
          disp += gerstner(p.xz, 0.48, 0.28, normalize(vec2(-0.6, 0.8)), uAmp * 0.28, t, b);
          disp += gerstner(p.xz, 1.15, 0.22, normalize(vec2(0.3, -0.95)), uAmp * 0.14, t, b);
          p += disp;
          vNormal = normalize(cross(b, t));
          vCrest = clamp((disp.y / max(uAmp, 0.01)) * 0.5 + 0.5, 0.0, 1.0);
          vec4 wp = modelMatrix * vec4(p, 1.0);
          vWorldPos = wp.xyz;
          gl_Position = projectionMatrix * viewMatrix * wp;
        }
      `,
      fragmentShader: /* glsl */ `
        uniform vec3 uSunDir;
        uniform vec3 uSunColor;
        uniform vec3 uWaterColor;
        uniform vec3 uFoamColor;
        uniform vec3 uSkyTop;
        uniform vec3 uSkyHorizon;
        varying vec3 vWorldPos;
        varying vec3 vNormal;
        varying float vCrest;

        void main() {
          vec3 N = normalize(vNormal);
          vec3 V = normalize(cameraPosition - vWorldPos);
          vec3 L = normalize(uSunDir);
          float fresnel = clamp(0.02 + 0.98 * pow(1.0 - max(dot(N, V), 0.0), 5.0), 0.0, 1.0);
          vec3 R = reflect(-V, N);
          vec3 sky = mix(uSkyHorizon, uSkyTop, clamp(R.y * 0.7 + 0.2, 0.0, 1.0));
          float sss = pow(max(dot(V, -L + N * 0.55), 0.0), 3.0) * vCrest * 0.35;
          vec3 H = normalize(L + V);
          float spec = pow(max(dot(N, H), 0.0), 260.0) * 2.8;
          float foam = smoothstep(0.76, 0.96, vCrest) * 0.55;
          vec3 col = mix(uWaterColor + vec3(0.0, 0.12, 0.14) * sss, sky, fresnel);
          col += uSunColor * spec;
          col = mix(col, uFoamColor, foam);
          float alpha = mix(0.84, 0.98, fresnel + foam);
          gl_FragColor = vec4(col, alpha);
        }
      `
    });

    this.fallbackMesh = new THREE.Mesh(geo, mat);
    this.fallbackMesh.position.y = levelY;
    this.fallbackMesh.name = '__studio_water_fallback';
    this.fallbackMesh.userData.isEnvironmentHelper = true;
    this.scene.add(this.fallbackMesh);
  }

  step(dt: number, camera: THREE.Camera, sunDir?: THREE.Vector3) {
    if (!this.spec.enabled) return;
    this.simTime += dt;
    if (this.sim && this.surface) {
      this.sim.update(dt);
      if (sunDir) this.surface.uniforms.uSunDir.value.copy(sunDir).normalize();
      this.surface.update(camera, this.simTime);
    } else if (this.fallbackUniforms) {
      this.fallbackUniforms.uTime.value = this.simTime;
      if (sunDir) this.fallbackUniforms.uSunDir.value.copy(sunDir).normalize();
    }
  }

  /** Analytical Gerstner wave sampler for fast deterministic CPU + Jolt buoyancy coupling. */
  sampleHeightAt(x: number, z: number): number {
    const baseY = this.spec.levelY ?? 0;
    if (!this.spec.enabled) return baseY;
    const amp = this.spec.mode === 'calm' || this.spec.mode === 'pool' ? 0.06 : 0.42 * (this.spec.waveScale ?? 1.0);
    const t = this.simTime;
    const w1 = amp * 0.55 * Math.sin(0.22 * (x * 0.94 + z * 0.33) - 1.46 * t);
    const w2 = amp * 0.28 * Math.sin(0.48 * (-x * 0.6 + z * 0.8) - 2.16 * t);
    const w3 = amp * 0.14 * Math.sin(1.15 * (x * 0.3 - z * 0.95) - 3.35 * t);
    return baseY + w1 + w2 + w3;
  }

  private clearMeshes() {
    this.disposeUltraWater();
    if (this.fallbackMesh) {
      this.fallbackMesh.parent?.remove(this.fallbackMesh);
      this.fallbackMesh.geometry.dispose();
      (this.fallbackMesh.material as THREE.Material).dispose();
      this.fallbackMesh = null;
      this.fallbackUniforms = null;
    }
  }

  private disposeUltraWater() {
    if (this.surface) {
      this.surface.mesh.parent?.remove(this.surface.mesh);
      this.surface.material.dispose();
      this.surface = null;
    }
    this.sim = null;
  }

  dispose() {
    this.clearMeshes();
  }
}
