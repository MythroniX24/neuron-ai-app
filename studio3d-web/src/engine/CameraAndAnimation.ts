import * as THREE from 'three';
import CameraControls from 'camera-controls';
import type { AnimationTrackSpec, CameraRailSpec, CameraSpec } from '../types/studio';

CameraControls.install({ THREE });

export const INSPECTION_VIEWS: Array<{ name: string; azDeg: number; elDeg: number }> = [
  { name: 'three_quarter', azDeg: 38, elDeg: 22 },
  { name: 'front', azDeg: 0, elDeg: 10 },
  { name: 'side_right', azDeg: 90, elDeg: 12 },
  { name: 'rear_3q', azDeg: -142, elDeg: 28 }
];

export class CameraAndAnimationController {
  public controls: CameraControls;
  private mixer: THREE.AnimationMixer | null = null;
  private clips: THREE.AnimationClip[] = [];
  private activeActions: THREE.AnimationAction[] = [];
  private activeRail: {
    curve: THREE.CatmullRomCurve3;
    duration: number;
    lookAt: THREE.Vector3 | string;
    fovs?: number[];
  } | null = null;
  private duration = 0;

  constructor(
    private camera: THREE.PerspectiveCamera,
    domElement: HTMLElement,
    private scene: THREE.Scene
  ) {
    this.controls = new CameraControls(camera, domElement);
    this.controls.dampingFactor = 0.12;
  }

  getDuration(): number {
    return this.duration;
  }

  setCamera(spec: CameraSpec, resolveTargetNode?: (name: string) => THREE.Object3D | undefined) {
    if (spec.fov && spec.fov >= 10 && spec.fov <= 120) {
      this.camera.fov = spec.fov;
      this.camera.updateProjectionMatrix();
    }

    if (spec.fitObject && resolveTargetNode) {
      const obj = resolveTargetNode(spec.fitObject);
      if (obj) {
        const box = new THREE.Box3().setFromObject(obj);
        if (!box.isEmpty()) {
          void this.controls.fitToBox(box, false, { paddingLeft: 0.4, paddingRight: 0.4, paddingTop: 0.4, paddingBottom: 0.4 });
          this.controls.update(1);
          return;
        }
      }
    }

    if (spec.fitScene) {
      const box = this.computeUserSceneBounds();
      if (!box.isEmpty()) {
        const size = box.getSize(new THREE.Vector3());
        const center = box.getCenter(new THREE.Vector3());
        const maxDim = Math.max(size.x, size.y, size.z, 1);
        const dist = maxDim * 1.85;
        this.controls.setLookAt(
          center.x + dist * 0.65,
          center.y + dist * 0.48,
          center.z + dist * 0.65,
          center.x,
          center.y,
          center.z,
          false
        );
        this.controls.update(1);
        return;
      }
    }

    if (spec.preset) {
      const box = this.computeUserSceneBounds();
      const center = box.isEmpty() ? new THREE.Vector3(0, 0.5, 0) : box.getCenter(new THREE.Vector3());
      const maxDim = box.isEmpty() ? 3 : Math.max(...box.getSize(new THREE.Vector3()).toArray(), 1);
      const dist = spec.preset === 'close_up' ? maxDim * 1.1 : maxDim * 1.9;
      let az = 38;
      let el = 24;
      switch (spec.preset) {
        case 'front': az = 0; el = 8; break;
        case 'back': az = 180; el = 8; break;
        case 'right': az = 90; el = 8; break;
        case 'left': az = -90; el = 8; break;
        case 'top': az = 0; el = 85; break;
        case 'bottom': az = 0; el = -85; break;
        case 'close_up': az = 30; el = 18; break;
      }
      const pos = this.sphericalOffset(center, dist, az, el);
      this.controls.setLookAt(pos.x, pos.y, pos.z, center.x, center.y, center.z, false);
      this.controls.update(1);
    }

    if (spec.position || spec.target) {
      const pos = spec.position ?? this.camera.position.toArray();
      const curTarget = this.controls.getTarget(new THREE.Vector3());
      const tgt = spec.target ?? curTarget.toArray();
      this.controls.setLookAt(pos[0], pos[1], pos[2], tgt[0], tgt[1], tgt[2], false);
      this.controls.update(1);
    }
  }

