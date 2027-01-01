import * as THREE from 'three';
import {
  extrudeFaces,
  bevelEdges,
  smoothMesh,
  repairMesh
} from '../vendor/feral-mesh/index';
import {
  fromObject3D,
  toBufferGeometry
} from '../vendor/feral-mesh/three/index';
import type {
  AnimationTrackSpec,
  AutoFixOptions,
  CameraRailSpec,
  CameraSpec,
  EnvironmentSpec,
  NodeOpSpec,
  PatchOpSpec,
  PhysicsBodySpec,
  PhysicsConstraintSpec,
  PolyTarget,
  PolyTargetConfig,
  SpatialReport,
  StudioCapabilities,
  WaterSpec
} from '../types/studio';
import { createStudioRenderer, probeWebGLCapabilities } from './Capabilities';
import { buildPBRMaterial, EnvironmentController, setActiveMaterialPolyTarget } from './HdriAndPostFX';
import { WaterSystem } from './WaterSystem';
import {
  applyFeralMeshOp,
  applyMaterialSpec,
  buildCustomShapeGeometry,
  buildPrimitiveGeometry,
  getManifold,
  repairBufferGeometry,
  repairObjectTree,
  runManifoldCsg,
  stripDegenerateTriangles
} from './GeometryOps';
import { toCreasedNormals } from 'three/examples/jsm/utils/BufferGeometryUtils.js';
import {
  bevelGeometry,
  createCoonsPatch,
  createExtrudeSpline,
  createMultiLoft,
  createNurbsLoft,
  createRoundedBox,
  createSubdGeometry,
  createSweepGeometry,
  createTaperedLathe,
  createWatertightLoft,
  enforceOutwardWinding,
  linearArrayObject,
  mirrorObjectX,
  radialArrayObject,
  safeMergeGeometries,
  seatObjectOnGround,
  simplifyGeometry,
  unwrapObject3D,
  bakeCavityAO,
  applySmartPoly,
  markSculptMethod
} from './ModelingDSL';
import { ProceduralKit } from './ProceduralKit';
import { SdfSculptor } from './SdfSculptor';
import { attachToSocket, SculptBuilders } from './SculptBuilders';
import { DetailKit, TextureKit } from './DetailKit';
import { CameraAndAnimationController, INSPECTION_VIEWS } from './CameraAndAnimation';
import { PathTracerPass, type PathTraceOptions } from './PathTracerPass';
import { runSpatialGates } from './SpatialGates';
import {
  base64ToUint8Array,
  exportSceneFormat,
  importModelBytes,
  renderDeterministicVideo,
  uint8ArrayToBase64
} from './VideoAndIO';
import { PhysicsWorld } from './PhysicsWorld';
import {
  addHotspotAnnotation,
  analyzePrintability,
  applyWeathering,
  buildPresetAnimationTrack,
  createInstancedScatter,
  createTerrainMesh,
  projectDecal,
  solveTwoBoneIK,
  VfxEmitterManager,
  type AnimPresetName,
  type DecalOptions,
  type InstancedScatterOptions,
  type TerrainOptions,
  type VfxEmitterSpec,
  type WeatheringOptions
} from './StudioFeatures';

export interface UndoEntry {
  label: string;
  sceneGlbBytes: Uint8Array;
}

export class StudioKernel {
  public readonly canvas: HTMLCanvasElement;
  public readonly renderer: THREE.WebGLRenderer;
  public readonly scene: THREE.Scene;
  public readonly camera: THREE.PerspectiveCamera;
  public readonly caps: StudioCapabilities;
  public readonly env: EnvironmentController;
  public readonly water: WaterSystem;
  public readonly camAnim: CameraAndAnimationController;
  public readonly pathTracer: PathTracerPass;
  public readonly physics: PhysicsWorld;
  public readonly vfx: VfxEmitterManager;

  private nodes = new Map<string, THREE.Object3D>();
  private undoStack: UndoEntry[] = [];
  private renderWidth = 768;
  private renderHeight = 576;
  public activePolyTarget: PolyTarget = 'high_poly';

  public normalizePolyTarget(raw?: unknown): PolyTarget {
    if (raw === 'low_poly' || raw === 'game_optimized' || raw === 'high_poly') return raw;
    return 'high_poly';
  }

  public setPolyTarget(raw?: unknown): PolyTargetConfig {
    this.activePolyTarget = this.normalizePolyTarget(raw);
    setActiveMaterialPolyTarget(this.activePolyTarget);
    return this.getPolyTargetConfig();
  }

  public getPolyTargetConfig(): PolyTargetConfig {
    switch (this.activePolyTarget) {
      case 'low_poly':
        return {
          target: 'low_poly',
          segmentScale: 0.32,
          texSize: 128,
          flatShadingDefault: true,
          idealTriMin: 250,
          idealTriMax: 4500,
          minDetailScore: 55,
          defaultAnimFps: 24
        };
      case 'game_optimized':
        return {
          target: 'game_optimized',
          segmentScale: 0.58,
          texSize: 256,
          flatShadingDefault: false,
          idealTriMin: 1800,
          idealTriMax: 22000,
          minDetailScore: 64,
          defaultAnimFps: 30
        };
      default:
        return {
          target: 'high_poly',
          segmentScale: 1.0,
          texSize: 512,
          flatShadingDefault: false,
          idealTriMin: 12000,
          idealTriMax: 120000,
          minDetailScore: 76,
          defaultAnimFps: 24
        };
    }
  }

  constructor(canvas: HTMLCanvasElement) {
    this.canvas = canvas;
    this.renderer = createStudioRenderer(canvas, true);
    this.renderer.setSize(this.renderWidth, this.renderHeight, false);
    this.caps = probeWebGLCapabilities(this.renderer);

    this.scene = new THREE.Scene();
    this.camera = new THREE.PerspectiveCamera(45, this.renderWidth / this.renderHeight, 0.05, 5000);
    this.camera.position.set(4, 3, 5);

    this.env = new EnvironmentController(this.renderer, this.scene, this.camera, this.caps);
    this.water = new WaterSystem(this.renderer, this.scene, this.caps);
    this.camAnim = new CameraAndAnimationController(this.camera, canvas, this.scene);
    this.pathTracer = new PathTracerPass(this.renderer);
    this.physics = new PhysicsWorld();
    this.vfx = new VfxEmitterManager(this.scene);

    // Pre-warm Manifold WASM status lazily
    void getManifold()
      .then(() => {
        this.caps.manifoldReady = true;
      })
      .catch(() => {});
  }

