import { Component, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { MatSidenavModule } from '@angular/material/sidenav';
import { MatToolbarModule } from '@angular/material/toolbar';
import { MatListModule } from '@angular/material/list';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatMenuModule } from '@angular/material/menu';
import { MatSlideToggleModule, MatSlideToggleChange } from '@angular/material/slide-toggle';
import { MatTooltipModule } from '@angular/material/tooltip';

import { AuthService } from '../../../core/services/auth.service';
import { DriverService } from '../../../core/services/driver.service';
import { DriverStatus } from '../../../core/models/driver.model';

interface NavLink {
  label: string;
  path: string;
  icon: string;
}

@Component({
  selector: 'app-main-layout',
  standalone: true,
  imports: [
    CommonModule,
    RouterLink,
    RouterLinkActive,
    RouterOutlet,
    MatSidenavModule,
    MatToolbarModule,
    MatListModule,
    MatIconModule,
    MatButtonModule,
    MatMenuModule,
    MatSlideToggleModule,
    MatTooltipModule
  ],
  templateUrl: './main-layout.component.html',
  styleUrl: './main-layout.component.scss'
})
export class MainLayoutComponent {
  private readonly authService = inject(AuthService);
  private readonly driverService = inject(DriverService);
  private readonly router = inject(Router);

  readonly currentUser = this.authService.currentUser;

  // Driver availability lives in the toolbar rather than on a page: a driver
  // needs to flip it from anywhere, and until they are AVAILABLE the backend
  // rejects every accept with DriverUnavailableException.
  readonly driverStatus = signal<DriverStatus | null>(null);
  readonly availabilityPending = signal(false);
  readonly availabilityError = signal<string | null>(null);

  readonly isDriver = computed(() => this.authService.currentRole() === 'DRIVER');
  readonly isAvailable = computed(() => this.driverStatus() === 'AVAILABLE');
  // A driver mid-trip must not be able to flip themselves offline underneath
  // an active trip - the server owns that transition on completion.
  readonly availabilityLocked = computed(
    () => this.driverStatus() === 'ON_TRIP' || this.availabilityPending()
  );

  readonly navLinks = computed<NavLink[]>(() => {
    const role = this.authService.currentRole();
    const links: NavLink[] = [{ label: 'Dashboard', path: '/dashboard', icon: 'dashboard' }];

    if (role === 'ADMIN') {
      links.push(
        { label: 'Trips', path: '/trips', icon: 'local_taxi' },
        { label: 'Drivers', path: '/drivers', icon: 'badge' }
      );
    }

    if (role === 'RIDER') {
      links.push(
        { label: 'Request a ride', path: '/request-ride', icon: 'add_road' },
        { label: 'My trip history', path: '/trip-history', icon: 'history' }
      );
    }

    if (role === 'DRIVER') {
      links.push(
        { label: 'Incoming requests', path: '/incoming-requests', icon: 'notifications_active' },
        { label: 'Earnings', path: '/earnings', icon: 'account_balance_wallet' }
      );
    }

    return links;
  });

  constructor() {
    if (this.isDriver()) {
      this.driverService.getMyDriverProfile().subscribe({
        next: (profile) => this.driverStatus.set(profile.status),
        error: () => this.availabilityError.set('Could not load your availability.')
      });
    }
  }

  onAvailabilityToggle(change: MatSlideToggleChange): void {
    const next: DriverStatus = change.checked ? 'AVAILABLE' : 'OFFLINE';
    const previous = this.driverStatus();

    this.availabilityPending.set(true);
    this.availabilityError.set(null);

    this.driverService.updateAvailability({ status: next }).subscribe({
      next: (profile) => {
        this.driverStatus.set(profile.status);
        this.availabilityPending.set(false);
      },
      error: () => {
        // Roll the toggle back so the UI never claims a status the server rejected.
        this.driverStatus.set(previous);
        this.availabilityPending.set(false);
        this.availabilityError.set('Could not update your availability.');
      }
    });
  }

  logout(): void {
    this.authService.logout();
    this.router.navigate(['/login']);
  }
}
