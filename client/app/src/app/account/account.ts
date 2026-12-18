// Account page: the signed-in user's own email, date of birth and address.
import { ChangeDetectorRef, Component, inject, OnInit } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { AdminClientProfile } from '../auth/admin.service';

@Component({
  selector: 'app-account',
  templateUrl: './account.html',
  styleUrl: './account.css',
})
export class Account implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly changeDetector = inject(ChangeDetectorRef);
  profile: AdminClientProfile | null = null;
  profileError = '';

  ngOnInit(): void {
    this.http.get<AdminClientProfile>('/yall/users/me/profile').subscribe({
      next: profile => { this.profile = profile; this.changeDetector.markForCheck(); },
      error: () => { this.profileError = 'Could not load your account details.'; this.changeDetector.markForCheck(); },
    });
  }

  citizenshipLabel(status: string | null): string {
    const labels: Record<string, string> = {
      US_CITIZEN: 'U.S. citizen',
      PERMANENT_RESIDENT: 'Permanent resident',
      NON_RESIDENT: 'Non-resident',
      OTHER: 'Other',
    };
    return status ? labels[status] ?? status : 'Not on file';
  }

  formatAddress(profile: AdminClientProfile): string {
    const cityState = [profile.city, profile.state].filter(Boolean).join(', ');
    return [profile.streetAddress, [cityState, profile.zipCode].filter(Boolean).join(' ')]
      .filter(Boolean).join(', ') || 'Not on file';
  }

  formatDob(value: string | null): string {
    if (!value) return 'Not on file';
    const [year, month, day] = value.split('-');
    return `${month}/${day}/${year}`;
  }
}
