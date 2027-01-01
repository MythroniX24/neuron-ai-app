import * as THREE from 'three';
import { StudioKernel } from './engine/StudioKernel';

declare global {
  interface Window {
    NeuronViewerLoadBase64?: (fileName: string, base64: string) => Promise<void>;
    NeuronViewerLoadUrl?: (fileName: string, url: string) => Promise<void>;
  }
}

const canvas = document.getElementById('viewer-canvas') as HTMLCanvasElement;
const statusEl = document.getElementById('status-bar') as HTMLElement;
const btnPbr = document.getElementById('btn-pbr') as HTMLButtonElement;
const btnClay = document.getElementById('btn-clay') as HTMLButtonElement;
const btnWire = document.getElementById('btn-wire') as HTMLButtonElement;
const btnTurntable = document.getElementById('btn-turntable') as HTMLButtonElement;
const btnStudio = document.getElementById('btn-studio') as HTMLButtonElement;
const btnCam = document.getElementById('btn-cam') as HTMLButtonElement;
const btnPaint = document.getElementById('btn-paint') as HTMLButtonElement;
const btnExplode = document.getElementById('btn-explode') as HTMLButtonElement;
const explodeWrap = document.getElementById('explode-wrap') as HTMLElement;
const explodeSlider = document.getElementById('explode-slider') as HTMLInputElement;
const hotspotLayer = document.getElementById('hotspot-layer') as HTMLElement;
const hotspotCard = document.getElementById('hotspot-card') as HTMLElement;
const btnPlay = document.getElementById('btn-play') as HTMLButtonElement;
const btnReset = document.getElementById('btn-reset') as HTMLButtonElement;

interface ViewerAnnotation {
  id: string;
  label: string;
  detail: string;
  position: [number, number, number];
}
const explodeBasePositions = new Map<THREE.Object3D, { base: THREE.Vector3; dir: THREE.Vector3 }>();
let activeAnnotations: ViewerAnnotation[] = [];
const hotspotButtons = new Map<string, HTMLButtonElement>();
const tmpProj = new THREE.Vector3();

const kernel = new StudioKernel(canvas);
// Cap interactive viewer DPR at 1.5 & disable heavy per-frame N8AO/Bloom pass for smooth 60fps orbit on mobile GPUs.
kernel.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 1.5));
void kernel.configureEnvironment({ hdriPreset: 'studio', ao: false, bloom: false }).then(() => {
  requestRender();
});

let renderScheduled = false;
let needsContinuous = false;
let isUserOrbiting = false;
let orbitSettleTimer: number | null = null;
let last = performance.now();

function requestRender() {
  if (renderScheduled) return;
  renderScheduled = true;
  requestAnimationFrame(renderFrame);
}

function updateContinuousState() {
  const hasAnim = playing && kernel.camAnim.getClips().length > 0;
  needsContinuous = turntable || hasAnim || isUserOrbiting;
  if (needsContinuous) requestRender();
}

function resizeViewer() {
  const w = Math.max(200, window.innerWidth);
  const h = Math.max(200, window.innerHeight);
  kernel.renderer.setSize(w, h, false);
  kernel.camera.aspect = w / h;
  kernel.camera.updateProjectionMatrix();
  requestRender();
}
window.addEventListener('resize', resizeViewer);
resizeViewer();

// Schedule on-demand frames strictly when user touches/drags/zooms or controls damp toward rest.
const controls = kernel.camAnim.controls;
controls.addEventListener('controlstart', () => {
  isUserOrbiting = true;
  if (orbitSettleTimer !== null) {
    window.clearTimeout(orbitSettleTimer);
    orbitSettleTimer = null;
  }
  updateContinuousState();
});
controls.addEventListener('control', () => {
  requestRender();
});
controls.addEventListener('controlend', () => {
  if (orbitSettleTimer !== null) window.clearTimeout(orbitSettleTimer);
  // Keep smooth damping tail alive briefly after finger lift, then drop to 0% idle GPU!
  orbitSettleTimer = window.setTimeout(() => {
    isUserOrbiting = false;
    orbitSettleTimer = null;
    updateContinuousState();
  }, 650);
  requestRender();
});
controls.addEventListener('update', () => {
  requestRender();
});