  getNode(name: string): THREE.Object3D | undefined {
    return this.nodes.get(name);
  }

  private registerSubtree(root: THREE.Object3D, preferredName?: string) {
    const cleanName = (preferredName || root.name || `part_${this.nodes.size}`).trim();
    root.name = cleanName;
    this.nodes.set(cleanName, root);
    let subIdx = 0;
    root.traverse((obj) => {
      if (obj === root) return;
      if (!obj.name) obj.name = `${cleanName}_sub_${subIdx++}`;
      if (!this.nodes.has(obj.name)) {
        this.nodes.set(obj.name, obj);
      }
    });
  }

  private applyTransform(obj: THREE.Object3D, spec: { position?: number[]; rotationDeg?: number[]; scale?: number[]; visible?: boolean }) {
    if (spec.position) obj.position.set(spec.position[0], spec.position[1], spec.position[2]);
    if (spec.rotationDeg) {
      obj.rotation.set(
        THREE.MathUtils.degToRad(spec.rotationDeg[0]),
        THREE.MathUtils.degToRad(spec.rotationDeg[1]),
        THREE.MathUtils.degToRad(spec.rotationDeg[2])
      );
    }
    if (spec.scale) obj.scale.set(spec.scale[0], spec.scale[1], spec.scale[2]);
    if (spec.visible !== undefined) obj.visible = spec.visible;
    obj.updateMatrixWorld(true);
  }

  async pushUndoSnapshot(label: string) {
    try {
      const exp = await exportSceneFormat(this.scene, 'glb', this.camAnim.getClips());
      this.undoStack.push({ label, sceneGlbBytes: exp.bytes });
      if (this.undoStack.length > 10) this.undoStack.shift();
    } catch {
      // Non-fatal
    }
  }

  async undo(): Promise<{ undone: boolean; label?: string }> {
    const entry = this.undoStack.pop();
    if (!entry) return { undone: false };
    await this.clearUserScene();
    const res = await importModelBytes('undo_snapshot.glb', entry.sceneGlbBytes);
    res.object.name = '__imported_undo_root';
    this.scene.add(res.object);
    res.object.traverse((obj) => {
      if (obj !== res.object && obj.name) {
        this.nodes.set(obj.name, obj);
      }
    });
    if (res.animations.length > 0) this.camAnim.setExternalClips(res.animations);
    return { undone: true, label: entry.label };
  }

  async clearUserScene() {
    this.camAnim.clearClips();
    this.camAnim.clearRail();
    this.physics.clear();
    this.vfx.clear();
    this.water.configure({ enabled: false }, this.env.getPrimarySunLight().position, this.env.getPrimarySunLight().color);
    this.env.setWaterActive(false);
    delete this.scene.userData.__annotations;
    const toRemove: THREE.Object3D[] = [];
    this.scene.traverse((obj) => {
      if (obj.parent === this.scene && !obj.name.startsWith('__studio_')) {
        if (
          !(obj as THREE.Light).isLight &&
          obj.type !== 'Sky'
        ) {
          toRemove.push(obj);
        }
      }
    });
    for (const obj of toRemove) {
      this.scene.remove(obj);
      obj.traverse((child) => {
        const m = child as THREE.Mesh;
        if (m.isMesh) {
          m.geometry?.dispose();
          if (Array.isArray(m.material)) m.material.forEach((mt) => mt.dispose());
          else m.material?.dispose();
        }
      });
    }
    this.nodes.clear();
  }

