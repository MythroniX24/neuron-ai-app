export type Vec3Tuple = [number, number, number];
export type PolyTarget = 'low_poly' | 'game_optimized' | 'high_poly';

export interface PolyTargetConfig {
  target: PolyTarget;
  segmentScale: number;
  texSize: 128 | 256 | 512;
  flatShadingDefault: boolean;
  idealTriMin: number;
  idealTriMax: number;
  minDetailScore: number;
  defaultAnimFps: number;
}

export interface MaterialSpec {
  preset?:
    | 'default'
    | 'metal'
    | 'brushed_metal'
    | 'chrome'
    | 'gold'
    | 'copper'
    | 'glass'
    | 'crystal'
    | 'water'
    | 'wood'
    | 'ceramic'
    | 'plastic'
    | 'rubber'
    | 'fabric'
    | 'carbon_fiber'
    | 'marble'
    | 'emissive'
    | 'clay'
    | 'subsurface'
    | 'car_paint'
    | 'tinted_glass'
    | 'tire_tread'
    | 'brake_disc'
    | 'leather'
    | 'asphalt'
    | 'led_glow'
    | 'skin'
    | 'stone';
  color?: string;
  metalness?: number;
  roughness?: number;
  transmission?: number;
  ior?: number;
  thickness?: number;
  clearcoat?: number;
  clearcoatRoughness?: number;
  emissive?: string;
  emissiveIntensity?: number;
  opacity?: number;
  transparent?: boolean;
  wireframe?: boolean;
  doubleSided?: boolean;
  vertexColors?: boolean;
  sheen?: number;
  sheenColor?: string;
  anisotropy?: number;
  iridescence?: number;
  envMapIntensity?: number;
  flatShading?: boolean;
  polyTarget?: PolyTarget;
  triplanar?: boolean;
  triplanarScale?: number;
  proceduralTexture?:
    | 'none'
    | 'wood'
    | 'brushed_metal'
    | 'brick'
    | 'checker'
    | 'fabric'
    | 'carbon_fiber'
    | 'marble'
    | 'tire_tread'
    | 'car_flake'
    | 'asphalt'
    | 'leather'
    | 'grille'
    | 'skin'
    | 'stone'
    | 'panel_lines';
  textureRepeat?: [number, number];
}

export interface PatchOpSpec {
  target: string;
  position?: Vec3Tuple;
  translate?: Vec3Tuple;
  rotationDeg?: Vec3Tuple;
  scale?: Vec3Tuple;
  visible?: boolean;
  material?: MaterialSpec;
  mirrorSync?: boolean;
}

export interface AutoFixOptions {
  removeDegenerateTris?: boolean;
  capOpenBoundaryLoops?: boolean;
  fixInvertedNormals?: boolean;
  seatRootOnGroundY?: boolean | number;
  decimateIfOverBudget?: boolean;
}

export interface NodeOpSpec {
  action:
    | 'create_primitive'
    | 'create_rounded_box'
    | 'create_nurbs_loft'
    | 'create_loft'
    | 'create_subd'
    | 'create_csg'
    | 'feral_edit'
    | 'create_lathe'
    | 'create_extrude'
    | 'create_tube'
    | 'create_group'
    | 'transform'
    | 'set_material'
    | 'duplicate'
    | 'mirror_x'
    | 'scatter'
    | 'delete'
    | 'repair_mesh'
    | 'parent';
  name: string;
  parent?: string;
  primitive?:
    | 'box'
    | 'sphere'
    | 'cylinder'
    | 'cone'
    | 'torus'
    | 'torus_knot'
    | 'capsule'
    | 'plane'
    | 'icosahedron'
    | 'dodecahedron'
    | 'octahedron'
    | 'ring';
  dimensions?: Record<string, number>;
  points2d?: [number, number][];
  path3d?: Vec3Tuple[];
  sections?: Vec3Tuple[][];
  curveMode?: 'polygon' | 'spline' | 'fillet';
  cornerRadius?: number;
  mirrorX?: boolean;
  thickness?: number;
  capEnds?: boolean;
  closedLoop?: boolean;
  subdVertices?: Vec3Tuple[];
  subdFaces?: number[][];
  iterations?: number;
  bevel?: boolean;
  extrudeDepth?: number;
  segments?: number;
  position?: Vec3Tuple;
  rotationDeg?: Vec3Tuple;
  scale?: Vec3Tuple;
  castShadow?: boolean;
  receiveShadow?: boolean;
  visible?: boolean;
  material?: MaterialSpec;
  csg?: {
    operation: 'union' | 'difference' | 'intersection';
    targetA: string;
    targetB: string;
    keepInputs?: boolean;
  };
  feral?: {
    op: 'extrude_faces' | 'inset_faces' | 'bevel_edges' | 'subdivide' | 'repair' | 'recalculate_normals' | 'fill_holes';
    amount?: number;
    iterations?: number;
    selection?: 'all' | 'top' | 'bottom' | 'border' | 'largest';
  };
  scatter?: {
    count: number;
    areaSize?: [number, number, number];
    minScale?: number;
    maxScale?: number;
    seed?: number;
    alignToWater?: boolean;
  };
}

