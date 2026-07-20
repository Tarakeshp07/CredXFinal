import { Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { EMPTY, interval, startWith, switchMap } from 'rxjs';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';

import { TripService } from '../../../core/services/trip.service';
import { DriverService } from '../../../core/services/driver.service';
import { Trip } from '../../../core/models/trip.model';
import { ApiErrorResponse } from '../../../core/models/dashboard.model';
import { formatTripTimestamp } from '../../../core/utils/date-format.util';
import { environment } from '../../../../environments/environment';

const REQUESTS_PAGE_SIZE = 20;

/**
 * Driver-facing "incoming trip request" page.
 *
 * Polls the open-request pool (GET /api/trips/available) on an interval while
 * the driver is AVAILABLE, renders each REQUESTED trip as an actionable card,
 * and lets the driver Accept (POST /api/trips/{id}/accept). Ignored requests
 * drop off on the next poll. If the driver is not AVAILABLE the empty-state
 * card is shown and no request polling happens.
 *
 * TODO: swap the interval poll for a WebSocket/SSE push channel once the
 * backend exposes one (shared TODO with TripDetailComponent). The signal-based
 * state below is what a push implementation would update instead.
 */
@Component({
  selector: 'app-incoming-request',
  standalone: true,
  imports: [CommonModule, MatCardModule, MatIconModule, MatButtonModule, MatProgressSpinnerModule],
  templateUrl: './incoming-request.component.html',
  styleUrl: './incoming-request.component.scss'
})
export class IncomingRequestComponent implements OnInit {
  private readonly destroyRef = inject(DestroyRef);

  readonly loading = signal(true);
  readonly available = signal(false);
  readonly requests = signal<Trip[]>([]);
  readonly error = signal<string | null>(null);
  readonly actionError = signal<string | null>(null);
  // id of the trip whose Accept call is in flight, to disable just that button
  readonly accepting = signal<number | null>(null);

  readonly formatTimestamp = formatTripTimestamp;

  constructor(
    private tripService: TripService,
    private driverService: DriverService,
    private router: Router
  ) {}

  ngOnInit(): void {
    // Each tick: re-read availability, then fetch the open-request pool only
    // while AVAILABLE. Re-reading the profile keeps the page reactive if the
    // driver toggles availability elsewhere.
    interval(environment.pollingIntervalMs)
      .pipe(
        startWith(0),
        switchMap(() => this.driverService.getMyDriverProfile()),
        switchMap((profile) => {
          const isAvailable = profile.status === 'AVAILABLE';
          this.available.set(isAvailable);
          if (!isAvailable) {
            // Offline / on a trip: clear the list, stop request polling for
            // this tick, and settle the initial spinner.
            this.requests.set([]);
            this.loading.set(false);
            return EMPTY;
          }
          return this.tripService.getAvailableRequests(0, REQUESTS_PAGE_SIZE);
        }),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        next: (page) => {
          this.requests.set(page.content);
          this.error.set(null);
          this.loading.set(false);
        },
        error: () => {
          this.error.set('Unable to load incoming requests.');
          this.loading.set(false);
        }
      });
  }

  accept(trip: Trip): void {
    this.actionError.set(null);
    this.accepting.set(trip.id);
    this.tripService.acceptTrip(trip.id).subscribe({
      next: (accepted) => {
        this.accepting.set(null);
        this.router.navigate(['/trips', accepted.id]);
      },
      error: (err: HttpErrorResponse) => {
        this.accepting.set(null);
        const apiError = err.error as ApiErrorResponse | undefined;
        if (err.status === 409) {
          // Someone else accepted first, or the driver is no longer AVAILABLE
          // (BUG-03 race guard on the backend). Surface it and drop the card.
          this.actionError.set(
            apiError?.message ?? 'This request was just taken or you are no longer available.'
          );
          this.requests.update((list) => list.filter((r) => r.id !== trip.id));
        } else {
          this.actionError.set(apiError?.message ?? 'Unable to accept this request. Please try again.');
        }
      }
    });
  }
}
