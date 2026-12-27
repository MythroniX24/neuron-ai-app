import * as THREE from 'three';
import type { PhysicsBodySpec, PhysicsConstraintSpec } from '../types/studio';
import type { WaterSystem } from './WaterSystem';

type JoltModule = typeof import('jolt-physics/wasm-compat').default extends () => Promise<infer R> ? R : never;

let joltPromise: Promise<JoltModule> | null = null;

async function getJolt(): Promise<JoltModule> {
  if (!joltPromise) {
    const mod = await import('jolt-physics/wasm-compat');
    const initFn = mod.default;
    joltPromise = initFn();
  }
  return joltPromise;
}

const LAYER_NON_MOVING = 0;
const LAYER_MOVING = 1;
const NUM_OBJECT_LAYERS = 2;

export class PhysicsWorld {
  private jolt: JoltModule | null = null;
  private joltInterface: InstanceType<JoltModule['JoltInterface']> | null = null;
  private physicsSystem: ReturnType<InstanceType<JoltModule['JoltInterface']>['GetPhysicsSystem']> | null = null;
  private bodyInterface: ReturnType<ReturnType<InstanceType<JoltModule['JoltInterface']>['GetPhysicsSystem']>['GetBodyInterface']> | null = null;

  private bodies = new Map<
    string,
    {
      bodyId: InstanceType<JoltModule['BodyID']>;
      node: THREE.Object3D;
      spec: PhysicsBodySpec;
    }
  >();
  private gravity: [number, number, number] = [0, -9.81, 0];

  isInitialized(): boolean {
    return this.joltInterface !== null;
  }

  async ensureInitialized(gravity: [number, number, number] = [0, -9.81, 0]) {
    this.gravity = gravity;
    if (this.joltInterface && this.jolt) {
      const gVec = new this.jolt.Vec3(gravity[0], gravity[1], gravity[2]);
      this.physicsSystem?.SetGravity(gVec);
      this.jolt.destroy(gVec);
      return;
    }

    const Jolt = await getJolt();
    this.jolt = Jolt;

    const settings = new Jolt.JoltSettings();
    settings.mMaxBodies = 1024;
    settings.mMaxBodyPairs = 2048;
    settings.mMaxContactConstraints = 1024;

    const objectFilter = new Jolt.ObjectLayerPairFilterTable(NUM_OBJECT_LAYERS);
    objectFilter.EnableCollision(LAYER_NON_MOVING, LAYER_MOVING);
    objectFilter.EnableCollision(LAYER_MOVING, LAYER_MOVING);

    const BP_NON_MOVING = new Jolt.BroadPhaseLayer(0);
    const BP_MOVING = new Jolt.BroadPhaseLayer(1);
    const bpInterface = new Jolt.BroadPhaseLayerInterfaceTable(NUM_OBJECT_LAYERS, 2);
    bpInterface.MapObjectToBroadPhaseLayer(LAYER_NON_MOVING, BP_NON_MOVING);
    bpInterface.MapObjectToBroadPhaseLayer(LAYER_MOVING, BP_MOVING);

    settings.mObjectLayerPairFilter = objectFilter;
    settings.mBroadPhaseLayerInterface = bpInterface;
    settings.mObjectVsBroadPhaseLayerFilter = new Jolt.ObjectVsBroadPhaseLayerFilterTable(
      bpInterface,
      2,
      objectFilter,
      NUM_OBJECT_LAYERS
    );

    this.joltInterface = new Jolt.JoltInterface(settings);
    Jolt.destroy(BP_NON_MOVING);
    Jolt.destroy(BP_MOVING);
    Jolt.destroy(settings);

    this.physicsSystem = this.joltInterface.GetPhysicsSystem();
    this.bodyInterface = this.physicsSystem.GetBodyInterface();
    const gVec = new Jolt.Vec3(gravity[0], gravity[1], gravity[2]);
    this.physicsSystem.SetGravity(gVec);
    Jolt.destroy(gVec);
  }

