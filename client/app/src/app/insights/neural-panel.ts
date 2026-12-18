import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { ModelInfo, NeuralView } from './insights.models';
import { humanize, num, pct, riskLabel } from './format';
import { NeuralNetworkViz } from './neural-network';

const DEFAULT_LABELS = ['LOW', 'MODERATE', 'HIGH', 'VERY_HIGH'];

@Component({
  selector: 'app-neural-panel',
  imports: [DatePipe, NeuralNetworkViz],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="panel" aria-labelledby="neural-title">
      <div class="head">
        <h2 id="neural-title">Neural insights</h2>
        <span class="badge">Educational model · synthetic training data</span>
      </div>
      @if (!neural()) {
        <p class="msg" role="status">Neural insights are unavailable right now.</p>
      } @else {
        @if (neural()!.note) { <p class="msg" role="note">{{ neural()!.note }}</p> }

        <div class="grid">
          <article class="card" aria-labelledby="nn-risk">
            <h3 id="nn-risk">Risk classification</h3>
            @if (neural()!.risk; as risk) {
              <p class="big">Network: <b>{{ riskLabel(risk.riskClass) }}</b></p>
              <ul class="bars" aria-label="Class probabilities">
                @for (p of probabilities(); track p.label) {
                  <li><span>{{ p.label }}</span><span class="track" aria-hidden="true"><i [style.width.%]="p.percent"></i></span><b>{{ p.text }}</b></li>
                }
              </ul>
            } @else {
              <p class="msg">The neural risk model is not available, so no network classification is shown.</p>
            }
            <p class="agree" role="status">
              Rule-based class: <b>{{ riskLabel(neural()!.ruleRiskClass) }}</b>.
              @if (neural()!.agreesWithRules === true) { <span class="ok">✓ The network agrees with the rules.</span> }
              @else if (neural()!.agreesWithRules === false) { <span class="warn">⚠ The network and the rules disagree; treat both with caution.</span> }
              @else { <span>Agreement can't be assessed.</span> }
            </p>
          </article>

          <article class="card" aria-labelledby="nn-sens">
            <h3 id="nn-sens">Feature sensitivity</h3>
            @if (sensitivity().length) {
              <p class="hint">How much the predicted-class score moves when each input is nudged.</p>
              <ul class="bars" aria-label="Feature sensitivity">
                @for (s of sensitivity(); track s.name) {
                  <li><span>{{ s.name }}</span><span class="track" aria-hidden="true"><i [style.width.%]="s.width" [class.neg]="s.delta < 0"></i></span><b>{{ s.text }}</b></li>
                }
              </ul>
            } @else { <p class="msg">No sensitivity data available.</p> }
          </article>

          <article class="card" aria-labelledby="nn-anom">
            <h3 id="nn-anom">Anomaly check</h3>
            @if (neural()!.anomaly; as a) {
              <div class="gauge" role="img" [attr.aria-label]="'Reconstruction error ' + a.reconstructionError.toFixed(4) + ' against threshold ' + a.threshold.toFixed(4)">
                <i class="fill" [class.alert]="a.anomalous" [style.width.%]="gauge().value"></i>
                <i class="mark" [style.left.%]="gauge().threshold"></i>
              </div>
              <p class="big"><b>{{ a.anomalous ? '⚠ Unusual portfolio pattern' : '✓ Within the usual range' }}</b></p>
              <p class="hint">Reconstruction error {{ a.reconstructionError.toFixed(4) }} vs threshold {{ a.threshold.toFixed(4) }} · anomaly score {{ a.anomalyScore.toFixed(2) }}</p>
            } @else { <p class="msg">The anomaly model is not available.</p> }
          </article>
        </div>

        @if (neural()!.missingInputs.length) {
          <p class="msg" role="note">Missing inputs (not guessed): {{ missingText() }}. Some neural outputs may be limited.</p>
        }

        <app-neural-network [layers]="neural()!.risk?.layerActivations ?? null" [inputLabels]="model()?.riskFeatureNames ?? []" [outputLabels]="labels()" />

        <h3 class="sub">About the model</h3>
        @if (model(); as m) {
          <dl class="facts">
            <div><dt>Risk model version</dt><dd>{{ m.riskModelVersion ?? 'Unavailable' }}</dd></div>
            <div><dt>Architecture</dt><dd>{{ m.riskArchitecture.length ? m.riskArchitecture.join(' → ') : 'Unavailable' }}</dd></div>
            <div><dt>Test accuracy</dt><dd>{{ pct(m.testAccuracy) }}</dd></div>
            <div><dt>Baseline accuracy</dt><dd>{{ pct(m.baselineAccuracy) }}</dd></div>
            <div><dt>Seed</dt><dd>{{ m.seed ?? 'Unavailable' }}</dd></div>
            <div><dt>Trained</dt><dd>{{ m.trainedAt ? (m.trainedAt | date: 'mediumDate') : 'Unavailable' }}</dd></div>
            <div><dt>Train / validation / test</dt><dd>{{ m.trainSize ?? '–' }} / {{ m.validationSize ?? '–' }} / {{ m.testSize ?? '–' }}</dd></div>
            <div><dt>Anomaly model</dt><dd>{{ m.anomalyModelVersion ?? 'Unavailable' }}</dd></div>
          </dl>
          @if (m.confusionMatrix.length) {
            <table class="cm">
              <caption>Confusion matrix on the held-out test set (rows: actual, columns: predicted)</caption>
              <thead><tr><td></td>@for (l of labels(); track l) { <th scope="col">{{ l }}</th> }</tr></thead>
              <tbody>
                @for (row of m.confusionMatrix; track $index; let r = $index) {
                  <tr><th scope="row">{{ labels()[r] }}</th>@for (v of row; track $index) { <td>{{ v }}</td> }</tr>
                }
              </tbody>
            </table>
          }
          @if (m.trainingDataDisclosure) { <p class="msg">{{ m.trainingDataDisclosure }}</p> }
          @if (m.limitations) { <p class="msg">Limitations: {{ m.limitations }}</p> }
        } @else {
          <p class="msg">Model details are unavailable.</p>
        }
        <p class="disclosure" role="note">{{ neural()!.disclosure || 'This is an educational model trained on synthetic data. It is not financial advice.' }}</p>
      }
    </section>
  `,
  styles: `
    .panel { padding: 22px; border: 1px solid var(--color-border); border-radius: 16px; background: var(--color-surface); box-shadow: var(--shadow-card); }
    .head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 12px; }
    h2 { margin: 0; font: 500 1.35rem/1.2 Georgia, 'Times New Roman', serif; color: var(--color-text); }
    h3 { margin: 0 0 8px; font: 650 .95rem var(--font-body); color: var(--color-text); } h3.sub { margin-top: 18px; }
    .badge { padding: 3px 10px; border: 1px solid var(--color-warning-border); border-radius: 999px; background: var(--color-warning-bg); color: var(--color-warning-text); font-size: .7rem; font-weight: 650; }
    .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: 14px; margin-bottom: 14px; }
    .card { padding: 14px 16px; border: 1px solid var(--color-border); border-radius: 12px; background: var(--color-surface-2); }
    .big { margin: 0 0 8px; color: var(--color-text); font-size: .9rem; } .hint { margin: 0 0 8px; color: var(--color-subtle); font-size: .72rem; }
    .msg { margin: 8px 0; color: var(--color-muted); font-size: .8rem; line-height: 1.4; }
    .bars { display: grid; gap: 6px; margin: 0; padding: 0; list-style: none; }
    .bars li { display: grid; grid-template-columns: minmax(70px, 34%) 1fr 56px; align-items: center; gap: 8px; color: var(--color-text); font-size: .76rem; }
    .bars b { text-align: right; font-variant-numeric: tabular-nums; }
    .track { height: 8px; border-radius: 4px; background: var(--color-border); overflow: hidden; }
    .track i { display: block; height: 100%; background: var(--color-focus); } .track i.neg { background: var(--color-negative); }
    .agree { margin: 10px 0 0; color: var(--color-text); font-size: .8rem; } .ok { color: var(--color-positive); } .warn { color: var(--color-warning-text); font-weight: 650; }
    .gauge { position: relative; height: 12px; margin: 6px 0 12px; border-radius: 6px; background: var(--color-border); }
    .gauge .fill { display: block; height: 100%; border-radius: 6px; background: var(--color-positive); } .gauge .fill.alert { background: var(--color-negative); }
    .gauge .mark { position: absolute; top: -4px; width: 3px; height: 20px; background: var(--color-text); }
    .facts { display: grid; grid-template-columns: repeat(auto-fill, minmax(190px, 1fr)); gap: 12px; margin: 0; }
    .facts dt { color: var(--color-muted); font-size: .68rem; font-weight: 700; letter-spacing: .04em; text-transform: uppercase; } .facts dd { margin: 2px 0 0; color: var(--color-text); font-size: .85rem; }
    .cm { margin: 14px 0 0; border-collapse: collapse; font-size: .76rem; color: var(--color-text); font-variant-numeric: tabular-nums; }
    .cm caption { margin-bottom: 6px; color: var(--color-muted); text-align: left; font-size: .72rem; }
    .cm th, .cm td { padding: 5px 10px; border: 1px solid var(--color-border); text-align: center; } .cm th { background: var(--color-surface-2); }
    .disclosure { margin: 14px 0 0; padding: 10px 12px; border: 1px solid var(--color-warning-border); border-radius: 10px; background: var(--color-warning-bg); color: var(--color-warning-text); font-size: .78rem; }
  `,
})
export class NeuralPanel {
  readonly neural = input<NeuralView | null>(null);
  readonly model = input<ModelInfo | null>(null);

  protected readonly riskLabel = riskLabel;
  protected readonly pct = pct;
  protected readonly labels = computed(() => (this.neural()?.risk?.classLabels?.length ? this.neural()!.risk!.classLabels : DEFAULT_LABELS).map(riskLabel));

  protected readonly probabilities = computed(() => {
    const risk = this.neural()?.risk;
    return risk ? risk.classScores.map((score, i) => ({ label: riskLabel(risk.classLabels[i] ?? DEFAULT_LABELS[i]), percent: Math.max(0, Math.min(1, score)) * 100, text: pct(score) })) : [];
  });

  protected readonly sensitivity = computed(() => {
    const entries = Object.entries(this.neural()?.risk?.featureSensitivity ?? {}).sort((a, b) => Math.abs(b[1]) - Math.abs(a[1]));
    const max = Math.max(...entries.map(e => Math.abs(e[1])), 1e-9);
    return entries.map(([name, delta]) => ({ name: humanize(name), delta, width: Math.max(2, (Math.abs(delta) / max) * 100), text: (delta > 0 ? '+' : '') + num(delta, 3) }));
  });

  protected readonly gauge = computed(() => {
    const a = this.neural()?.anomaly;
    if (!a) return { value: 0, threshold: 0 };
    const scale = Math.max(a.threshold * 2, a.reconstructionError * 1.1, 1e-9);
    return { value: Math.min(100, (a.reconstructionError / scale) * 100), threshold: (a.threshold / scale) * 100 };
  });

  protected readonly missingText = computed(() => (this.neural()?.missingInputs ?? []).map(humanize).join(', '));
}