let viewMode: 'pbr' | 'clay' | 'wireframe' = 'pbr';
let playing = true;
let turntable = false;
let animTime = 0;
const studioModes = ['studio', 'showroom_white', 'dramatic_rim', 'golden_hour'] as const;
let studioIdx = 0;
const camPresets = [
  { label: '3/4 Hero', preset: undefined as undefined | 'front' | 'right' | 'back' | 'top' },
  { label: 'Front', preset: 'front' as const },
  { label: 'Side', preset: 'right' as const },
  { label: 'Rear', preset: 'back' as const },
  { label: 'Top', preset: 'top' as const }
];
let camIdx = 0;
const paintColors = ['#dc2626', '#1d4ed8', '#10b981', '#f59e0b', '#e2e8f0', '#18181b'];
let paintIdx = -1;

const clayMat = new THREE.MeshStandardMaterial({ color: '#d1d5db', roughness: 0.72, metalness: 0.05 });
const wireMat = new THREE.MeshBasicMaterial({ color: '#38bdf8', wireframe: true });

function setActivePill(activeBtn: HTMLButtonElement) {
  [btnPbr, btnClay, btnWire].forEach((b) => b.classList.remove('active'));
  activeBtn.classList.add('active');
}

btnPbr.onclick = () => { viewMode = 'pbr'; setActivePill(btnPbr); requestRender(); };
btnClay.onclick = () => { viewMode = 'clay'; setActivePill(btnClay); requestRender(); };
btnWire.onclick = () => { viewMode = 'wireframe'; setActivePill(btnWire); requestRender(); };
btnReset.onclick = () => {
  kernel.configureCamera({ fitScene: true });
  requestRender();
};
btnPlay.onclick = () => {
  playing = !playing;
  btnPlay.textContent = playing ? 'Pause' : 'Play';
  updateContinuousState();
};
btnTurntable.onclick = () => {
  turntable = !turntable;
  btnTurntable.classList.toggle('active', turntable);
  updateContinuousState();
};
btnStudio.onclick = () => {
  studioIdx = (studioIdx + 1) % studioModes.length;
  const preset = studioModes[studioIdx];
  btnStudio.textContent = preset === 'showroom_white' ? 'Light' : preset === 'dramatic_rim' ? 'Rim' : preset === 'golden_hour' ? 'Gold' : 'Showroom';
  void kernel.configureEnvironment({ hdriPreset: preset, ao: false, bloom: false }).then(() => requestRender());
};
btnCam.onclick = () => {
  camIdx = (camIdx + 1) % camPresets.length;
  const cur = camPresets[camIdx];
  btnCam.textContent = cur.label;
  if (cur.preset) kernel.configureCamera({ preset: cur.preset });
  else kernel.configureCamera({ fitScene: true });
  requestRender();
};
btnPaint.onclick = () => {
  paintIdx = (paintIdx + 1) % paintColors.length;
  const hex = paintColors[paintIdx];
  let updated = 0;
  kernel.scene.traverse((obj) => {
    const m = obj as THREE.Mesh;
    if (!m.isMesh || !m.material) return;
    const mats = Array.isArray(m.material) ? m.material : [m.material];
    for (const mat of mats) {
      const std = mat as THREE.MeshStandardMaterial;
      if ((std.name && std.name.startsWith('car_paint')) || std.userData?.preset === 'car_paint') {
        std.color.set(hex);
        std.needsUpdate = true;
        updated++;
      }
    }
  });
  if (updated > 0) requestRender();
};

function buildExplodeAndHotspots() {
  explodeBasePositions.clear();
  explodeSlider.value = '0';
  explodeWrap.style.display = 'none';
  btnExplode.classList.remove('active');

  const bounds = kernel.camAnim.computeUserSceneBounds();
  const center = bounds.isEmpty() ? new THREE.Vector3() : bounds.getCenter(new THREE.Vector3());
  const span = Math.max(0.6, bounds.isEmpty() ? 1 : bounds.getSize(new THREE.Vector3()).length());
  kernel.scene.traverse((o) => {
    if (o.name.startsWith('__studio_') || o.userData?.isEnvironmentHelper || o.type === 'Sky') return;
    const m = o as THREE.Mesh;
    if (!m.isMesh) return;
    const box = new THREE.Box3().setFromObject(m);
    const mc = box.getCenter(new THREE.Vector3());
    const dir = mc.sub(center);
    if (dir.lengthSq() < 1e-6) dir.set(0, 1, 0);
    else dir.normalize();
    dir.multiplyScalar(span * 0.45);
    explodeBasePositions.set(m, { base: m.position.clone(), dir });
  });

  // Collect hotspot annotations stored in GLB extras (`userData.__annotations`)
  activeAnnotations = [];
  hotspotLayer.innerHTML = '';
  hotspotButtons.clear();
  hotspotCard.style.display = 'none';
  kernel.scene.traverse((o) => {
    const ann = o.userData?.__annotations;
    if (Array.isArray(ann)) {
      for (const item of ann) {
        if (item && typeof item.label === 'string' && Array.isArray(item.position)) {
          activeAnnotations.push(item as ViewerAnnotation);
        }
      }
    }
  });
  for (const a of activeAnnotations) {
    const btn = document.createElement('button');
    btn.className = 'hotspot-pin';
    btn.textContent = a.label;
    btn.onclick = () => {
      hotspotCard.innerHTML = `<strong>${a.label}</strong>${a.detail ? `<div style="margin-top:4px;color:#cbd5e1;">${a.detail}</div>` : ''}`;
      hotspotCard.style.display = 'block';
      const [px, py, pz] = a.position;
      void controls.setLookAt(px + span * 0.55, py + span * 0.35, pz + span * 0.55, px, py, pz, true);
      requestRender();
    };
    hotspotLayer.appendChild(btn);
    hotspotButtons.set(a.id || a.label, btn);
  }
}