  async applyNodeOps(ops: NodeOpSpec[], saveUndo = true): Promise<{ applied: number; warnings: string[] }> {
    if (saveUndo && ops.length > 0 && this.nodes.size > 0) {
      await this.pushUndoSnapshot(`node_ops:${ops[0].action}`);
    }
    const warnings: string[] = [];
    let applied = 0;

    for (const op of ops) {
      try {
        const parentObj = op.parent ? this.nodes.get(op.parent) ?? this.scene : this.scene;

        if (op.action === 'create_group') {
          const grp = new THREE.Group();
          this.applyTransform(grp, op);
          parentObj.add(grp);
          this.registerSubtree(grp, op.name);
          applied++;
          continue;
        }

        if (
          op.action === 'create_primitive' ||
          op.action === 'create_rounded_box' ||
          op.action === 'create_nurbs_loft' ||
          op.action === 'create_loft' ||
          op.action === 'create_subd' ||
          op.action === 'create_lathe' ||
          op.action === 'create_extrude' ||
          op.action === 'create_tube'
        ) {
          const geo =
            op.action === 'create_primitive'
              ? buildPrimitiveGeometry(op)
              : buildCustomShapeGeometry(op);
          const mat = buildPBRMaterial(op.material);
          if (geo.getAttribute('color') && mat instanceof THREE.MeshStandardMaterial && op.material?.vertexColors !== false) {
            mat.vertexColors = true;
          }
          this.env.setupCsmMaterial(mat);
          const mesh = new THREE.Mesh(geo, mat);
          mesh.castShadow = op.castShadow ?? true;
          mesh.receiveShadow = op.receiveShadow ?? true;
          this.applyTransform(mesh, op);
          parentObj.add(mesh);
          this.registerSubtree(mesh, op.name);
          applied++;
          continue;
        }

        if (op.action === 'mirror_x') {
          const src = this.nodes.get(op.parent || op.name);
          if (!src) {
            warnings.push(`mirror_x skipped: source '${op.parent || op.name}' not found`);
            continue;
          }
          const mirrored = mirrorObjectX(src);
          if (op.position || op.rotationDeg || op.scale) {
            this.applyTransform(mirrored, op);
          }
          parentObj.add(mirrored);
          this.registerSubtree(mirrored, op.name);
          applied++;
          continue;
        }

        if (op.action === 'create_csg' && op.csg) {
          const objA = this.nodes.get(op.csg.targetA);
          const objB = this.nodes.get(op.csg.targetB);
          if (!objA || !objB) {
            warnings.push(`CSG skipped for '${op.name}': targetA or targetB not found`);
            continue;
          }
          const csgGeo = await runManifoldCsg(objA, objB, op.csg.operation);
          const mat = buildPBRMaterial(op.material ?? { preset: 'default' });
          this.env.setupCsmMaterial(mat);
          const mesh = new THREE.Mesh(csgGeo, mat);
          mesh.castShadow = op.castShadow ?? true;
          mesh.receiveShadow = op.receiveShadow ?? true;
          this.applyTransform(mesh, op);
          parentObj.add(mesh);
          this.registerSubtree(mesh, op.name);
          if (!op.csg.keepInputs) {
            objA.parent?.remove(objA);
            objB.parent?.remove(objB);
            this.nodes.delete(op.csg.targetA);
            this.nodes.delete(op.csg.targetB);
          }
          applied++;
          continue;
        }

        if (op.action === 'feral_edit' && op.feral) {
          const target = this.nodes.get(op.name);
          if (!target) {
            warnings.push(`feral_edit skipped: node '${op.name}' not found`);
            continue;
          }
          let edited = false;
          target.traverse((c) => {
            const m = c as THREE.Mesh;
            if (m.isMesh && m.geometry) {
              const r = applyFeralMeshOp(m, op.feral!);
              if (r.changed) edited = true;
            }
          });
          if (edited) applied++;
          continue;
        }

        if (op.action === 'transform') {
          const target = this.nodes.get(op.name);
          if (!target) {
            warnings.push(`transform skipped: '${op.name}' not found`);
            continue;
          }
          this.applyTransform(target, op);
          applied++;
          continue;
        }

        if (op.action === 'set_material' && op.material) {
          const target = this.nodes.get(op.name);
          if (!target) {
            warnings.push(`set_material skipped: '${op.name}' not found`);
            continue;
          }
          applyMaterialSpec(target, op.material);
          applied++;
          continue;
        }

        if (op.action === 'repair_mesh') {
          const target = this.nodes.get(op.name);
          if (!target) continue;
          const res = repairObjectTree(target);
          warnings.push(...res.notes);
          applied++;
          continue;
        }

        if (op.action === 'duplicate') {
          const src = this.nodes.get(op.parent || op.name);
          if (!src) continue;
          const clone = src.clone();
          this.applyTransform(clone, op);
          this.scene.add(clone);
          this.registerSubtree(clone, op.name);
          applied++;
          continue;
        }

        if (op.action === 'scatter' && op.scatter) {
          const src = this.nodes.get(op.parent || '');
          const srcMesh = (src as THREE.Mesh)?.isMesh
            ? (src as THREE.Mesh)
            : (() => {
                let found: THREE.Mesh | undefined;
                src?.traverse((c) => {
                  if (!found && (c as THREE.Mesh).isMesh) found = c as THREE.Mesh;
                });
                return found;
              })();
          if (!srcMesh) {
            warnings.push(`scatter skipped: parent source '${op.parent}' has no mesh`);
            continue;
          }
          const count = Math.max(1, Math.min(500, op.scatter.count));
          const area = op.scatter.areaSize ?? [10, 0, 10];
          const minS = op.scatter.minScale ?? 0.7;
          const maxS = op.scatter.maxScale ?? 1.3;
          let seed = (op.scatter.seed ?? 42) >>> 0;
          const rand = () => {
            seed = (seed * 1664525 + 1013904223) >>> 0;
            return seed / 4294967296;
          };
          const inst = new THREE.InstancedMesh(srcMesh.geometry, srcMesh.material, count);
          inst.castShadow = true;
          inst.receiveShadow = true;
          const dummy = new THREE.Object3D();
          for (let i = 0; i < count; i++) {
            const x = (rand() - 0.5) * area[0];
            const z = (rand() - 0.5) * area[2];
            const y = op.scatter.alignToWater
              ? this.water.sampleHeightAt(x, z)
              : (rand() - 0.5) * area[1];
            dummy.position.set(x, y, z);
            dummy.rotation.set(0, rand() * Math.PI * 2, 0);
            const s = minS + rand() * (maxS - minS);
            dummy.scale.setScalar(s);
            dummy.updateMatrix();
            inst.setMatrixAt(i, dummy.matrix);
          }
          inst.instanceMatrix.needsUpdate = true;
          this.scene.add(inst);
          this.registerSubtree(inst, op.name);
          applied++;
          continue;
        }

        if (op.action === 'delete') {
          const target = this.nodes.get(op.name);
          if (target) {
            target.parent?.remove(target);
            this.nodes.delete(op.name);
            applied++;
          }
          continue;
        }
      } catch (err) {
        warnings.push(`Op '${op.action}' on '${op.name}' failed: ${err instanceof Error ? err.message : String(err)}`);
      }
    }

    if (applied > 0) this.env.updateContactShadow();
    return { applied, warnings };
  }