  frameAnglePreset(azDeg: number, elDeg: number, marginScale = 1.35) {
    const box = this.computeUserSceneBounds();
    const center = box.isEmpty() ? new THREE.Vector3(0, 0.5, 0) : box.getCenter(new THREE.Vector3());
    const sphere = box.isEmpty() ? new THREE.Sphere(center, 1.5) : box.getBoundingSphere(new THREE.Sphere());
    const vFov = THREE.MathUtils.degToRad(this.camera.fov);
    const hFov = 2 * Math.atan(Math.tan(vFov * 0.5) * Math.max(0.5, this.camera.aspect));
    const halfAngle = Math.max(0.18, Math.min(vFov, hFov) * 0.5);
    const baseDist = Math.max(1.2, sphere.radius) / Math.sin(halfAngle);
    const dist = baseDist * (marginScale / 1.45);
    const pos = this.sphericalOffset(center, dist, azDeg, elDeg);
    this.controls.setLookAt(pos.x, pos.y, pos.z, center.x, center.y, center.z, false);
    this.controls.update(1);
  }

  private sphericalOffset(center: THREE.Vector3, dist: number, azDeg: number, elDeg: number): THREE.Vector3 {
    const phi = THREE.MathUtils.degToRad(90 - elDeg);
    const theta = THREE.MathUtils.degToRad(azDeg);
    const offset = new THREE.Vector3().setFromSphericalCoords(dist, phi, theta);
    return center.clone().add(offset);
  }

  computeUserSceneBounds(): THREE.Box3 {
    const box = new THREE.Box3();
    this.scene.traverse((obj) => {
      if (obj.name.startsWith('__studio_') || obj.name === 'Sky' || obj.userData?.isEnvironmentHelper) return;
      let cur: THREE.Object3D | null = obj.parent;
      while (cur) {
        if (cur.name.startsWith('__studio_') || cur.name === 'Sky' || cur.userData?.isEnvironmentHelper) return;
        cur = cur.parent;
      }
      const mesh = obj as THREE.Mesh;
      if (mesh.isMesh && mesh.visible) {
        box.expandByObject(mesh);
      }
    });
    return box;
  }

  compileKeyframeTracks(tracks: AnimationTrackSpec[], resolveTargetNode: (name: string) => THREE.Object3D | undefined) {
    if (!this.mixer) this.mixer = new THREE.AnimationMixer(this.scene);
    this.clearClips();

    let maxDur = 0;
    for (const trackSpec of tracks) {
      const target = resolveTargetNode(trackSpec.targetName);
      if (!target || trackSpec.keyframes.length === 0) continue;

      const sorted = [...trackSpec.keyframes].sort((a, b) => a.time - b.time);
      const times = sorted.map((k) => k.time);
      maxDur = Math.max(maxDur, times[times.length - 1]);

      const keyTracks: THREE.KeyframeTrack[] = [];

      if (sorted.some((k) => k.position)) {
        const vals: number[] = [];
        const basePos = target.position.toArray();
        for (const k of sorted) {
          const p = k.position ?? basePos;
          vals.push(p[0], p[1], p[2]);
        }
        const t = new THREE.VectorKeyframeTrack(`${target.name}.position`, times, vals);
        t.setInterpolation(sorted[0].easing === 'linear' ? THREE.InterpolateLinear : THREE.InterpolateSmooth);
        keyTracks.push(t);
      }

      if (sorted.some((k) => k.rotationDeg)) {
        const vals: number[] = [];
        const q = new THREE.Quaternion();
        const e = new THREE.Euler();
        const baseRot = [
          THREE.MathUtils.radToDeg(target.rotation.x),
          THREE.MathUtils.radToDeg(target.rotation.y),
          THREE.MathUtils.radToDeg(target.rotation.z)
        ];
        for (const k of sorted) {
          const r = k.rotationDeg ?? baseRot;
          e.set(
            THREE.MathUtils.degToRad(r[0]),
            THREE.MathUtils.degToRad(r[1]),
            THREE.MathUtils.degToRad(r[2])
          );
          q.setFromEuler(e);
          vals.push(q.x, q.y, q.z, q.w);
        }
        keyTracks.push(new THREE.QuaternionKeyframeTrack(`${target.name}.quaternion`, times, vals));
      }

      if (sorted.some((k) => k.scale)) {
        const vals: number[] = [];
        const baseScale = target.scale.toArray();
        for (const k of sorted) {
          const s = k.scale ?? baseScale;
          vals.push(s[0], s[1], s[2]);
        }
        keyTracks.push(new THREE.VectorKeyframeTrack(`${target.name}.scale`, times, vals));
      }

      if (keyTracks.length > 0) {
        const clip = new THREE.AnimationClip(`track_${target.name}`, Math.max(0.01, maxDur), keyTracks);
        const action = this.mixer.clipAction(clip);
        if (trackSpec.loop === 'once') {
          action.setLoop(THREE.LoopOnce, 1);
          action.clampWhenFinished = true;
        } else if (trackSpec.loop === 'pingpong') {
          action.setLoop(THREE.LoopPingPong, Infinity);
        } else {
          action.setLoop(THREE.LoopRepeat, Infinity);
        }
        action.play();
        this.clips.push(clip);
        this.activeActions.push(action);
      }
    }

    this.duration = Math.max(this.duration, maxDur);
    return { clipCount: this.clips.length, duration: this.duration };
  }

