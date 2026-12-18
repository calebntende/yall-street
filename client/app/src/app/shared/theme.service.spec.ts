/// <reference types="node" />
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { TestBed } from '@angular/core/testing';
import { THEME_STORAGE_KEY, ThemeService } from './theme.service';

describe('ThemeService', () => {
  let systemDark: boolean;
  let listeners: ((event: { matches: boolean }) => void)[];

  beforeEach(() => {
    systemDark = false;
    listeners = [];
    localStorage.clear();
    document.documentElement.removeAttribute('data-theme');
    vi.spyOn(window, 'matchMedia').mockImplementation(() => ({
      get matches() { return systemDark; },
      addEventListener: (_: string, fn: (event: { matches: boolean }) => void) => listeners.push(fn),
      removeEventListener: (_: string, fn: (event: { matches: boolean }) => void) => { listeners = listeners.filter(l => l !== fn); },
    }) as unknown as MediaQueryList);
  });

  afterEach(() => vi.restoreAllMocks());

  function create(): ThemeService {
    return TestBed.inject(ThemeService);
  }

  it('defaults to system and follows the OS, including live changes', () => {
    systemDark = true;
    const service = create();
    expect(service.preference()).toBe('system');
    expect(document.documentElement.dataset['theme']).toBe('dark');
    listeners.forEach(l => l({ matches: false }));
    expect(service.effectiveTheme()).toBe('light');
    expect(document.documentElement.dataset['theme']).toBe('light');
  });

  it('keeps a manual override when the OS changes and persists it', () => {
    const service = create();
    service.setPreference('dark');
    listeners.forEach(l => l({ matches: false }));
    expect(service.effectiveTheme()).toBe('dark');
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark');
  });

  it('restores a saved preference and removes its listener on destroy', () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'light');
    systemDark = true;
    expect(create().effectiveTheme()).toBe('light');
    TestBed.resetTestingModule();
    expect(listeners.length).toBe(0);
  });
});

describe('Warm Sandstone light theme tokens', () => {
  const css = readFileSync(resolve(process.cwd(), 'src/styles.css'), 'utf8');
  const block = (selector: string) => css.slice(css.indexOf(selector), css.indexOf('}', css.indexOf(selector)));
  const light = block(":root, :root[data-theme='light']");

  it.each([
    ['--color-bg', '#f3ede4'], ['--color-surface', '#fcf9f5'], ['--color-nav-bg', '#e6d8c7'], ['--color-brand', '#8b6545'],
    ['--color-hover', '#ede2d4'], ['--color-border', '#ddd0c0'], ['--color-text', '#30261e'], ['--color-secondary', '#796a5b'],
    ['--color-positive', '#287a50'], ['--color-negative', '#b53d3d'], ['--color-positive-bg', '#dceee2'], ['--color-negative-bg', '#f5deda'],
  ])('defines %s as %s in light mode', (token, value) => {
    expect(light).toContain(`${token}: ${value};`);
  });

  it('keeps the midnight navy dark palette', () => {
    const dark = block(":root[data-theme='dark']");
    expect(dark).toContain('--color-bg: #0b1525');
    expect(dark).toContain('--color-surface: #122238');
  });

  it('switches data-theme between light and dark', () => {
    TestBed.configureTestingModule({});
    const service = TestBed.inject(ThemeService);
    service.setPreference('light');
    expect(document.documentElement.dataset['theme']).toBe('light');
    service.setPreference('dark');
    expect(document.documentElement.dataset['theme']).toBe('dark');
  });
});
