import { Component, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatIconModule } from '@angular/material/icon';
import { HttpErrorResponse } from '@angular/common/http';

import { AuthService } from '../../../core/services/auth.service';
import { ApiErrorResponse } from '../../../core/models/dashboard.model';
import { environment } from '../../../../environments/environment';

interface DemoAccount {
  label: string;
  email: string;
  password: string;
  icon: string;
}

/**
 * Accounts created by the backend's DataLoader on an empty database.
 *
 * Only rendered when environment.showDemoLogins is true. Keep that false
 * wherever DISPATCHHUB_SEED_ENABLED is false - the two go together, and
 * advertising credentials that do not exist is worse than not showing them.
 */
const DEMO_ACCOUNTS: DemoAccount[] = [
  { label: 'Rider', email: 'rider1@dispatchhub.com', password: 'Rider123!', icon: 'person' },
  { label: 'Driver', email: 'driver1@dispatchhub.com', password: 'Driver123!', icon: 'local_taxi' },
  { label: 'Admin', email: 'admin@dispatchhub.com', password: 'Admin123!', icon: 'shield_person' }
];

@Component({
  selector: 'app-login',
  standalone: true,
  imports: [
    CommonModule,
    ReactiveFormsModule,
    RouterLink,
    MatCardModule,
    MatFormFieldModule,
    MatInputModule,
    MatButtonModule,
    MatProgressSpinnerModule,
    MatIconModule
  ],
  templateUrl: './login.component.html',
  styleUrl: './login.component.scss'
})
export class LoginComponent {
  private readonly fb = inject(FormBuilder);
  private readonly authService = inject(AuthService);
  private readonly router = inject(Router);

  readonly loading = signal(false);
  readonly errorMessage = signal<string | null>(null);
  readonly hidePassword = signal(true);

  readonly form = this.fb.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', [Validators.required]]
  });

  readonly demoAccounts = DEMO_ACCOUNTS;
  readonly showDemoLogins = environment.showDemoLogins;

  /**
   * Fills the form with a seeded account. Deliberately does NOT auto-submit -
   * one click to fill, one to sign in, so it stays obvious what is being sent.
   */
  useDemoAccount(account: DemoAccount): void {
    this.form.setValue({ email: account.email, password: account.password });
    this.errorMessage.set(null);
  }

  submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    this.loading.set(true);
    this.errorMessage.set(null);

    const { email, password } = this.form.getRawValue();

    this.authService.login({ email: email!, password: password! }).subscribe({
      next: () => {
        this.loading.set(false);
        this.router.navigate(['/dashboard']);
      },
      error: (err: HttpErrorResponse) => {
        this.loading.set(false);
        const apiError = err.error as ApiErrorResponse | undefined;
        this.errorMessage.set(apiError?.message ?? 'Unable to log in. Please try again.');
      }
    });
  }
}
