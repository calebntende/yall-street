import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NgForm } from '@angular/forms';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { of, Subject } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthService } from '../auth/auth.service';
import { Register } from './register';

describe('Register', () => {
  let fixture: ComponentFixture<Register>;
  let register: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    register = vi.fn(() => of({
      username: 'investor',
      email: 'investor@example.com',
      role: 'CLIENT' as const,
      lastLoginAt: null,
    }));
    TestBed.configureTestingModule({
      imports: [Register],
      providers: [provideRouter([]), { provide: AuthService, useValue: { register } }],
    });
    fixture = TestBed.createComponent(Register);
    fixture.detectChanges();
  });

  afterEach(() => TestBed.resetTestingModule());

  async function submitForm(): Promise<void> {
    const form = fixture.nativeElement.querySelector('form') as HTMLFormElement;
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  async function fillRequiredFields(dateOfBirth: string): Promise<void> {
    Object.assign(fixture.componentInstance, {
      firstName: 'Taylor',
      lastName: 'Investor',
      dateOfBirth,
      citizenshipStatus: 'US_CITIZEN',
      username: 'investor',
      email: 'investor@example.com',
      password: 'strongpassword',
      confirmPassword: 'strongpassword',
    });
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  it('keeps submit available and identifies missing required fields', async () => {
    const button = fixture.nativeElement.querySelector('button[type="submit"]') as HTMLButtonElement;
    expect(button.disabled).toBe(false);

    await submitForm();

    expect(register).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent)
      .toContain('complete the required fields');
    expect(fixture.nativeElement.querySelector('#first-name').classList)
      .toContain('ng-invalid');
  });

  it('rejects a date after the latest eligible birthday', async () => {
    const [year, month, day] = fixture.componentInstance.maxDateOfBirth.split('-').map(Number);
    const tooYoungDate = new Date(year, month - 1, day + 1);
    const dateOfBirth = [
      tooYoungDate.getFullYear().toString().padStart(4, '0'),
      (tooYoungDate.getMonth() + 1).toString().padStart(2, '0'),
      tooYoungDate.getDate().toString().padStart(2, '0'),
    ].join('-');
    await fillRequiredFields(dateOfBirth);

    await submitForm();

    expect(register).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent)
      .toContain('at least 18 years old');
  });

  it('accepts the latest eligible birthday and sends the API date format', async () => {
    await fillRequiredFields(fixture.componentInstance.maxDateOfBirth);

    await submitForm();

    const [year, month, day] = fixture.componentInstance.maxDateOfBirth.split('-');
    expect(register).toHaveBeenCalledWith(
      'investor',
      'investor@example.com',
      'strongpassword',
      `${month}/${day}/${year}`,
      {
        citizenshipStatus: 'US_CITIZEN',
        streetAddress: '',
        city: '',
        state: '',
        zipCode: '',
      },
    );
    expect(fixture.componentInstance.registered).toBe(true);
  });

  it('shows progress while registering and the success state when the request completes', async () => {
    const response = new Subject<{
      username: string;
      email: string;
      role: 'CLIENT';
      lastLoginAt: null;
    }>();
    register.mockReturnValue(response);
    await fillRequiredFields(fixture.componentInstance.maxDateOfBirth);

    await submitForm();

    expect((fixture.nativeElement.querySelector('button[type="submit"]') as HTMLButtonElement).disabled)
      .toBe(true);
    expect(fixture.nativeElement.querySelector('[role="status"]').textContent)
      .toContain('Creating your account');

    response.next({
      username: 'investor',
      email: 'investor@example.com',
      role: 'CLIENT',
      lastLoginAt: null,
    });
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Account registered');
  });
});
