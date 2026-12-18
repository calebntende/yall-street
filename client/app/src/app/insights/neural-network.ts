import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';
import { intensityColor, humanize } from './format';

interface NodeView { layer: number; index: number; x: number; y: number; value: number; intensity: number; name: string }

const LAYER_NAMES = ['Input', 'Hidden 1', 'Hidden 2', 'Output'];
const WIDTH = 640;
const HEIGHT = 380;

/** Draws the risk network from the real activations of the latest inference; nothing here is synthesised. */
@Component({
  selector: 'app-neural-network',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="viz">
      <button type="button" class="toggle" [attr.aria-expanded]="expanded()" aria-controls="nn-body" (click)="expanded.set(!expanded())">
        {{ expanded() ? 'Hide' : 'Show' }} network visualization
      </button>
      <div id="nn-body" [hidden]="!expanded()">
        @if (nodes().length === 0) {
          <p class="msg" role="status">The risk network is not available, so there are no activations to draw. The rule-based results above still apply.</p>
        } @else {
          <svg [attr.viewBox]="'0 0 ' + width + ' ' + height" role="group" aria-label="Neural network layer activations">
            @for (e of edges(); track $index) { <line [attr.x1]="e[0]" [attr.y1]="e[1]" [attr.x2]="e[2]" [attr.y2]="e[3]" stroke="var(--color-border)" stroke-width=".6" opacity=".55" /> }
            @for (title of titles(); track title.text) {
              <text [attr.x]="title.x" y="14" text-anchor="middle" class="layer">{{ title.text }} ({{ title.count }})</text>
            }
            @for (n of nodes(); track n.layer + '-' + n.index) {
              <circle class="node" [attr.cx]="n.x" [attr.cy]="n.y" [attr.r]="radius()" [attr.fill]="color(n.intensity)" stroke="var(--color-text)" stroke-width="1"
                tabindex="0" role="img" [attr.aria-label]="n.name + ': activation ' + n.value.toFixed(3)"
                (mouseenter)="active.set(n)" (focus)="active.set(n)" (mouseleave)="active.set(null)" (blur)="active.set(null)" />
            }
          </svg>
          <p class="readout" aria-live="polite">
            {{ active() ? active()!.name + ': activation ' + active()!.value.toFixed(3) : 'Hover or focus a node to read its activation.' }}
          </p>
          <p class="msg">Brighter nodes have a larger absolute activation relative to their layer. Lines show connectivity only, not learned weights.</p>
        }
      </div>
    </div>
  `,
  styles: `
    .toggle { min-height: 38px; padding: 0 14px; border: 1px solid var(--color-border); border-radius: 9px; background: var(--color-surface-2); color: var(--color-link); font: inherit; font-size: .8rem; font-weight: 650; cursor: pointer; }
    .toggle:focus-visible { outline: 3px solid var(--color-focus); outline-offset: 2px; }
    [hidden] { display: none; }
    svg { display: block; width: 100%; max-width: 760px; margin-top: 10px; border-radius: 10px; background: var(--color-surface-2); }
    .layer { fill: var(--color-muted); font-size: 11px; font-weight: 700; }
    .node { cursor: pointer; transition: r .12s; } .node:hover, .node:focus-visible { outline: none; stroke-width: 3; stroke: var(--color-focus); }
    .readout { margin: 8px 0 0; min-height: 1.3em; color: var(--color-text); font-size: .82rem; font-variant-numeric: tabular-nums; }
    .msg { margin: 8px 0 0; color: var(--color-muted); font-size: .76rem; }
    @media (prefers-reduced-motion: reduce) { .node { transition: none; } }
  `,
})
export class NeuralNetworkViz {
  readonly layers = input<number[][] | null>(null);
  readonly inputLabels = input<string[]>([]);
  readonly outputLabels = input<string[]>([]);

  protected readonly expanded = signal(false);
  protected readonly active = signal<NodeView | null>(null);
  protected readonly width = WIDTH;
  protected readonly height = HEIGHT;
  protected readonly color = intensityColor;

  protected readonly nodes = computed<NodeView[]>(() => {
    const layers = this.layers();
    if (!layers?.length) return [];
    return layers.flatMap((values, layer) => {
      const max = Math.max(...values.map(Math.abs), 1e-9);
      const x = 70 + layer * ((WIDTH - 140) / Math.max(layers.length - 1, 1));
      return values.map((value, index) => ({
        layer, index, x, value,
        y: 36 + (index + 0.5) * ((HEIGHT - 48) / values.length),
        intensity: Math.abs(value) / max,
        name: this.nodeName(layer, index, layers.length),
      }));
    });
  });
  protected readonly radius = computed(() => Math.min(10, (HEIGHT - 48) / Math.max(...(this.layers() ?? [[0]]).map(l => l.length), 1) / 2 - 2));
  protected readonly titles = computed(() => (this.layers() ?? []).map((values, layer, all) => ({
    text: this.layerName(layer, all.length), count: values.length, x: 70 + layer * ((WIDTH - 140) / Math.max(all.length - 1, 1)),
  })));
  protected readonly edges = computed(() => {
    const nodes = this.nodes();
    const out: number[][] = [];
    for (const a of nodes) for (const b of nodes) if (b.layer === a.layer + 1) out.push([a.x, a.y, b.x, b.y]);
    return out;
  });

  private layerName(layer: number, total: number): string {
    return layer === 0 ? LAYER_NAMES[0] : layer === total - 1 ? LAYER_NAMES[3] : `Hidden ${layer}`;
  }

  private nodeName(layer: number, index: number, total: number): string {
    const label = layer === 0 ? this.inputLabels()[index] : layer === total - 1 ? this.outputLabels()[index] : undefined;
    return `${this.layerName(layer, total)} node ${index + 1}${label ? ' (' + humanize(label) + ')' : ''}`;
  }
}