  /**
   * Executes an AI-written Three.js + Manifold + feral-mesh builder script in a clean scoped context
   * so the AI can construct arbitrarily complex procedural architectures, gears, vehicles, characters,
   * foliage, and shaders in milliseconds!
   */
  async runBuilderScript(
    scriptSource: string,
    clearFirst = false,
    polyTargetRaw?: unknown
  ): Promise<{ createdNames: string[]; logs: string[]; spatial: SpatialReport }> {
    const targetCfg = polyTargetRaw !== undefined ? this.setPolyTarget(polyTargetRaw) : this.getPolyTargetConfig();
    if (clearFirst) {
      await this.clearUserScene();
    } else if (this.nodes.size > 0) {
      await this.pushUndoSnapshot('builder_script');
    }

    const manifold = await getManifold().catch(() => null);
    this.caps.manifoldReady = Boolean(manifold);
    const logs: string[] = [];
    const createdNames: string[] = [];

    const resolveMaterial = (
      specOrPreset: string | Parameters<typeof buildPBRMaterial>[0] = { preset: 'default' },
      color?: string
    ) => {
      if (typeof specOrPreset === 'string') {
        return buildPBRMaterial({
          preset: specOrPreset as Parameters<typeof buildPBRMaterial>[0]['preset'],
          ...(color ? { color } : {})
        });
      }
      return buildPBRMaterial(color ? { ...specOrPreset, color } : specOrPreset);
    };

    const studioHelper = {
      polyTarget: this.activePolyTarget,
      targetConfig: targetCfg,
      seg: (highPolySegs: number, minSegs = 4) =>
        Math.max(minSegs, Math.round(highPolySegs * targetCfg.segmentScale)),
      buildMaterial: buildPBRMaterial,
      material: resolveMaterial,
      getMaterial: resolveMaterial,
      roundedBox: createRoundedBox,
      box: (w = 1, h = 1, d = 1, r = 0.04, segs = 3) =>
        r > 0 ? createRoundedBox(w, h, d, r, segs) : new THREE.BoxGeometry(w, h, d),
      nurbsLoft: createNurbsLoft,
      loft: createMultiLoft,
      loftWatertight: createWatertightLoft,
      coonsPatch: createCoonsPatch,
      extrudeSpline: createExtrudeSpline,
      sweep: createSweepGeometry,
      subd: createSubdGeometry,
      taperedLathe: createTaperedLathe,
      simplify: simplifyGeometry,
      bevel: bevelGeometry,
      attach: attachToSocket,
      snapToSocket: attachToSocket,
      allowOpenShell: (objOrWrapper: THREE.Object3D | { group?: THREE.Object3D }, allow = true) => {
        const obj = unwrapObject3D(objOrWrapper);
        if (obj) obj.userData.allowOpenShell = allow;
        return objOrWrapper;
      },
      mergeGeos: safeMergeGeometries,
      bakeCavityAO,
      smartPoly: applySmartPoly,
      markSculpt: markSculptMethod,
      creasedNormals: (geo: THREE.BufferGeometry, deg = 38) =>
        toCreasedNormals(geo, THREE.MathUtils.degToRad(deg)),
      mesh: (geo: THREE.BufferGeometry, matSpec?: Parameters<typeof buildPBRMaterial>[0], name?: string) => {
        const hasVc = Boolean(geo.getAttribute('color')) && matSpec?.vertexColors !== false;
        const mat = buildPBRMaterial(hasVc ? { ...(matSpec ?? {}), vertexColors: true } : matSpec);
        const m = new THREE.Mesh(geo, mat);
        if (name) m.name = name;
        m.castShadow = true;
        m.receiveShadow = true;
        return m;
      },
      csgGeo: async (op: 'union' | 'difference' | 'subtract' | 'intersection' | 'intersect', a: THREE.Object3D, b: THREE.Object3D) => {
        const normOp = op === 'subtract' ? 'difference' : op === 'intersect' ? 'intersection' : op;
        return await runManifoldCsg(a, b, normOp);
      },
      csg: async (
        op: 'union' | 'difference' | 'subtract' | 'intersection' | 'intersect',
        a: THREE.Object3D,
        b: THREE.Object3D,
        matSpec?: Parameters<typeof buildPBRMaterial>[0],
        name?: string
      ) => {
        const normOp = op === 'subtract' ? 'difference' : op === 'intersect' ? 'intersection' : op;
        const geo = await runManifoldCsg(a, b, normOp);
        const firstMesh = (() => {
          let found: THREE.Mesh | undefined;
          a.traverse((o) => { if (!found && (o as THREE.Mesh).isMesh) found = o as THREE.Mesh; });
          return found;
        })();
        const mat = matSpec
          ? buildPBRMaterial(matSpec)
          : firstMesh?.material
            ? (Array.isArray(firstMesh.material) ? firstMesh.material[0].clone() : firstMesh.material.clone())
            : buildPBRMaterial({ preset: 'default' });
        const out = new THREE.Mesh(geo, mat);
        out.name = name ?? (a.name || 'csg_mesh');
        out.castShadow = true;
        out.receiveShadow = true;
        return out;
      },
      mirrorX: (objOrWrapper: THREE.Object3D | { group?: THREE.Object3D }) => {
        const obj = unwrapObject3D(objOrWrapper);
        if (!obj) throw new Error('mirrorX expected a THREE.Object3D or { group } wrapper');
        return mirrorObjectX(obj);
      },
      symmetrize: (objOrWrapper: THREE.Object3D | { group?: THREE.Object3D }, groupName?: string) => {
        const obj = unwrapObject3D(objOrWrapper);
        if (!obj) throw new Error('symmetrize expected a THREE.Object3D or { group } wrapper');
        const grp = new THREE.Group();
        if (groupName) grp.name = groupName;
        grp.add(obj, mirrorObjectX(obj));
        return grp;
      },
      radialArray: radialArrayObject,
      linearArray: linearArrayObject,
      seatOnGround: seatObjectOnGround,
      kit: ProceduralKit,
      sdf: SdfSculptor,
      sculpt: SculptBuilders,
      detail: DetailKit,
      tex: TextureKit,
      mat: {
        weathering: (objOrWrapper: THREE.Object3D | { group?: THREE.Object3D }, opts?: WeatheringOptions) => {
          const obj = unwrapObject3D(objOrWrapper);
          if (!obj) throw new Error('studio.mat.weathering expects a Mesh or Group');
          return applyWeathering(obj, opts);
        }
      },
      decal: async (targetOrWrapper: THREE.Object3D | { group?: THREE.Object3D }, opts: DecalOptions) => {
        const tgt = unwrapObject3D(targetOrWrapper) ?? this.scene;
        const decal = await projectDecal(tgt, opts);
        this.scene.add(decal);
        this.registerSubtree(decal, decal.name);
        createdNames.push(decal.name);
        return decal;
      },
      terrain: (opts?: TerrainOptions) => {
        const t = createTerrainMesh(opts);
        this.scene.add(t);
        this.registerSubtree(t, t.name);
        createdNames.push(t.name);
        return t;
      },
      instancedScatter: (opts: InstancedScatterOptions) => {
        const inst = createInstancedScatter(opts);
        this.scene.add(inst);
        this.registerSubtree(inst, inst.name);
        createdNames.push(inst.name);
        return inst;
      },
      anim: {
        preset: (
          targetOrName: string | THREE.Object3D | { group?: THREE.Object3D },
          preset: AnimPresetName,
          durationSec = 4.0,
          amplitude = 0.22
        ) => {
          const name = typeof targetOrName === 'string'
            ? targetOrName
            : (unwrapObject3D(targetOrName)?.name || '');
          if (!name) throw new Error('studio.anim.preset requires a named target node');
          const track = buildPresetAnimationTrack(name, preset, durationSec, amplitude);
          this.camAnim.compileKeyframeTracks([track], (n) => this.nodes.get(n));
          return track;
        },
        track: buildPresetAnimationTrack
      },
      ik: {
        solve: solveTwoBoneIK
      },
      vfx: (spec: VfxEmitterSpec) => this.vfx.addEmitter(spec),
      annotate: (
        targetOrPos: THREE.Object3D | { group?: THREE.Object3D } | [number, number, number],
        label: string,
        detail = ''
      ) => {
        const resolved = Array.isArray(targetOrPos)
          ? targetOrPos
          : (unwrapObject3D(targetOrPos) ?? [0, 1, 0] as [number, number, number]);
        return addHotspotAnnotation(this.scene, resolved, label, detail);
      },
      add: (objOrWrapper: THREE.Object3D | { group?: THREE.Object3D }, name?: string) => {
        const obj = unwrapObject3D(objOrWrapper);
        if (!obj) {
          throw new Error('studio.add() expected a THREE.Object3D or { group, sockets } wrapper.');
        }
        if (name) obj.name = name;
        obj.traverse((c) => {
          const m = c as THREE.Mesh;
          if (m.isMesh) {
            m.castShadow = true;
            m.receiveShadow = true;
            const hasVertexColor = Boolean(m.geometry?.getAttribute('color'));
            if (Array.isArray(m.material)) {
              m.material = m.material.map((mt) => {
                if (hasVertexColor && mt instanceof THREE.MeshStandardMaterial && !mt.vertexColors) {
                  const cloned = mt.clone();
                  cloned.vertexColors = true;
                  this.env.setupCsmMaterial(cloned);
                  return cloned;
                }
                this.env.setupCsmMaterial(mt);
                return mt;
              });
            } else if (m.material) {
              if (hasVertexColor && m.material instanceof THREE.MeshStandardMaterial && !m.material.vertexColors) {
                const cloned = m.material.clone();
                cloned.vertexColors = true;
                m.material = cloned;
              }
              this.env.setupCsmMaterial(m.material);
            }
          }
        });
        this.scene.add(obj);
        this.registerSubtree(obj, name);
        createdNames.push(obj.name);
        return obj;
      },
      get: (name: string) => this.nodes.get(name),
      log: (...args: unknown[]) => logs.push(args.map((a) => String(a)).join(' '))
    };

    const AsyncFunction = Object.getPrototypeOf(async function () {}).constructor as new (
      ...args: string[]
    ) => (...vals: unknown[]) => Promise<unknown>;

    const fn = new AsyncFunction(
      'THREE',
      'studio',
      'scene',
      'Manifold',
      'feral',
      `"use strict";\n${scriptSource}`
    );

    const feralApi = {
      fromObject3D,
      toBufferGeometry,
      extrudeFaces,
      bevelEdges,
      smoothMesh,
      repairMesh
    };

    await fn(THREE, studioHelper, this.scene, manifold, feralApi);
    this.scene.children.forEach((child) => {
      if (
        !child.name.startsWith('__studio_') &&
        !(child as THREE.Light).isLight &&
        child.type !== 'Sky' &&
        !this.nodes.has(child.name)
      ) {
        this.registerSubtree(child, child.name || undefined);
        createdNames.push(child.name);
      }
    });
    this.camAnim.setCamera({ fitScene: true });
    this.env.updateContactShadow();
    const spatial = runSpatialGates(this.scene, this.activePolyTarget);
    return { createdNames, logs, spatial };
  }

