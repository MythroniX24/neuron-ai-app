import * as THREE from 'three';
import { StudioKernel } from './engine/StudioKernel';

declare global {
  interface Window {
    NeuronViewerLoadBase64?: (fileName: string, base64: string) => Promise<void>;
  }
}

const canvas = document.getElementById('viewer-canvas') as HTMLCanvasElement;
const statusEl = document.getElementById('status-bar') as HTMLElement;
const btnPbr = document.getElementById('btn-pbr') as HTMLButtonElement;
const btnClay = document.getElementById('btn-clay') as HTMLButtonElement;
const btnWire = document.getElementById('btn-wire') as HTMLButtonElement;
const btnTurntable = document.getElementById('btn-turntable') as HTMLButtonElement;
const btnStudio = document.getElementById('btn-studio') as HTMLButtonElement;
const btnPlay = document.getElementById('btn-play') as HTMLButtonElement;
const btnReset = document.getElementById('btn-reset') as HTMLButtonElement;

const kernel = new StudioKernel(canvas);
void kernel.configureEnvironment({ hdriPreset: 'studio', ao: true, bloom: true, bloomIntensity: 0.42 });

function resizeViewer() {
  const w = Math.max(200, window.innerWidth);
  const h = Math.max(200, window.innerHeight);
  kernel.renderer.setSize(w, h, false);
  kernel.camera.aspect = w / h;
  kernel.camera.updateProjectionMatrix();
}
window.addEventListener('resize', resizeViewer);
resizeViewer();

let viewMode: 'pbr' | 'clay' | 'wireframe' = 'pbr';
let playing = true;
let turntable = false;
let animTime = 0;
const studioModes = ['studio', 'showroom_white', 'dramatic_rim', 'golden_hour'] as const;
let studioIdx = 0;

const clayMat = new THREE.MeshStandardMaterial({ color: '#d1d5db', roughness: 0.72, metalness: 0.05 });
const wireMat = new THREE.MeshBasicMaterial({ color: '#38bdf8', wireframe: true });

function setActivePill(activeBtn: HTMLButtonElement) {
  [btnPbr, btnClay, btnWire].forEach((b) => b.classList.remove('active'));
  activeBtn.classList.add('active');
}

btnPbr.onclick = () => { viewMode = 'pbr'; setActivePill(btnPbr); };
btnClay.onclick = () => { viewMode = 'clay'; setActivePill(btnClay); };
btnWire.onclick = () => { viewMode = 'wireframe'; setActivePill(btnWire); };
btnReset.onclick = () => { kernel.configureCamera({ fitScene: true }); };
btnPlay.onclick = () => {
  playing = !playing;
  btnPlay.textContent = playing ? 'Pause' : 'Play';
};
btnTurntable.onclick = () => {
  turntable = !turntable;
  btnTurntable.classList.toggle('active', turntable);
};
btnStudio.onclick = () => {
  studioIdx = (studioIdx + 1) % studioModes.length;
  const preset = studioModes[studioIdx];
  btnStudio.textContent = preset === 'showroom_white' ? 'Light' : preset === 'dramatic_rim' ? 'Rim' : preset === 'golden_hour' ? 'Gold' : 'Showroom';
  void kernel.configureEnvironment({ hdriPreset: preset, ao: true, bloom: true, bloomIntensity: 0.42 });
};

window.NeuronViewerLoadBase64 = async (fileName: string, base64: string) => {
  statusEl.textContent = `Loading ${fileName}…`;
  try {
    const info = await kernel.importModel(fileName, base64, true);
    kernel.env.updateContactShadow();
    const clips = kernel.camAnim.getClips();
    if (clips.length > 0) {
      btnPlay.style.display = 'inline-block';
    }
    statusEl.textContent = `${fileName} · ${info.spatial.meshCount} parts · ${info.spatial.triangleTotal} tris`;
  } catch (err) {
    statusEl.textContent = `Failed to load model: ${err instanceof Error ? err.message : String(err)}`;
  }
};

let last = performance.now();
function loop(now: number) {
  const dt = Math.min(0.05, (now - last) / 1000);
  last = now;
  if (turntable) {
    kernel.camAnim.controls.azimuthAngle += dt * 0.48;
  }
  kernel.camAnim.controls.update(dt);
  if (playing && kernel.camAnim.getClips().length > 0) {
    animTime += dt;
    kernel.camAnim.seekToTime(animTime);
  }
  const w = Math.max(200, window.innerWidth);
  const h = Math.max(200, window.innerHeight);
  const prev = kernel.scene.overrideMaterial;
  if (viewMode === 'clay') kernel.scene.overrideMaterial = clayMat;
  else if (viewMode === 'wireframe') kernel.scene.overrideMaterial = wireMat;
  kernel.env.render(w, h, viewMode === 'pbr');
  kernel.scene.overrideMaterial = prev;
  requestAnimationFrame(loop);
}
requestAnimationFrame(loop);