  addBody(spec: PhysicsBodySpec, node: THREE.Object3D) {
    if (!this.jolt || !this.bodyInterface) {
      throw new Error('PhysicsWorld not initialized before addBody');
    }
    const Jolt = this.jolt;
    node.updateMatrixWorld(true);

    // Replace existing body if re-configured
    const existing = this.bodies.get(spec.nodeName);
    if (existing) {
      this.bodyInterface.RemoveBody(existing.bodyId);
      this.bodyInterface.DestroyBody(existing.bodyId);
      this.bodies.delete(spec.nodeName);
    }

    const box = new THREE.Box3().setFromObject(node);
    const size = box.isEmpty() ? new THREE.Vector3(1, 1, 1) : box.getSize(new THREE.Vector3());
    const worldPos = new THREE.Vector3();
    const worldQuat = new THREE.Quaternion();
    const worldScale = new THREE.Vector3();
    node.matrixWorld.decompose(worldPos, worldQuat, worldScale);

    const half = new THREE.Vector3(
      Math.max(0.03, size.x * 0.5),
      Math.max(0.03, size.y * 0.5),
      Math.max(0.03, size.z * 0.5)
    );

    let shapeSettings: InstanceType<JoltModule['ShapeSettings']>;
    if (spec.shape === 'ground_plane') {
      const planeSize = new Jolt.Vec3(Math.max(50, half.x), 0.25, Math.max(50, half.z));
      shapeSettings = new Jolt.BoxShapeSettings(planeSize, 0.02);
      Jolt.destroy(planeSize);
    } else if (spec.shape === 'sphere') {
      shapeSettings = new Jolt.SphereShapeSettings(Math.max(half.x, half.y, half.z));
    } else if (spec.shape === 'capsule') {
      const r = Math.max(half.x, half.z);
      const hh = Math.max(0.05, half.y - r);
      shapeSettings = new Jolt.CapsuleShapeSettings(hh, r);
    } else if (spec.shape === 'cylinder') {
      shapeSettings = new Jolt.CylinderShapeSettings(half.y, Math.max(half.x, half.z), 0.02);
    } else if (spec.shape === 'mesh_convex') {
      const hull = new Jolt.ConvexHullShapeSettings();
      const pt = new Jolt.Vec3(0, 0, 0);
      node.traverse((obj) => {
        const m = obj as THREE.Mesh;
        if (!m.isMesh || !m.geometry) return;
        const posAttr = m.geometry.getAttribute('position');
        if (!posAttr) return;
        const step = Math.max(1, Math.floor(posAttr.count / 96));
        const v = new THREE.Vector3();
        for (let i = 0; i < posAttr.count; i += step) {
          v.fromBufferAttribute(posAttr, i).applyMatrix4(m.matrixWorld).sub(worldPos);
          pt.Set(v.x, v.y, v.z);
          hull.mPoints.push_back(pt);
        }
      });
      Jolt.destroy(pt);
      shapeSettings = hull;
    } else {
      const boxHalf = new Jolt.Vec3(half.x, half.y, half.z);
      shapeSettings = new Jolt.BoxShapeSettings(boxHalf, 0.02);
      Jolt.destroy(boxHalf);
    }

    const shapeRes = shapeSettings.Create();
    const shape = shapeRes.Get();
    Jolt.destroy(shapeSettings);

    const motionType =
      spec.motionType === 'static'
        ? Jolt.EMotionType_Static
        : spec.motionType === 'kinematic'
          ? Jolt.EMotionType_Kinematic
          : Jolt.EMotionType_Dynamic;
    const layer = spec.motionType === 'static' ? LAYER_NON_MOVING : LAYER_MOVING;

    const posJ = new Jolt.RVec3(worldPos.x, worldPos.y, worldPos.z);
    const quatJ = new Jolt.Quat(worldQuat.x, worldQuat.y, worldQuat.z, worldQuat.w);
    const bcs = new Jolt.BodyCreationSettings(shape, posJ, quatJ, motionType, layer);
    Jolt.destroy(posJ);
    Jolt.destroy(quatJ);

    bcs.mRestitution = spec.restitution ?? 0.35;
    bcs.mFriction = spec.friction ?? 0.55;
    bcs.mLinearDamping = spec.linearDamping ?? 0.05;
    bcs.mAngularDamping = spec.angularDamping ?? 0.08;
    if (spec.mass && spec.motionType === 'dynamic') {
      bcs.mOverrideMassProperties = Jolt.EOverrideMassProperties_CalculateInertia;
      bcs.mMassPropertiesOverride.mMass = spec.mass;
    }

    const body = this.bodyInterface.CreateBody(bcs);
    Jolt.destroy(bcs);

    const bodyId = body.GetID();
    const act =
      spec.motionType === 'static' ? Jolt.EActivation_DontActivate : Jolt.EActivation_Activate;
    this.bodyInterface.AddBody(bodyId, act);

    if (spec.initialVelocity && spec.motionType === 'dynamic') {
      const vJ = new Jolt.Vec3(spec.initialVelocity[0], spec.initialVelocity[1], spec.initialVelocity[2]);
      this.bodyInterface.SetLinearVelocity(bodyId, vJ);
      Jolt.destroy(vJ);
    }

    this.bodies.set(spec.nodeName, { bodyId, node, spec });
  }