  /**
   * Fast incremental patching (<30ms) without re-executing build scripts or regenerating textures.
   */
  public patchParts(
    patches: PatchOpSpec[],
    autoFix?: AutoFixOptions
  ): { patched: string[]; missing: string[]; autoFixNotes: string[]; spatial: SpatialReport } {
    const patched: string[] = [];
    const missing: string[] = [];

    const applyPatchToNode = (obj: THREE.Object3D, p: PatchOpSpec) => {
      if (p.position) obj.position.set(p.position[0], p.position[1], p.position[2]);
      if (p.translate) obj.position.add(new THREE.Vector3(p.translate[0], p.translate[1], p.translate[2]));
      if (p.rotationDeg) {
        obj.rotation.set(
          THREE.MathUtils.degToRad(p.rotationDeg[0]),
          THREE.MathUtils.degToRad(p.rotationDeg[1]),
          THREE.MathUtils.degToRad(p.rotationDeg[2])
        );
      }
      if (p.scale) obj.scale.set(p.scale[0], p.scale[1], p.scale[2]);
      if (p.visible !== undefined) obj.visible = p.visible;
      if (p.material) applyMaterialSpec(obj, p.material);
      obj.updateMatrixWorld(true);
    };

    for (const p of patches) {
      const node = this.nodes.get(p.target);
      if (!node) {
        missing.push(p.target);
        continue;
      }
      applyPatchToNode(node, p);
      patched.push(p.target);

      if (p.mirrorSync !== false && /(?:_L|_R|FL|FR|RL|RR)$/i.test(p.target)) {
        const mateName = p.target
          .replace(/_L$/, '__TMP__').replace(/_R$/, '_L').replace(/__TMP__$/, '_R')
          .replace(/FL$/, '__TMP__').replace(/FR$/, 'FL').replace(/__TMP__$/, 'FR')
          .replace(/RL$/, '__TMP__').replace(/RR$/, 'RL').replace(/__TMP__$/, 'RR');
        const mate = mateName !== p.target ? this.nodes.get(mateName) : undefined;
        if (mate) {
          applyPatchToNode(mate, {
            ...p,
            position: p.position ? [-p.position[0], p.position[1], p.position[2]] : undefined,
            translate: p.translate ? [-p.translate[0], p.translate[1], p.translate[2]] : undefined,
            rotationDeg: p.rotationDeg ? [p.rotationDeg[0], -p.rotationDeg[1], -p.rotationDeg[2]] : undefined
          });
          patched.push(mateName);
        }
      }
    }

    const autoFixNotes = autoFix ? this.applyAutoFixPipeline(autoFix) : [];
    this.env.updateContactShadow();
    return {
      patched: Array.from(new Set(patched)),
      missing,
      autoFixNotes,
      spatial: runSpatialGates(this.scene, this.activePolyTarget)
    };
  }

