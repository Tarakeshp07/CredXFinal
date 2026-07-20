import { Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { EMPTY, catchError, distinctUntilChanged, interval, map, startWith, switchMap } from 'rxjs';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';

import { TripService } from '../../../core/services/trip.service';
import { DriverService } from '../../../core/services/driver.service';
import { TripStreamService } from '../../../core/services/trip-stream.service';
import { Trip } from '../../../core/models/trip.model';
import { ApiErrorResponse } from '../../../core/models/dashboard.model';
import { formatTripTimestamp } from '../../../core/utils/date-format.util';
import { environment } from '../../../../environments/environment';

const REQUESTS_PAGE_SIZE = 20;

/**
 * Driver-facing "incoming trip request" page.
 *
 * Renders the open-request pool (GET /api/trips/available) as actionable cards
 * and lets the driver Accept (POST /api/trips/{id}/accept). If the driver is
 * not AVAILABLE the empty-state card is shown and no pool data is loaded.
 *
 * Freshness comes from two sources: an SSE subscription to the pool topic,
 * which pushes the moment any trip enters or leaves REQUESTED, plus a slower
 * availability poll, because the driver's own status can change from the
 * toolbar toggle or from the server completing a trip.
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
  private readonly tripStream = inject(TripStreamService);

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
    // Availability poll. catchError is INSIDE the pipe so a transient failure
    // skips one tick rather than killing the stream for the page's lifetime -
    // which is what an error handler on the outer subscribe would do.
    interval(environment.pollingIntervalMs)
      .pipe(
        startWith(0),
        switchMap(() =>
          this.driverService.getMyDriverProfile().pipe(
            catchError(() => {
              this.error.set('Unable to load your driver profile.');
              this.loading.set(false);
              return EMPTY;
            })
          )
        ),
        map((profile) => profile.status === 'AVAILABLE'),
        distinctUntilChanged(),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((isAvailable) => {
        this.available.set(isAvailable);
        if (!isAvailable) {
          // Offline / on a trip: nothing in the pool is actionable.
          this.requests.set([]);
          this.loading.set(false);
          return;
        }
        this.refreshRequests();
      });

    if (environment.useSse) {
      // Any pool change re-reads the list rather than trying to patch it
      // locally: the event tells us something moved, and a re-read is both
      // simpler and immune to drift from a missed event.
      this.tripStream
        .streamAvailableRequests()
        .pipe(
          catchError(() => EMPTY),
          takeUntilDestroyed(this.destroyRef)
        )
        .subscribe(() => {
          if (this.available()) {
            this.refreshRequests();
          }
        });
    }
  }

  private refreshRequests(): void {
    this.tripService.getAvailableRequests(0, REQUESTS_PAGE_SIZE).subscribe({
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