  addConstraint(spec: PhysicsConstraintSpec) {
    if (!this.jolt || !this.bodyInterface) throw new Error('PhysicsWorld not initialized');
    const entryA = this.bodies.get(spec.bodyA);
    const entryB = this.bodies.get(spec.bodyB);
    if (!entryA || !entryB) {
      throw new Error(`Missing physics body for constraint (${spec.bodyA} -> ${spec.bodyB})`);
    }
    const Jolt = this.jolt;
    let cSettings: InstanceType<JoltModule['TwoBodyConstraintSettings']>;
    const pivotA = spec.pivotA ?? [0, 0, 0];
    const pivotB = spec.pivotB ?? [0, 0, 0];
    const axis = spec.axis ?? [0, 1, 0];

    if (spec.type === 'hinge') {
      const hs = new Jolt.HingeConstraintSettings();
      hs.mSpace = Jolt.EConstraintSpace_LocalToBodyCOM;
      hs.mPoint1.Set(pivotA[0], pivotA[1], pivotA[2]);
      hs.mPoint2.Set(pivotB[0], pivotB[1], pivotB[2]);
      hs.mHingeAxis1.Set(axis[0], axis[1], axis[2]);
      hs.mHingeAxis2.Set(axis[0], axis[1], axis[2]);
      if (spec.minLimit !== undefined && spec.maxLimit !== undefined) {
        hs.mLimitsMin = spec.minLimit;
        hs.mLimitsMax = spec.maxLimit;
      }
      cSettings = hs;
    } else if (spec.type === 'slider') {
      const ss = new Jolt.SliderConstraintSettings();
      ss.mSpace = Jolt.EConstraintSpace_LocalToBodyCOM;
      ss.mPoint1.Set(pivotA[0], pivotA[1], pivotA[2]);
      ss.mPoint2.Set(pivotB[0], pivotB[1], pivotB[2]);
      const sAxis = new Jolt.Vec3(axis[0], axis[1], axis[2]);
      ss.set_mSliderAxis1(sAxis);
      ss.set_mSliderAxis2(sAxis);
      Jolt.destroy(sAxis);
      cSettings = ss;
    } else if (spec.type === 'distance') {
      const ds = new Jolt.DistanceConstraintSettings();
      ds.mSpace = Jolt.EConstraintSpace_LocalToBodyCOM;
      ds.mPoint1.Set(pivotA[0], pivotA[1], pivotA[2]);
      ds.mPoint2.Set(pivotB[0], pivotB[1], pivotB[2]);
      cSettings = ds;
    } else if (spec.type === 'point') {
      const ps = new Jolt.PointConstraintSettings();
      ps.mSpace = Jolt.EConstraintSpace_LocalToBodyCOM;
      ps.mPoint1.Set(pivotA[0], pivotA[1], pivotA[2]);
      ps.mPoint2.Set(pivotB[0], pivotB[1], pivotB[2]);
      cSettings = ps;
    } else {
      const fs = new Jolt.FixedConstraintSettings();
      fs.mSpace = Jolt.EConstraintSpace_LocalToBodyCOM;
      fs.mPoint1.Set(pivotA[0], pivotA[1], pivotA[2]);
      fs.mPoint2.Set(pivotB[0], pivotB[1], pivotB[2]);
      cSettings = fs;
    }

    const constraint = this.bodyInterface.CreateConstraint(cSettings, entryA.bodyId, entryB.bodyId);
    this.physicsSystem?.AddConstraint(constraint);
    Jolt.destroy(cSettings);
  }