  /**
   * Automatic pre-present geometry hygiene & poly-budget guard.
   */
  public applyAutoFixPipeline(opts: AutoFixOptions = {}): string[] {
    const notes: string[] = [];
    const doDegenerate = opts.removeDegenerateTris !== false;
    const doCapHoles = Boolean(opts.capOpenBoundaryLoops);
    const doFixNormals = Boolean(opts.fixInvertedNormals);
    const meshes: THREE.Mesh[] = [];

    this.scene.traverse((obj) => {
      if (obj.name.startsWith('__studio_')) return;
      const m = obj as THREE.Mesh;
      if (!m.isMesh || !m.geometry || !m.visible) return;
      meshes.push(m);

      if (doCapHoles || doFixNormals) {
        const allowOpen = Boolean(m.userData?.allowOpenShell);
        const rep = repairBufferGeometry(m.geometry, { capHoles: doCapHoles && !allowOpen });
        m.geometry.dispose();
        m.geometry = rep.geometry;
        if (rep.holesMended > 0 || rep.flippedFaces > 0 || rep.removedDegenerate > 0) {
          notes.push(`${m.name || 'mesh'}: deg=-${rep.removedDegenerate}, holes=+${rep.holesMended}, flipped=${rep.flippedFaces}`);
        }
      } else if (doDegenerate) {
        const { geo, removed } = stripDegenerateTriangles(m.geometry);
        if (removed > 0) {
          m.geometry.dispose();
          m.geometry = geo;
          notes.push(`${m.name || 'mesh'}: stripped ${removed} degenerate tris`);
        }
      }
    });

    if (opts.seatRootOnGroundY !== undefined && opts.seatRootOnGroundY !== false) {
      const targetY = typeof opts.seatRootOnGroundY === 'number' ? opts.seatRootOnGroundY : 0;
      const box = this.camAnim.computeUserSceneBounds();
      if (!box.isEmpty() && Math.abs(box.min.y - targetY) > 1e-3) {
        const shiftY = targetY - box.min.y;
        this.scene.children.forEach((child) => {
          if (!child.name.startsWith('__studio_') && !(child as THREE.Light).isLight && child.type !== 'Sky') {
            child.position.y += shiftY;
            child.updateMatrixWorld(true);
          }
        });
        notes.push(`Seated scene onto ground Y=${targetY} (shiftY=${shiftY.toFixed(3)}m)`);
      }
    }

    if (opts.decimateIfOverBudget !== false) {
      const budgetMax = this.activePolyTarget === 'low_poly' ? 18_000 : this.activePolyTarget === 'game_optimized' ? 65_000 : 250_000;
      let totalTris = 0;
      const counts = meshes.map((m) => {
        const p = m.geometry.getAttribute('position');
        const tris = m.geometry.index ? Math.floor(m.geometry.index.count / 3) : p ? Math.floor(p.count / 3) : 0;
        totalTris += tris;
        return { m, tris };
      });
      if (totalTris > budgetMax && counts.length > 0) {
        const ratio = Math.max(0.25, Math.min(0.85, (budgetMax * 0.9) / totalTris));
        counts
          .sort((a, b) => b.tris - a.tris)
          .slice(0, 6)
          .forEach(({ m, tris }) => {
            if (tris < 200) return;
            const simplified = simplifyGeometry(m.geometry, ratio, 48);
            if (simplified !== m.geometry) {
              m.geometry.dispose();
              m.geometry = simplified;
              notes.push(`Decimated ${m.name || 'mesh'} from ${tris} tris (ratio=${ratio.toFixed(2)})`);
            }
          });
      }
    }
    return notes;
  }

  private prepareInspectionVisuals(mode: 'wireframe' | 'clay' | 'pbr', spatial?: SpatialReport): () => void {
    if (mode === 'pbr') return () => {};
    // Fast unlit MatCap clay shader skips shadow maps/PBR IBL work for crisp 2-3x faster Stage 1 captures
    const clayMat = new THREE.MeshMatcapMaterial({ color: '#d4dae3' });
    const wireMat = new THREE.MeshBasicMaterial({ color: '#38bdf8', wireframe: true });
    const collisionWireMat = new THREE.MeshBasicMaterial({ color: '#ef4444', wireframe: true, depthTest: false, transparent: true, opacity: 0.72 });
    const floatWireMat = new THREE.MeshBasicMaterial({ color: '#f59e0b', wireframe: true, depthTest: false, transparent: true, opacity: 0.72 });
    const edgeMat = new THREE.LineBasicMaterial({ color: '#1e293b', transparent: true, opacity: 0.42 });
    const prevMaterials = new Map<THREE.Mesh, THREE.Material | THREE.Material[]>();
    const tempEdges: Array<{ parent: THREE.Object3D; line: THREE.Object3D; geo: THREE.BufferGeometry }> = [];
    const hiddenHelpers: Array<{ obj: THREE.Object3D; visible: boolean }> = [];

    const badCollisionNames = new Set<string>();
    const badFloatNames = new Set<string>(spatial?.floatingParts ?? []);
    spatial?.interpenetrations?.forEach((p) => {
      if (p.severity === 'severe') {
        badCollisionNames.add(p.partA);
        badCollisionNames.add(p.partB);
      }
    });

    const isStudioHelper = (obj: THREE.Object3D): boolean => {
      for (let p: THREE.Object3D | null = obj; p; p = p.parent) {
        if (p.name.startsWith('__studio_')) return true;
      }
      return false;
    };

    if (mode === 'wireframe') {
      for (const child of this.scene.children) {
        if (child.name === '__studio_contact_shadow' || child.name === '__studio_showroom_stage') {
          hiddenHelpers.push({ obj: child, visible: child.visible });
          child.visible = false;
        }
      }
    }

    this.scene.traverse((o) => {
      const m = o as THREE.Mesh;
      if (!m.isMesh || isStudioHelper(m)) return;
      prevMaterials.set(m, m.material);
      if (mode === 'clay' && badCollisionNames.has(m.name)) {
        m.material = collisionWireMat;
      } else if (mode === 'clay' && badFloatNames.has(m.name)) {
        m.material = floatWireMat;
      } else {
        m.material = mode === 'clay' ? clayMat : wireMat;
      }
      if (mode === 'clay' && m.geometry) {
        const edgeGeo = new THREE.EdgesGeometry(m.geometry, 28);
        const line = new THREE.LineSegments(edgeGeo, edgeMat);
        line.name = '__studio_temp_crease';
        m.add(line);
        tempEdges.push({ parent: m, line, geo: edgeGeo });
      }
    });

    return () => {
      for (const item of tempEdges) {
        item.parent.remove(item.line);
        item.geo.dispose();
      }
      for (const [m, mat] of prevMaterials.entries()) {
        m.material = mat;
      }
      for (const h of hiddenHelpers) {
        h.obj.visible = h.visible;
      }
      clayMat.dispose();
      wireMat.dispose();
      collisionWireMat.dispose();
      floatWireMat.dispose();
      edgeMat.dispose();
    };
  }