  setExternalClips(clips: THREE.AnimationClip[]) {
    if (!this.mixer) this.mixer = new THREE.AnimationMixer(this.scene);
    this.clearClips();
    for (const clip of clips) {
      const action = this.mixer.clipAction(clip);
      action.play();
      this.clips.push(clip);
      this.activeActions.push(action);
      this.duration = Math.max(this.duration, clip.duration);
    }
  }

  getClips(): THREE.AnimationClip[] {
    return this.clips;
  }

  setCameraRail(rail: CameraRailSpec) {
    const pts = rail.points.map(([x, y, z]) => new THREE.Vector3(x, y, z));
    const curve = new THREE.CatmullRomCurve3(pts, Boolean(rail.closed));
    const lookAt = Array.isArray(rail.lookAt)
      ? new THREE.Vector3(rail.lookAt[0], rail.lookAt[1], rail.lookAt[2])
      : rail.lookAt ?? new THREE.Vector3(0, 0, 0);
    this.activeRail = {
      curve,
      duration: Math.max(0.1, rail.duration),
      lookAt,
      fovs: rail.fovs
    };
    this.duration = Math.max(this.duration, this.activeRail.duration);
  }

  seekToTime(timeSec: number, resolveTargetNode?: (name: string) => THREE.Object3D | undefined) {
    if (this.mixer) {
      this.mixer.setTime(timeSec);
    }
    if (this.activeRail && this.activeRail.duration > 0) {
      const u = THREE.MathUtils.clamp(timeSec / this.activeRail.duration, 0, 1);
      const pos = this.activeRail.curve.getPointAt(u);
      let lookPos: THREE.Vector3;
      if (typeof this.activeRail.lookAt === 'string' && resolveTargetNode) {
        const obj = resolveTargetNode(this.activeRail.lookAt);
        lookPos = obj ? obj.getWorldPosition(new THREE.Vector3()) : new THREE.Vector3(0, 0, 0);
      } else if (this.activeRail.lookAt instanceof THREE.Vector3) {
        lookPos = this.activeRail.lookAt;
      } else {
        lookPos = new THREE.Vector3(0, 0, 0);
      }
      if (this.activeRail.fovs && this.activeRail.fovs.length >= 2) {
        const f0 = this.activeRail.fovs[0];
        const f1 = this.activeRail.fovs[this.activeRail.fovs.length - 1];
        this.camera.fov = THREE.MathUtils.lerp(f0, f1, u);
        this.camera.updateProjectionMatrix();
      }
      this.controls.setLookAt(pos.x, pos.y, pos.z, lookPos.x, lookPos.y, lookPos.z, false);
      this.controls.update(1);
    }
  }

  clearClips() {
    this.activeActions.forEach((a) => a.stop());
    this.activeActions = [];
    this.clips = [];
    this.mixer?.stopAllAction();
    this.duration = 0;
  }

  clearRail() {
    this.activeRail = null;
  }
}
