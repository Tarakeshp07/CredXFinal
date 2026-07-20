import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Observable, interval, startWith, switchMap } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { MatCardModule } from '@angular/material/card';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatDividerModule } from '@angular/material/divider';

import { TripService } from '../../../core/services/trip.service';
import { AuthService } from '../../../core/services/auth.service';
import { Trip } from '../../../core/models/trip.model';
import { TripStatusChipComponent } from '../../shared/components/trip-status-chip.component';
import { formatTripTimestamp } from '../../../core/utils/date-format.util';
import { environment } from '../../../../environments/environment';

@Component({
  selector: 'app-trip-detail',
  standalone: true,
  imports: [
    CommonModule,
    MatCardModule,
    MatProgressSpinnerModule,
    MatIconModule,
    MatButtonModule,
    MatDividerModule,
    TripStatusChipComponent
  ],
  templateUrl: './trip-detail.component.html',
  styleUrl: './trip-detail.component.scss'
})
export class TripDetailComponent implements OnInit {
  private readonly destroyRef = inject(DestroyRef);
  private readonly authService = inject(AuthService);

  readonly loading = signal(true);
  readonly notFound = signal(false);
  readonly actionPending = signal(false);
  readonly actionError = signal<string | null>(null);
  // Signal holding the latest polled state of the trip - a real-time detail
  // view without needing a full WebSocket/SSE stack yet.
  readonly trip = signal<Trip | null>(null);

  readonly formatTimestamp = formatTripTimestamp;

  // Each guard mirrors the exact transition rule enforced in TripService, so
  // the UI only ever offers an action the server will accept. The server stays
  // the authority - these just avoid presenting a button that 409s.
  private readonly role = this.authService.currentRole;
  private readonly isDriver = computed(() => this.role() === 'DRIVER');

  readonly canAccept = computed(() => this.isDriver() && this.trip()?.status === 'REQUESTED');
  readonly canArrive = computed(() => this.isDriver() && this.trip()?.status === 'ACCEPTED');
  // TripService.startTrip accepts ACCEPTED or ARRIVED, so a driver may skip the
  // explicit arrive step.
  readonly canStart = computed(() => {
    const status = this.trip()?.status;
    return this.isDriver() && (status === 'ACCEPTED' || status === 'ARRIVED');
  });
  readonly canComplete = computed(() => this.isDriver() && this.trip()?.status === 'IN_PROGRESS');
  readonly canCancel = computed(() => {
    const status = this.trip()?.status;
    return !!status && status !== 'COMPLETED' && status !== 'CANCELLED';
  });
  readonly hasActions = computed(
    () => this.canAccept() || this.canArrive() || this.canStart() || this.canComplete() || this.canCancel()
  );

  private tripId!: number;

  constructor(
    private route: ActivatedRoute,
    private router: Router,
    private tripService: TripService
  ) {}

  ngOnInit(): void {
    this.tripId = Number(this.route.snapshot.paramMap.get('id'));

    if (!this.tripId) {
      this.notFound.set(true);
      this.loading.set(false);
      return;
    }

    // TODO: replace this interval-based poll with a real-time push channel
    // (WebSocket via STOMP, or Server-Sent Events) once the backend exposes
    // one. Polling is a deliberate placeholder - the signal-based `trip()`
    // state below is what a future push implementation would update instead.
    interval(environment.pollingIntervalMs)
      .pipe(
        startWith(0),
        switchMap(() => this.tripService.getTripById(this.tripId)),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        next: (trip) => {
          this.trip.set(trip);
          this.loading.set(false);
        },
        error: () => {
          this.notFound.set(true);
          this.loading.set(false);
        }
      });
  }

  accept(): void {
    this.runAction(this.tripService.acceptTrip(this.tripId));
  }

  arrive(): void {
    this.runAction(this.tripService.markArrived(this.tripId));
  }

  start(): void {
    this.runAction(this.tripService.startTrip(this.tripId));
  }

  complete(): void {
    this.runAction(this.tripService.completeTrip(this.tripId));
  }

  cancel(): void {
    this.runAction(this.tripService.cancelTrip(this.tripId));
  }

  /**
   * Every action funnels through here so the trip signal, the pending flag and
   * error reporting behave identically regardless of which button was pressed.
   */
  private runAction(action$: Observable<Trip>): void {
    this.actionPending.set(true);
    this.actionError.set(null);

    action$.subscribe({
      next: (trip) => {
        this.trip.set(trip);
        this.actionPending.set(false);
      },
      error: (err: HttpErrorResponse) => {
        this.actionPending.set(false);
        // 409 carries the InvalidTripStateException text, which is already
        // written for a human ("Trip is no longer available to accept").
        this.actionError.set(err.error?.message ?? 'That action could not be completed.');
      }
    });
  }

  goBack(): void {
    // /trips is ADMIN-only; sending a rider or driver there just bounces them
    // off roleGuard into the dashboard.
    this.router.navigate([this.role() === 'ADMIN' ? '/trips' : '/dashboard']);
  }
}