  /**
   * Captures Stage 1 ("Bina render kiya") multi-angle inspection PNG (Wireframe or Clay) + SpatialReport
   */
  async captureMultiAngleContactSheet(mode: 'wireframe' | 'clay' | 'pbr', width = 1024, height = 768): Promise<{
    pngBase64: string;
    spatial: SpatialReport;
  }> {
    await this.env.ensureEnvironmentReady();
    const spatial = runSpatialGates(this.scene, this.activePolyTarget);
    const halfW = Math.floor(width / 2);
    const halfH = Math.floor(height / 2);
    this.renderer.setSize(halfW, halfH, false);
    this.camera.aspect = halfW / halfH;
    this.camera.updateProjectionMatrix();

    const sheet = document.createElement('canvas');
    sheet.width = width;
    sheet.height = height;
    const ctx = sheet.getContext('2d')!;
    ctx.fillStyle = '#0f172a';
    ctx.fillRect(0, 0, width, height);

    const restoreVisuals = this.prepareInspectionVisuals(mode, spatial);
    const savedPos = this.camera.position.clone();
    const savedTgt = this.camAnim.controls.getTarget(new THREE.Vector3());

    try {
      INSPECTION_VIEWS.forEach((v, idx) => {
        this.camAnim.frameAnglePreset(v.azDeg, v.elDeg, 1.85);
        this.env.render(halfW, halfH, mode === 'pbr');
        const col = idx % 2;
        const row = Math.floor(idx / 2);
        ctx.drawImage(this.canvas, col * halfW, row * halfH, halfW, halfH);

        // Crisp subtle quadrant label for vision model accuracy
        ctx.fillStyle = 'rgba(15, 23, 42, 0.75)';
        ctx.fillRect(col * halfW + 10, row * halfH + 10, 118, 24);
        ctx.fillStyle = '#f8fafc';
        ctx.font = 'bold 12px sans-serif';
        ctx.fillText(v.name.toUpperCase(), col * halfW + 18, row * halfH + 26);
      });
    } finally {
      restoreVisuals();
      this.camAnim.controls.setLookAt(savedPos.x, savedPos.y, savedPos.z, savedTgt.x, savedTgt.y, savedTgt.z, false);
      this.camAnim.controls.update(1);
    }

    const dataUrl = sheet.toDataURL('image/png');
    return {
      pngBase64: dataUrl.replace(/^data:image\/png;base64,/, ''),
      spatial
    };
  }

  async captureSingleView(mode: 'pbr' | 'clay' | 'wireframe', width = 1024, height = 768, fitMarginScale?: number): Promise<string> {
    await this.env.ensureEnvironmentReady();
    this.renderer.setSize(width, height, false);
    this.camera.aspect = width / height;
    this.camera.updateProjectionMatrix();

    const spatial = mode === 'pbr' ? undefined : runSpatialGates(this.scene, this.activePolyTarget);
    const restoreVisuals = this.prepareInspectionVisuals(mode, spatial);
    const savedPos = this.camera.position.clone();
    const savedTgt = this.camAnim.controls.getTarget(new THREE.Vector3());

    try {
      if (fitMarginScale && fitMarginScale > 0) {
        this.camAnim.frameAnglePreset(36, 20, fitMarginScale);
      } else if (this.camAnim.computeUserSceneBounds().isEmpty() === false) {
        this.env.updateContactShadow();
      }
      this.env.render(width, height, mode === 'pbr');
      return this.canvas.toDataURL('image/png').replace(/^data:image\/png;base64,/, '');
    } finally {
      restoreVisuals();
      if (fitMarginScale && fitMarginScale > 0) {
        this.camAnim.controls.setLookAt(savedPos.x, savedPos.y, savedPos.z, savedTgt.x, savedTgt.y, savedTgt.z, false);
        this.camAnim.controls.update(1);
      }
    }
  }

  /**
   * Renders a 2x2 Keyframe Pose Contact Strip for animation/physics inspection!
   */
  async captureAnimationPoseStrip(durationSec: number, width = 1024, height = 768): Promise<string> {
    const dur = Math.max(0.2, durationSec);
    const halfW = Math.floor(width / 2);
    const halfH = Math.floor(height / 2);
    this.renderer.setSize(halfW, halfH, false);
    this.camera.aspect = halfW / halfH;
    this.camera.updateProjectionMatrix();

    const sheet = document.createElement('canvas');
    sheet.width = width;
    sheet.height = height;
    const ctx = sheet.getContext('2d')!;
    const fracs = [0, 0.33, 0.67, 1.0];

    for (let i = 0; i < fracs.length; i++) {
      const t = fracs[i] * dur;
      this.camAnim.seekToTime(t, (n) => this.nodes.get(n));
      this.vfx.stepAll(t);
      if (this.water.isEnabled()) {
        this.water.step(i === 0 ? 0.016 : dur * 0.33, this.camera, this.env.getPrimarySunLight().position);
      }
      this.env.render(halfW, halfH, true);
      const col = i % 2;
      const row = Math.floor(i / 2);
      ctx.drawImage(this.canvas, col * halfW, row * halfH, halfW, halfH);

      ctx.fillStyle = 'rgba(15, 23, 42, 0.78)';
      ctx.fillRect(col * halfW + 10, row * halfH + 10, 88, 24);
      ctx.fillStyle = '#f8fafc';
      ctx.font = 'bold 12px sans-serif';
      ctx.fillText(`T=${t.toFixed(2)}s`, col * halfW + 18, row * halfH + 26);
    }
    return sheet.toDataURL('image/png').replace(/^data:image\/png;base64,/, '');
  }