  /**
   * Steps simulation for `durationSec`, applying Wave Buoyancy impulses when water is active,
   * updates node transforms, and bakes KeyframeTracks into THREE.AnimationClip for replay/export!
   */
  simulateAndBake(
    durationSec: number,
    fps: number,
    waterSystem?: WaterSystem
  ): {
    steps: number;
    durationSec: number;
    clips: THREE.AnimationClip[];
    finalStates: Array<{ node: string; position: [number, number, number] }>;
  } {
    if (!this.jolt || !this.joltInterface || !this.bodyInterface) {
      throw new Error('PhysicsWorld not initialized');
    }
    const Jolt = this.jolt;
    const hz = Math.max(24, Math.min(60, fps));
    const dt = 1 / hz;
    const totalSteps = Math.max(1, Math.round(durationSec * hz));

    const times: number[] = [];
    const posSamples = new Map<string, number[]>();
    const quatSamples = new Map<string, number[]>();
    for (const [name, entry] of this.bodies) {
      if (entry.spec.motionType !== 'static') {
        posSamples.set(name, []);
        quatSamples.set(name, []);
      }
    }

    const fluidVel = new Jolt.Vec3(0.4, 0, 0.15);
    const gravityVec = new Jolt.Vec3(this.gravity[0], this.gravity[1], this.gravity[2]);
    const surfNorm = new Jolt.Vec3(0, 1, 0);

    for (let s = 0; s <= totalSteps; s++) {
      const t = Number((s * dt).toFixed(4));
      times.push(t);

      for (const [name, entry] of this.bodies) {
        if (entry.spec.motionType === 'static') continue;
        const pos = this.bodyInterface.GetPosition(entry.bodyId);
        const quat = this.bodyInterface.GetRotation(entry.bodyId);
        const px = pos.GetX(), py = pos.GetY(), pz = pos.GetZ();
        const qx = quat.GetX(), qy = quat.GetY(), qz = quat.GetZ(), qw = quat.GetW();

        entry.node.position.set(px, py, pz);
        entry.node.quaternion.set(qx, qy, qz, qw);
        entry.node.updateMatrixWorld(true);

        posSamples.get(name)?.push(px, py, pz);
        quatSamples.get(name)?.push(qx, qy, qz, qw);

        // Apply buoyant lift if water is enabled and body opts in
        if (s < totalSteps && entry.spec.buoyancy && waterSystem?.isEnabled()) {
          const waterY = waterSystem.sampleHeightAt(px, pz);
          const surfPos = new Jolt.RVec3(px, waterY, pz);
          this.bodyInterface.ApplyBuoyancyImpulse(
            entry.bodyId,
            surfPos,
            surfNorm,
            entry.spec.buoyancyStrength ?? 1.35,
            0.55,
            0.35,
            fluidVel,
            gravityVec,
            dt
          );
          Jolt.destroy(surfPos);
        }
      }

      if (s < totalSteps) {
        this.joltInterface.Step(dt, dt > 1 / 55 ? 2 : 1);
      }
    }

    Jolt.destroy(fluidVel);
    Jolt.destroy(gravityVec);
    Jolt.destroy(surfNorm);

    const keyTracks: THREE.KeyframeTrack[] = [];
    const finalStates: Array<{ node: string; position: [number, number, number] }> = [];
    for (const [name, entry] of this.bodies) {
      const pArr = posSamples.get(name);
      const qArr = quatSamples.get(name);
      if (pArr && qArr && pArr.length > 0) {
        keyTracks.push(new THREE.VectorKeyframeTrack(`${entry.node.name}.position`, times, pArr));
        keyTracks.push(new THREE.QuaternionKeyframeTrack(`${entry.node.name}.quaternion`, times, qArr));
        const n = pArr.length;
        finalStates.push({
          node: name,
          position: [
            Number(pArr[n - 3].toFixed(3)),
            Number(pArr[n - 2].toFixed(3)),
            Number(pArr[n - 1].toFixed(3))
          ]
        });
      }
    }

    const clip = new THREE.AnimationClip('physics_simulation', durationSec, keyTracks);
    return {
      steps: totalSteps,
      durationSec,
      clips: keyTracks.length > 0 ? [clip] : [],
      finalStates
    };
  }

  clear() {
    if (this.bodyInterface) {
      for (const [, entry] of this.bodies) {
        this.bodyInterface.RemoveBody(entry.bodyId);
        this.bodyInterface.DestroyBody(entry.bodyId);
      }
    }
    this.bodies.clear();
  }

  dispose() {
    this.clear();
    if (this.jolt && this.joltInterface) {
      this.jolt.destroy(this.joltInterface);
    }
    this.joltInterface = null;
    this.physicsSystem = null;
    this.bodyInterface = null;
  }
}
