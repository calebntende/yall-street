// Root component: just a holder; the router fills in the current page.
import { Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { ThemeService } from './shared/theme.service';

@Component({
  imports: [RouterOutlet],
  selector: 'app-root',
  template: '<router-outlet />',
})
export class App {
  // Created eagerly so the system-appearance listener is active on every page.
  private readonly theme = inject(ThemeService);
}
