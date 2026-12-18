import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NeuralNetworkViz } from './neural-network';

@Component({ imports: [NeuralNetworkViz], template: `<app-neural-network [layers]="layers()" />` })
class Host {
  layers = signal<number[][] | null>(null);
}

const sized = (n: number, fill = 0.5) => Array.from({ length: n }, (_, i) => fill + i / 100);

describe('NeuralNetworkViz', () => {
  let fixture: ComponentFixture<Host>;
  const el = () => fixture.nativeElement as HTMLElement;
  const count = (layer: string) => [...el().querySelectorAll('circle.node')].filter(c => c.getAttribute('aria-label')!.startsWith(layer)).length;

  beforeEach(() => { fixture = TestBed.createComponent(Host); });

  it('draws 10/16/8/4 nodes from the supplied activations and exposes values accessibly', () => {
    fixture.componentInstance.layers.set([sized(10), sized(16), sized(8), [0.1, 0.2, 0.3, 0.4]]);
    fixture.detectChanges();
    expect(count('Input')).toBe(10);
    expect(count('Hidden 1')).toBe(16);
    expect(count('Hidden 2')).toBe(8);
    expect(count('Output')).toBe(4);
    const last = el().querySelectorAll('circle.node')[37] as SVGCircleElement;
    expect(last.getAttribute('aria-label')).toBe('Output node 4: activation 0.400');
    expect(last.getAttribute('tabindex')).toBe('0');
  });

  it('shows a node value on focus and toggles expansion', () => {
    fixture.componentInstance.layers.set([sized(10), sized(16), sized(8), [0.1, 0.2, 0.3, 0.4]]);
    fixture.detectChanges();
    const toggle = el().querySelector('.toggle') as HTMLButtonElement;
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    toggle.click();
    fixture.detectChanges();
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    (el().querySelectorAll('circle.node')[0] as SVGCircleElement).dispatchEvent(new Event('focus'));
    fixture.detectChanges();
    expect(el().querySelector('.readout')!.textContent).toContain('Input node 1: activation 0.500');
  });

  it('falls back to an explanatory message without activations', () => {
    fixture.detectChanges();
    expect(el().querySelectorAll('circle').length).toBe(0);
    expect(el().querySelector('.msg')!.textContent).toContain('not available');
  });
});