function applyExplodeFactor(frac: number) {
  explodeBasePositions.forEach(({ base, dir }, obj) => {
    obj.position.copy(base).addScaledVector(dir, frac);
    obj.updateMatrixWorld(true);
  });
  requestRender();
}

btnExplode.onclick = () => {
  const show = explodeWrap.style.display === 'none';
  explodeWrap.style.display = show ? 'flex' : 'none';
  btnExplode.classList.toggle('active', show);
  if (!show) {
    explodeSlider.value = '0';
    applyExplodeFactor(0);
  }
};
explodeSlider.oninput = () => {
  applyExplodeFactor(Number(explodeSlider.value) / 100);
};

function updateHotspotsOverlay(w: number, h: number) {
  if (activeAnnotations.length === 0) return;
  for (const a of activeAnnotations) {
    const btn = hotspotButtons.get(a.id || a.label);
    if (!btn) continue;
    tmpProj.set(a.position[0], a.position[1], a.position[2]).project(kernel.camera);
    if (tmpProj.z > 1) {
      btn.style.display = 'none';
    } else {
      btn.style.display = 'block';
      btn.style.left = `${(tmpProj.x * 0.5 + 0.5) * w}px`;
      btn.style.top = `${(-tmpProj.y * 0.5 + 0.5) * h}px`;
    }
  }
}

function afterModelImported(fileName: string, info: { spatial: { meshCount: number; triangleTotal: number } }) {
  kernel.env.updateContactShadow();
  buildExplodeAndHotspots();
  const clips = kernel.camAnim.getClips();
  btnPlay.style.display = clips.length > 0 ? 'inline-block' : 'none';
  statusEl.textContent = `${fileName} · ${info.spatial.meshCount} parts · ${info.spatial.triangleTotal} tris`;
  last = performance.now();
  updateContinuousState();
  requestRender();
}

window.NeuronViewerLoadBase64 = async (fileName: string, base64: string) => {
  statusEl.textContent = `Loading ${fileName}…`;
  try {
    const info = await kernel.importModel(fileName, base64, true);
    afterModelImported(fileName, info);
  } catch (err) {
    statusEl.textContent = `Failed to load model: ${err instanceof Error ? err.message : String(err)}`;
  }
};

window.NeuronViewerLoadUrl = async (fileName: string, url: string) => {
  statusEl.textContent = `Loading ${fileName}…`;
  try {
    const info = await kernel.importModelUrl(fileName, url, true);
    afterModelImported(fileName, info);
  } catch (err) {
    statusEl.textContent = `Failed to load model: ${err instanceof Error ? err.message : String(err)}`;
  }
};

function renderFrame(now: number) {
  renderScheduled = false;
  const dt = Math.min(0.05, Math.max(0.001, (now - last) / 1000));
  last = now;
  if (turntable) {
    controls.azimuthAngle += dt * 0.48;
  }
  const camMoved = controls.update(dt);
  if (playing && kernel.camAnim.getClips().length > 0) {
    animTime += dt;
    kernel.camAnim.seekToTime(animTime);
  }
  const w = Math.max(200, window.innerWidth);
  const h = Math.max(200, window.innerHeight);
  const prev = kernel.scene.overrideMaterial;
  if (viewMode === 'clay') kernel.scene.overrideMaterial = clayMat;
  else if (viewMode === 'wireframe') kernel.scene.overrideMaterial = wireMat;
  kernel.env.render(w, h, false);
  kernel.scene.overrideMaterial = prev;
  updateHotspotsOverlay(w, h);

  if (needsContinuous || camMoved) {
    requestRender();
  }
}

document.addEventListener('visibilitychange', () => {
  if (!document.hidden) requestRender();
});

requestRender();