  async renderPathTracedView(opts: PathTraceOptions & { width?: number; height?: number }) {
    await this.env.ensureEnvironmentReady();
    const w = opts.width ?? 768;
    const h = opts.height ?? 576;
    this.renderer.setSize(w, h, false);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();

    const canvasHook = this.canvas as unknown as { __studioPlusPngBase64?: string };
    canvasHook.__studioPlusPngBase64 = undefined;
    const res = await this.pathTracer.renderProgressive(this.scene, this.camera, opts);
    if (res.fallbackUsed) {
      this.env.render(w, h, false);
    }
    const pngBase64 = canvasHook.__studioPlusPngBase64
      ?? this.canvas.toDataURL('image/png').replace(/^data:image\/png;base64,/, '');
    canvasHook.__studioPlusPngBase64 = undefined;
    return { ...res, pngBase64 };
  }

  async renderAnimationVideo(opts: {
    durationSec?: number;
    fps?: number;
    width?: number;
    height?: number;
  }) {
    const w = Math.max(320, Math.min(1280, opts.width ?? 720));
    const h = Math.max(240, Math.min(1280, opts.height ?? 720));
    const fps = Math.max(12, Math.min(60, opts.fps ?? 24));
    const durationSec = Math.max(0.5, Math.min(20, opts.durationSec ?? (this.camAnim.getDuration() || 4.0)));

    this.renderer.setSize(w, h, false);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();

    const videoOut = await renderDeterministicVideo({
      canvas: this.canvas,
      durationSec,
      fps,
      renderFrame: (timeSec, dt) => {
        this.camAnim.seekToTime(timeSec, (n) => this.nodes.get(n));
        this.vfx.stepAll(timeSec);
        if (this.water.isEnabled()) {
          this.water.step(dt, this.camera, this.env.getPrimarySunLight().position);
        }
        this.env.render(w, h, true);
      }
    });

    return {
      videoBase64: uint8ArrayToBase64(videoOut.bytes),
      mimeType: videoOut.mimeType,
      extension: videoOut.extension,
      encoder: videoOut.encoder,
      sizeBytes: videoOut.bytes.length,
      durationSec,
      fps
    };
  }

  async exportScene(format: string, modelStem = 'model') {
    const res = await exportSceneFormat(this.scene, format, this.camAnim.getClips(), modelStem);
    const ext = format.toLowerCase().replace(/^\./, '');
    const printCheck = (ext === 'stl' || ext === '3mf') ? analyzePrintability(this.scene) : undefined;
    return {
      dataBase64: uint8ArrayToBase64(res.bytes),
      mimeType: res.mimeType,
      extension: res.extension,
      sizeBytes: res.bytes.length,
      ...(res.mtlText ? { mtlText: res.mtlText } : {}),
      ...(printCheck ? { printCheck } : {})
    };
  }

  async importModel(fileName: string, dataBase64: string, clearFirst = true, mtlText?: string) {
    const bytes = base64ToUint8Array(dataBase64);
    return this.importRawBytes(fileName, bytes, clearFirst, mtlText);
  }

  async importModelUrl(fileName: string, url: string, clearFirst = true) {
    const resp = await fetch(url);
    if (!resp.ok) {
      throw new Error(`HTTP ${resp.status} loading ${fileName}`);
    }
    const buf = await resp.arrayBuffer();
    return this.importRawBytes(fileName, new Uint8Array(buf), clearFirst);
  }

  private async importRawBytes(fileName: string, bytes: Uint8Array, clearFirst = true, mtlText?: string) {
    if (clearFirst) await this.clearUserScene();
    else if (this.nodes.size > 0) await this.pushUndoSnapshot(`import:${fileName}`);

    const loaded = await importModelBytes(fileName, bytes, mtlText);
    loaded.object.name = fileName.replace(/\.[^.]+$/, '') || 'imported_model';
    this.scene.add(loaded.object);
    this.registerSubtree(loaded.object, loaded.object.name);
    if (loaded.animations.length > 0) {
      this.camAnim.setExternalClips(loaded.animations);
    }
    this.camAnim.setCamera({ fitScene: true });
    this.env.updateContactShadow();
    return {
      importer: loaded.importer,
      animations: loaded.animations.length,
      spatial: runSpatialGates(this.scene, this.activePolyTarget)
    };
  }

  trimGpuCaches() {
    this.env.trimTemporaryCaches();
  }

  async configureWater(spec: WaterSpec) {
    this.water.configure(spec, this.env.getPrimarySunLight().position, this.env.getPrimarySunLight().color);
    this.env.updateContactShadow(undefined, this.water.isEnabled());
  }

  async configureEnvironment(spec: EnvironmentSpec) {
    await this.env.applyEnvironment(spec);
    this.env.updateContactShadow(undefined, this.water.isEnabled());
  }

  configureCamera(spec: CameraSpec) {
    if (spec.dof) this.env.setDof(spec.dof);
    this.camAnim.setCamera(spec, (n) => this.nodes.get(n));
  }

  configureAnimation(tracks?: AnimationTrackSpec[], cameraRail?: CameraRailSpec) {
    let summary = { clipCount: 0, duration: this.camAnim.getDuration() };
    if (tracks && tracks.length > 0) {
      summary = this.camAnim.compileKeyframeTracks(tracks, (n) => this.nodes.get(n));
    }
    if (cameraRail) {
      this.camAnim.setCameraRail(cameraRail);
      summary.duration = Math.max(summary.duration, cameraRail.duration);
    }
    return summary;
  }

  async configurePhysicsAndBake(opts: {
    gravity?: [number, number, number];
    bodies: PhysicsBodySpec[];
    constraints?: PhysicsConstraintSpec[];
    durationSec?: number;
    fps?: number;
  }) {
    await this.physics.ensureInitialized(opts.gravity ?? [0, -9.81, 0]);
    this.caps.joltReady = true;
    for (const b of opts.bodies) {
      const node = this.nodes.get(b.nodeName);
      if (!node) throw new Error(`Physics body node '${b.nodeName}' does not exist in scene`);
      this.physics.addBody(b, node);
    }
    for (const c of opts.constraints ?? []) {
      this.physics.addConstraint(c);
    }
    const simRes = this.physics.simulateAndBake(opts.durationSec ?? 3.0, opts.fps ?? 30, this.water);
    if (simRes.clips.length > 0) {
      this.camAnim.setExternalClips(simRes.clips);
    }
    return {
      steps: simRes.steps,
      durationSec: simRes.durationSec,
      finalStates: simRes.finalStates
    };
  }
}