export interface EnvironmentSpec {
  hdriPreset?:
    | 'studio'
    | 'showroom_white'
    | 'golden_hour'
    | 'sunny_sky'
    | 'overcast'
    | 'sunset'
    | 'night_moon'
    | 'warehouse'
    | 'dramatic_rim';
  hdriDataBase64?: string;
  hdriExtension?: string;
  sunElevationDeg?: number;
  sunAzimuthDeg?: number;
  sunIntensity?: number;
  cloudCoverage?: number;
  background?: string;
  fogColor?: string;
  fogDensity?: number;
  contactShadow?: boolean;
  groundPlane?: {
    enabled: boolean;
    size?: number;
    y?: number;
    mirror?: boolean;
    material?: MaterialSpec;
  };
  shadows?: 'csm' | 'standard' | 'off';
  shadowQuality?: 'soft' | 'crisp';
  ssr?: boolean;
  ao?: boolean;
  bloom?: boolean;
  bloomIntensity?: number;
  exposure?: number;
}

export interface WaterSpec {
  enabled: boolean;
  mode?: 'ocean' | 'pool' | 'calm';
  levelY?: number;
  size?: number;
  windSpeed?: number;
  waveScale?: number;
  swellDirectionDeg?: number;
  caustics?: boolean;
  spray?: boolean;
  underwaterFog?: boolean;
  waterColor?: string;
  foamTint?: string;
}

export interface CameraSpec {
  position?: Vec3Tuple;
  target?: Vec3Tuple;
  fov?: number;
  preset?: 'isometric' | 'front' | 'back' | 'left' | 'right' | 'top' | 'bottom' | 'close_up';
  fitScene?: boolean;
  fitObject?: string;
  dof?: {
    enabled: boolean;
    focusDistance?: number;
    fStop?: number;
    aperture?: number;
  };
}

export interface AnimationTrackSpec {
  targetName: string;
  keyframes: Array<{
    time: number;
    position?: Vec3Tuple;
    rotationDeg?: Vec3Tuple;
    scale?: Vec3Tuple;
    easing?: 'linear' | 'easeInOut' | 'cubic';
  }>;
  loop?: 'repeat' | 'once' | 'pingpong';
}

export interface CameraRailSpec {
  duration: number;
  points: Vec3Tuple[];
  lookAt?: Vec3Tuple | string;
  fovs?: number[];
  closed?: boolean;
}

export interface PhysicsBodySpec {
  nodeName: string;
  motionType: 'static' | 'dynamic' | 'kinematic';
  shape: 'auto_box' | 'sphere' | 'capsule' | 'cylinder' | 'mesh_convex' | 'ground_plane';
  mass?: number;
  restitution?: number;
  friction?: number;
  linearDamping?: number;
  angularDamping?: number;
  buoyancy?: boolean;
  buoyancyStrength?: number;
  initialVelocity?: Vec3Tuple;
}

export interface PhysicsConstraintSpec {
  type: 'fixed' | 'hinge' | 'slider' | 'distance' | 'point';
  bodyA: string;
  bodyB: string;
  pivotA?: Vec3Tuple;
  pivotB?: Vec3Tuple;
  axis?: Vec3Tuple;
  minLimit?: number;
  maxLimit?: number;
  motorVelocity?: number;
}

export interface SpatialPartSummary {
  name: string;
  type: string;
  triangleCount: number;
  vertexCount: number;
  boundsMin: Vec3Tuple;
  boundsMax: Vec3Tuple;
  center: Vec3Tuple;
  size: Vec3Tuple;
  materialPreset: string;
}

export interface SpatialPartTopologyIssue {
  name: string;
  nonManifold: number;
  openBoundary: number;
  degenerateTris: number;
  allowOpenShell: boolean;
}

export interface SpatialReport {
  triangleTotal: number;
  budgetMax?: number;
  topHeavyParts?: Array<{ name: string; triangleCount: number }>;
  meshCount: number;
  nonManifoldEdges: number;
  boundaryEdges: number;
  openBoundaryTotal?: number;
  degenerateTris?: number;
  strictManifold?: boolean;
  perPartIssues?: SpatialPartTopologyIssue[];
  floatingParts: string[];
  floatingDetails?: Array<{
    name: string;
    gapM: number;
    nearestPart: string;
    snapDelta: Vec3Tuple;
  }>;
  interpenetrations: Array<{
    partA: string;
    partB: string;
    overlapDepth: number;
    overlapRatio?: number;
    suggestedNudgeB?: Vec3Tuple;
    severity: 'touching' | 'minor' | 'severe';
  }>;
  boundsMin: Vec3Tuple;
  boundsMax: Vec3Tuple;
  groundContactY: number;
  parts: SpatialPartSummary[];
  rawBoxCount?: number;
  curvedPartCount?: number;
  uniqueMaterialCount?: number;
  detailScore?: number;
  qualityTier?: 'blockout' | 'basic' | 'detailed' | 'production';
  polyTarget?: PolyTarget;
  errors: string[];
  warnings: string[];
}

export interface StudioCapabilities {
  webgl2: boolean;
  renderer: string;
  floatFBO: boolean;
  halfFloatFBO: boolean;
  maxTextureSize: number;
  maxCombinedTextures: number;
  webCodecs: boolean;
  manifoldReady: boolean;
  assimpReady: boolean;
  joltReady: boolean;
}
