import { Component, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute } from '@angular/router';
import { MatCardModule } from '@angular/material/card';
import { MatTableModule } from '@angular/material/table';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { switchMap } from 'rxjs';

import { DriverService } from '../../../core/services/driver.service';
import { AuthService } from '../../../core/services/auth.service';
import { DriverEarnings } from '../../../core/models/earnings.model';
import { StatCardComponent } from '../../shared/components/stat-card.component';
import { formatTripTimestamp } from '../../../core/utils/date-format.util';

/**
 * Driver earnings page.
 *
 * A DRIVER always sees their own figures - the id is resolved from their own
 * profile, never from the URL, so there is nothing to tamper with. An ADMIN can
 * target a specific driver via /drivers/:id/earnings. The server enforces both
 * rules independently (EarningsService#assertMayViewEarnings); this only
 * decides which id to ask for.
 */
@Component({
  selector: 'app-driver-earnings',
  standalone: true,
  imports: [
    CommonModule,
    MatCardModule,
    MatTableModule,
    MatIconModule,
    MatButtonModule,
    MatProgressSpinnerModule,
    StatCardComponent
  ],
  templateUrl: './driver-earnings.component.html',
  styleUrl: './driver-earnings.component.scss'
})
export class DriverEarningsComponent implements OnInit {
  private readonly driverService = inject(DriverService);
  private readonly authService = inject(AuthService);
  private readonly route = inject(ActivatedRoute);

  readonly displayedColumns = ['completedAt', 'route', 'distance', 'surge', 'fare'];
  readonly formatTimestamp = formatTripTimestamp;

  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly earnings = signal<DriverEarnings | null>(null);

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.error.set(null);

    const routeId = this.route.snapshot.paramMap.get('id');

    const earnings$ = routeId
      ? this.driverService.getEarnings(Number(routeId))
      : this.driverService
          .getMyDriverProfile()
          .pipe(switchMap((profile) => this.driverService.getEarnings(profile.id)));

    earnings$.subscribe({
      next: (earnings) => {
        this.earnings.set(earnings);
        this.loading.set(false);
      },
      error: () => {
        this.error.set('Unable to load earnings right now.');
        this.loading.set(false);
      }
    });
  }

  money(value: number | null | undefined): string {
    return value == null ? '—' : `$${value.toFixed(2)}`;
  }

  /**
   * Renders an em dash rather than "1.0x" when the multiplier is absent: those
   * trips predate surge pricing, and showing 1.0x would assert something about
   * their pricing that was never recorded.
   */
  surge(value: number | null): string {
    return value == null ? '—' : `${value.toFixed(1)}×`;
  }

  commissionLabel(): string {
    const rate = this.earnings()?.commissionRate;
    return rate == null ? 'Platform commission' : `Platform commission (${(rate * 100).toFixed(0)}%)`;
  }

  isAdminView(): boolean {
    return this.authService.currentRole() === 'ADMIN';
  }
}
