import { StudioKernel } from './engine/StudioKernel';
import { attachStudioBridge } from './bridge/NeuronStudioBridge';

const canvas = document.getElementById('studio-canvas') as HTMLCanvasElement;
const kernel = new StudioKernel(canvas);
attachStudioBridge(kernel);

(window as unknown as { __NEURON_STUDIO_READY__: boolean }).__NEURON_STUDIO_READY__ = true;
