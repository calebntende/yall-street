import { Component, Input } from '@angular/core';
import { RankedInstrument } from './analyst-analytics.service';
import { INSTRUMENT_COLORS } from './instrument-colors';

@Component({
  selector: 'app-instrument-ranking-chart',
  templateUrl: './instrument-ranking-chart.html',
  styleUrl: './instrument-ranking-chart.css',
})
export class InstrumentRankingChart {
  @Input() instruments: RankedInstrument[] = [];
  @Input() subject = 'instruments';

  color(index: number): string {
    return INSTRUMENT_COLORS[index % INSTRUMENT_COLORS.length];
  }

  /** Width of the whole stacked bar relative to the busiest instrument. */
  barWidth(instrument: RankedInstrument): number {
    const maximum = Math.max(1, ...this.instruments.map(item => item.executionCount));
    return (instrument.executionCount / maximum) * 100;
  }

  /** Width of one side's segment inside its own bar. */
  segmentWidth(instrument: RankedInstrument, count: number): number {
    return instrument.executionCount ? (count / instrument.executionCount) * 100 : 0;
  }

  tip(count: number, side: 'buy' | 'sell'): string {
    return `${count} ${side} ${count === 1 ? 'order' : 'orders'}`;
  }

  label(instrument: RankedInstrument): string {
    return `${instrument.symbol}: ${instrument.buyCount} buy, ${instrument.sellCount} sell`;
  }
}
