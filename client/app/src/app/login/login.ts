// LOGIN PAGE: one page for every role. We send username + password;
// the server tells us the role, and we redirect to that role's dashboard.
import { Component } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth/auth.service';

@Component({
  selector: 'app-login',
  imports: [FormsModule, RouterLink],
  templateUrl: './login.html',
  styleUrl: './login.css',
})
export class Login {
  username = '';
  password = '';
  error = '';
  loading = false;

  constructor(private auth: AuthService, private router: Router) {}

  submit(): void {
    this.error = '';
    this.loading = true;
    this.auth.login(this.username.trim(), this.password).subscribe({
      next: response => {
        this.loading = false;
        const destination = response.user.role === 'ADMIN'
          ? '/admin'
          : response.user.role === 'ANALYST' ? '/analyst' : '/dashboard';
        void this.router.navigateByUrl(destination).then(navigated => {
          if (!navigated) this.error = 'Sign-in succeeded, but the dashboard could not be opened.';
        });
      },
      error: err => {
        this.loading = false;
        this.error = err.status === 401
          ? 'That username and password did not match. Please try again.'
          : err.status === 0 || err.name === 'TimeoutError'
            ? 'The sign-in service did not respond. Make sure the Java server is running.'
            : 'We could not reach your account. Please try again in a moment.';
      },
    });
  }
}
