import { StudioKernel } from '../engine/StudioKernel';
import { runSpatialGates } from '../engine/SpatialGates';
import { analyzePrintability, inspectImageDimensions } from '../engine/StudioFeatures';

declare global {
  interface Window {
    Neuron3DStudio: {
      dispatch: (command: string, payloadJson: string) => Promise<string>;
      getCapabilities: () => string;
    };
    NeuronNativeBridge?: {
      onAsyncResult: (requestId: string, resultJson: string) => void;
    };
  }
}

export function attachStudioBridge(kernel: StudioKernel) {
  async function handleCommand(command: string, payload: Record<string, unknown>): Promise<unknown> {
    switch (command) {
      case 'capabilities':
        return kernel.caps;

      case 'clear_scene':
        await kernel.clearUserScene();
        return { ok: true };

      case 'undo':
        return await kernel.undo();

      case 'scene_ops': {
        if (payload.polyTarget !== undefined) kernel.setPolyTarget(payload.polyTarget);
        if (payload.clearFirst) await kernel.clearUserScene();
        const opsRes = await kernel.applyNodeOps((payload.ops as never[]) ?? []);
        const autoFixNotes = payload.autoFix ? kernel.applyAutoFixPipeline(payload.autoFix as never) : [];
        if (payload.fitCamera !== false) {
          kernel.configureCamera({ fitScene: true });
        }
        return {
          ...opsRes,
          autoFixNotes,
          spatial: runSpatialGates(kernel.scene, kernel.activePolyTarget)
        };
      }

      case 'run_script': {
        const res = await kernel.runBuilderScript(
          String(payload.script ?? ''),
          Boolean(payload.clearFirst),
          payload.polyTarget
        );
        if (payload.autoFix) {
          const autoFixNotes = kernel.applyAutoFixPipeline(payload.autoFix as never);
          return {
            ...res,
            autoFixNotes,
            spatial: runSpatialGates(kernel.scene, kernel.activePolyTarget)
          };
        }
        return res;
      }

      case 'patch_parts':
        return kernel.patchParts((payload.patch as never[]) ?? [], payload.autoFix as never);

      case 'auto_fix': {
        const notes = kernel.applyAutoFixPipeline((payload.autoFix as never) ?? {});
        return {
          autoFixNotes: notes,
          spatial: runSpatialGates(kernel.scene, kernel.activePolyTarget, {
            strictManifold: Boolean(payload.strictManifold)
          })
        };
      }

      case 'set_environment':
        await kernel.configureEnvironment(payload as never);
        return { ok: true, env: kernel.env.getSpec() };

      case 'set_water':
        await kernel.configureWater(payload as never);
        return { ok: true, water: kernel.water.getSpec() };

      case 'set_camera':
        kernel.configureCamera(payload as never);
        return {
          ok: true,
          position: kernel.camera.position.toArray().map((n) => Number(n.toFixed(3))),
          fov: kernel.camera.fov
        };

      case 'set_animation':
        return kernel.configureAnimation(payload.tracks as never, payload.cameraRail as never);

      case 'physics_simulate':
        return await kernel.configurePhysicsAndBake(payload as never);

      case 'inspect_stage1': {
        const style = payload.style === 'wireframe' ? 'wireframe' : 'clay';
        const multiAngle = payload.multiAngle !== false;
        const spatial = runSpatialGates(kernel.scene, kernel.activePolyTarget);
        if (multiAngle) {
          const sheet = await kernel.captureMultiAngleContactSheet(style, Number(payload.width ?? 1024), Number(payload.height ?? 768));
          return {
            stage: 1,
            style,
            ...sheet,
            spatial: sheet.spatial ?? spatial
          };
        }
        return {
          stage: 1,
          style,
          pngBase64: await kernel.captureSingleView(style, Number(payload.width ?? 1024), Number(payload.height ?? 768)),
          spatial
        };
      }

      case 'inspect_pose_strip': {
        const dur = Number(payload.durationSec ?? (kernel.camAnim.getDuration() || 3.0));
        const pngBase64 = await kernel.captureAnimationPoseStrip(dur, Number(payload.width ?? 1024), Number(payload.height ?? 768));
        return { stage: 1, style: 'pose_strip', durationSec: dur, pngBase64, spatial: runSpatialGates(kernel.scene, kernel.activePolyTarget) };
      }

      case 'render_stage2': {
        const engine = payload.engine === 'pathtracer' ? 'pathtracer' : 'pbr';
        const w = Number(payload.width ?? 1024);
        const h = Number(payload.height ?? 768);
        const spatial = runSpatialGates(kernel.scene, kernel.activePolyTarget);
        if (engine === 'pathtracer') {
          const pt = await kernel.renderPathTracedView({
            width: w,
            height: h,
            samples: Number(payload.samples ?? 16),
            bounces: Number(payload.bounces ?? 4),
            renderScale: Number(payload.renderScale ?? 0.5)
          });
          return {
            stage: 2,
            engine: 'pathtracer',
            ...pt,
            spatial
          };
        }
        if (payload.multiAngle) {
          const sheet = await kernel.captureMultiAngleContactSheet('pbr', w, h);
          return {
            stage: 2,
            engine: 'pbr',
            ...sheet,
            spatial: sheet.spatial ?? spatial
          };
        }
        const margin = payload.fitMarginScale ? Number(payload.fitMarginScale) : 1.48;
        return {
          stage: 2,
          engine: 'pbr',
          pngBase64: await kernel.captureSingleView('pbr', w, h, margin),
          spatial
        };
      }

      case 'render_video':
        return await kernel.renderAnimationVideo({
          durationSec: payload.durationSec ? Number(payload.durationSec) : undefined,
          fps: payload.fps ? Number(payload.fps) : kernel.getPolyTargetConfig().defaultAnimFps,
          width: payload.width ? Number(payload.width) : 720,
          height: payload.height ? Number(payload.height) : 720
        });

      case 'import_model':
        return await kernel.importModel(
          String(payload.fileName ?? 'model.glb'),
          String(payload.dataBase64 ?? ''),
          payload.clearFirst !== false,
          typeof payload.mtlText === 'string' ? payload.mtlText : undefined
        );

      case 'export_model':
        return await kernel.exportScene(
          String(payload.format ?? 'glb'),
          typeof payload.fileStem === 'string' ? payload.fileStem : 'model'
        );

      case 'print_check':
        return analyzePrintability(kernel.scene);

      case 'inspect_image_aspect':
        return inspectImageDimensions(String(payload.dataBase64 ?? '')) ?? { error: 'Unsupported or invalid image header' };

      case 'inspect_spatial':
        return runSpatialGates(kernel.scene, kernel.activePolyTarget);

      case 'trim_gpu':
        kernel.trimGpuCaches();
        return { ok: true };

      default:
        throw new Error(`Unknown Studio3D command '${command}'`);
    }
  }

  window.Neuron3DStudio = {
    getCapabilities: () => JSON.stringify(kernel.caps),
    dispatch: async (command: string, payloadJson: string): Promise<string> => {
      try {
        const parsed = payloadJson ? (JSON.parse(payloadJson) as Record<string, unknown>) : {};
        const data = await handleCommand(command, parsed);
        return JSON.stringify({ ok: true, result: data });
      } catch (err) {
        return JSON.stringify({
          ok: false,
          error: err instanceof Error ? err.message : String(err)
        });
      }
    }
  };

  // Helper called by Kotlin WebView evaluateJavascript so async promises push completion via @JavascriptInterface
  (window as unknown as {
    NeuronRunAsync: (requestId: string, command: string, payloadJson: string) => void;
  }).NeuronRunAsync = (requestId: string, command: string, payloadJson: string) => {
    window.Neuron3DStudio.dispatch(command, payloadJson).then(
      (res) => window.NeuronNativeBridge?.onAsyncResult(requestId, res),
      (err) =>
        window.NeuronNativeBridge?.onAsyncResult(
          requestId,
          JSON.stringify({ ok: false, error: String(err) })
        )
    );
  };
}
