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
const btnPlay = document.getElementById('btn-play') as HTMLButtonElement;
const btnReset = document.getElementById('btn-reset') as HTMLButtonElement;

const kernel = new StudioKernel(canvas);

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
let animTime = 0;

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

window.NeuronViewerLoadBase64 = async (fileName: string, base64: string) => {
  statusEl.textContent = `Loading ${fileName}…`;
  try {
    const info = await kernel.importModel(fileName, base64, true);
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
  kernel.camAnim.controls.update(dt);
  if (playing && kernel.camAnim.getClips().length > 0) {
    animTime += dt;
    kernel.camAnim.seekToTime(animTime);
  }
  const prev = kernel.scene.overrideMaterial;
  if (viewMode === 'clay') kernel.scene.overrideMaterial = clayMat;
  else if (viewMode === 'wireframe') kernel.scene.overrideMaterial = wireMat;
  kernel.renderer.render(kernel.scene, kernel.camera);
  kernel.scene.overrideMaterial = prev;
  requestAnimationFrame(loop);
}
requestAnimationFrame(loop);
