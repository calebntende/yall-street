// Settings page: appearance (system / light / dark), applied immediately and saved in localStorage.
import { Component, inject } from '@angular/core';
import { ThemePreference, ThemeService } from '../shared/theme.service';

@Component({
  selector: 'app-settings',
  templateUrl: './settings.html',
  styleUrl: './settings.css',
})
export class Settings {
  readonly theme = inject(ThemeService);
  readonly options: { value: ThemePreference; label: string; hint: string }[] = [
    { value: 'system', label: 'System', hint: 'Match your device appearance' },
    { value: 'light', label: 'Light', hint: 'Always use the white theme' },
    { value: 'dark', label: 'Dark', hint: 'Always use the midnight navy theme' },
  ];
}
