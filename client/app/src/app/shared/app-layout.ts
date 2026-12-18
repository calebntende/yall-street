// Authenticated layout: persistent sidebar (nav) beside every signed-in page.
import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { TopBar } from './top-bar';

@Component({
  selector: 'app-layout',
  imports: [TopBar, RouterOutlet],
  template: '<div class="layout"><app-top-bar /><div class="page"><router-outlet /></div></div>',
  styles: `
    .layout { display: flex; align-items: flex-start; min-height: 100vh; }
    .page { flex: 1 1 0; min-width: 0; }
    @media (max-width: 900px) { .layout { flex-direction: column; align-items: stretch; } }
  `,
})
export class AppLayout {}
