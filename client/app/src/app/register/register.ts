import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectorRef, Component, inject } from '@angular/core';
import { FormsModule, NgForm } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TimeoutError } from 'rxjs';
import { AuthService } from '../auth/auth.service';

@Component({
  selector: 'app-register',
  imports: [FormsModule, RouterLink],
  templateUrl: './register.html',
  styleUrl: './register.css',
})
export class Register {
  firstName = '';
  middleName = '';
  lastName = '';
  dateOfBirth = '';
  citizenshipStatus = '';
  phoneNumber = '';
  streetAddress = '';
  city = '';
  state = '';
  zipCode = '';
  username = '';
  email = '';
  password = '';
  confirmPassword = '';
  submitted = false;
  readonly maxDateOfBirth = this.getLatestEligibleBirthDate();
  error = '';
  loading = false;
  registered = false;
  private readonly changeDetector = inject(ChangeDetectorRef);

  constructor(private auth: AuthService) {}

  get passwordMismatch(): boolean {
    return !!this.confirmPassword && this.password !== this.confirmPassword
      || this.submitted && this.password !== this.confirmPassword;
  }

  submit(form: NgForm): void {
    this.submitted = true;
    this.error = '';
    this.registered = false;
    form.control.markAllAsTouched();

    if (form.invalid) {
      this.error = 'Please complete the required fields and correct the highlighted information.';
      return;
    }

    if (!this.isAtLeast18(this.dateOfBirth)) {
      this.error = 'You must be at least 18 years old to create an account. Check your date of birth.';
      return;
    }

    if (this.password !== this.confirmPassword) {
      this.error = 'Passwords do not match.';
      return;
    }

    this.loading = true;
    this.auth.register(this.username.trim(), this.email.trim(), this.password, this.formatDateOfBirth(this.dateOfBirth), {
      citizenshipStatus: this.citizenshipStatus,
      streetAddress: this.streetAddress.trim(),
      city: this.city.trim(),
      state: this.state.trim(),
      zipCode: this.zipCode.trim(),
    }).subscribe({
      next: () => {
        this.loading = false;
        this.registered = true;
        this.clearForm();
        this.password = '';
        this.confirmPassword = '';
        this.changeDetector.markForCheck();
      },
      error: (err: unknown) => {
        this.loading = false;
        const httpError = err instanceof HttpErrorResponse ? err : null;
        const serverMessage = httpError?.error && typeof httpError.error === 'object'
          && typeof httpError.error.error === 'string' ? httpError.error.error : null;
        this.error = serverMessage
          ?? (err instanceof TimeoutError
            ? 'Account creation timed out. Check your connection and try again.'
            : httpError?.status === 0
            ? 'Could not connect to the server. Please try again.'
            : 'Could not create your account. Please try again.');
        this.changeDetector.markForCheck();
      },
    });
  }

  private isAtLeast18(value: string): boolean {
    const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
    if (!match) return false;

    const year = Number(match[1]);
    const month = Number(match[2]);
    const day = Number(match[3]);
    const birthDate = new Date(0);
    birthDate.setHours(0, 0, 0, 0);
    birthDate.setFullYear(year, month - 1, day);

    if (year < 1
      || birthDate.getFullYear() !== year
      || birthDate.getMonth() !== month - 1
      || birthDate.getDate() !== day) {
      return false;
    }

    return value <= this.maxDateOfBirth;
  }

  private getLatestEligibleBirthDate(): string {
    const today = new Date();
    const month = today.getMonth();
    const latest = new Date(0);
    latest.setHours(0, 0, 0, 0);
    latest.setFullYear(today.getFullYear() - 18, month, today.getDate());
    if (latest.getMonth() !== month) latest.setDate(0);

    return [
      latest.getFullYear().toString().padStart(4, '0'),
      (latest.getMonth() + 1).toString().padStart(2, '0'),
      latest.getDate().toString().padStart(2, '0'),
    ].join('-');
  }

  private formatDateOfBirth(value: string): string {
    const [year, month, day] = value.split('-');
    return `${month}/${day}/${year}`;
  }

  private clearForm(): void {
    this.firstName = '';
    this.middleName = '';
    this.lastName = '';
    this.dateOfBirth = '';
    this.citizenshipStatus = '';
    this.phoneNumber = '';
    this.streetAddress = '';
    this.city = '';
    this.state = '';
    this.zipCode = '';
    this.username = '';
    this.email = '';
  }
}
