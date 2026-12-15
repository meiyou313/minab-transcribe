class MinabPcmWorklet extends AudioWorkletProcessor {
  constructor() {
    super();
    this.ratio = sampleRate / 16000;
    this.phase = 0;
    this.prev = 0;
    this.out = [];
  }

  process(inputs) {
    const ch = inputs[0]?.[0];
    if (!ch || !ch.length) return true;

    const r = this.ratio;
    for (let i = 0; i < ch.length; i++) {
      const sample = ch[i];
      if (r <= 1.01) {
        this.out.push(sample);
      } else {
        this.phase += 1;
        if (this.phase >= r) {
          this.phase -= r;
          this.out.push((this.prev + sample) * 0.5);
        }
      }
      this.prev = sample;
    }

    if (this.out.length >= 2560) {
      const chunk = new Float32Array(this.out);
      this.out.length = 0;
      this.port.postMessage(chunk, [chunk.buffer]);
    }
    return true;
  }
}

registerProcessor("minab-pcm-worklet", MinabPcmWorklet);
