/**
 * AudioWorklet processors for the voice scene: PCM16 LE mono capture (16 kHz, 20 ms frames)
 * and playback (24 kHz, 20 ms frames). Loaded through audioWorklet.addModule().
 *
 * Capture: posts 640-byte ArrayBuffers (320 samples, 20 ms) to the main thread.
 * Playback: receives 960-byte ArrayBuffers (480 samples, 20 ms) via MessagePort and
 *           renders them resampled to the AudioContext sample rate.
 */

const CAPTURE_RATE = 16000;
const CAPTURE_FRAME_SAMPLES = 320;
const PLAYBACK_RATE = 24000;
const PLAYBACK_MAX_QUEUE_FRAMES = 50;

function toInt16(sample) {
  const clamped = Math.max(-1, Math.min(1, sample));
  return clamped < 0 ? Math.round(clamped * 0x8000) : Math.round(clamped * 0x7fff);
}

class VoiceCaptureProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.ratio = sampleRate / CAPTURE_RATE;
    this.phase = 0;
    this.accumulator = 0;
    this.accumulatorCount = 0;
    this.frame = new Int16Array(CAPTURE_FRAME_SAMPLES);
    this.frameOffset = 0;
  }

  process(inputs) {
    const input = inputs[0];
    const channel = input?.[0];
    if (!channel) {
      return true;
    }
    for (let i = 0; i < channel.length; i += 1) {
      this.accumulator += channel[i];
      this.accumulatorCount += 1;
      this.phase += 1;
      if (this.phase >= this.ratio) {
        this.phase -= this.ratio;
        const sample = this.accumulator / this.accumulatorCount;
        this.accumulator = 0;
        this.accumulatorCount = 0;
        this.frame[this.frameOffset] = toInt16(sample);
        this.frameOffset += 1;
        if (this.frameOffset === CAPTURE_FRAME_SAMPLES) {
          const completed = this.frame;
          this.frame = new Int16Array(CAPTURE_FRAME_SAMPLES);
          this.frameOffset = 0;
          this.port.postMessage(completed.buffer, [completed.buffer]);
        }
      }
    }
    return true;
  }
}

class VoicePlaybackProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.ratio = PLAYBACK_RATE / sampleRate;
    this.queue = [];
    this.current = null;
    this.cursor = 0;
    // True while enqueued audio has not been fully rendered yet; prevents repeated "drained".
    this.active = false;
    this.port.onmessage = (event) => this.onMessage(event.data);
  }

  onMessage(data) {
    if (data instanceof ArrayBuffer) {
      if (data.byteLength === 0) {
        return;
      }
      this.queue.push(new Int16Array(data));
      while (this.queue.length > PLAYBACK_MAX_QUEUE_FRAMES) {
        this.queue.shift();
      }
      this.active = true;
      return;
    }
    if (data && data.type === 'clear') {
      this.queue = [];
      this.current = null;
      this.cursor = 0;
      this.active = false;
    }
  }

  nextSample() {
    while (this.current === null) {
      if (this.queue.length === 0) {
        if (this.active) {
          this.active = false;
          this.port.postMessage({ type: 'drained' });
        }
        return 0;
      }
      this.current = this.queue.shift();
      this.cursor = 0;
    }
    const samples = this.current;
    const index = Math.floor(this.cursor);
    const nextIndex = Math.min(index + 1, samples.length - 1);
    const fraction = this.cursor - index;
    const a = samples[index] / 0x8000;
    const b = samples[nextIndex] / 0x8000;
    this.cursor += this.ratio;
    if (this.cursor >= samples.length) {
      this.current = null;
      this.cursor = 0;
    }
    return a + (b - a) * fraction;
  }

  process(_inputs, outputs) {
    const output = outputs[0];
    if (!output || output.length === 0) {
      return true;
    }
    const channel = output[0];
    for (let i = 0; i < channel.length; i += 1) {
      channel[i] = this.nextSample();
    }
    for (let c = 1; c < output.length; c += 1) {
      output[c].set(channel);
    }
    return true;
  }
}

registerProcessor('voice-capture-processor', VoiceCaptureProcessor);
registerProcessor('voice-playback-processor', VoicePlaybackProcessor);
