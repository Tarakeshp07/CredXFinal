import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormBuilder, FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { EMPTY, catchError, debounceTime, distinctUntilChanged, filter, switchMap, tap } from 'rxjs';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';

import { TripService } from '../../../core/services/trip.service';
import { FareEstimateResponse } from '../../../core/models/trip.model';
import { GeocodeResult } from '../../../core/models/geocode.model';
import { ApiErrorResponse } from '../../../core/models/dashboard.model';

/** Delay before a keystroke triggers a geocode lookup. */
const GEOCODE_DEBOUNCE_MS = 400;

@Component({
  selector: 'app-request-ride',
  standalone: true,
  imports: [
    CommonModule,
    ReactiveFormsModule,
    MatCardModule,
    MatFormFieldModule,
    MatInputModule,
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule
  ],
  templateUrl: './request-ride.component.html',
  styleUrl: './request-ride.component.scss'
})
export class RequestRideComponent implements OnInit {
  private readonly destroyRef = inject(DestroyRef);
  private readonly fb = inject(FormBuilder);
  private readonly tripService = inject(TripService);
  private readonly router = inject(Router);

  readonly form = this.fb.group({
    pickupAddress: ['', [Validators.required]],
    // Required to match @NotBlank on the server's TripRequest.dropoffAddress -
    // without this the form happily submits something the API rejects.
    dropoffAddress: ['', [Validators.required]]
  });

  // Coordinates come from the geocoder now. Previously these were two hardcoded
  // San Francisco constants, which meant the fare estimate was identical no
  // matter what the rider typed.
  readonly pickupCoords = signal<GeocodeResult | null>(null);
  readonly dropoffCoords = signal<GeocodeResult | null>(null);
  readonly pickupResolving = signal(false);
  readonly dropoffResolving = signal(false);

  readonly fareEstimate = signal<FareEstimateResponse | null>(null);
  readonly estimating = signal(false);
  readonly estimateError = signal(false);
  readonly submitting = signal(false);
  readonly submitError = signal<string | null>(null);

  /** Both endpoints must be resolved before a trip can be requested. */
  readonly canSubmit = computed(
    () => this.pickupCoords() !== null && this.dropoffCoords() !== null && !this.submitting()
  );

  ngOnInit(): void {
    this.wireGeocoding(this.form.controls.pickupAddress, this.pickupCoords, this.pickupResolving);
    this.wireGeocoding(this.form.controls.dropoffAddress, this.dropoffCoords, this.dropoffResolving);
    this.wireFareEstimate();
  }

  /**
   * Debounced address -> coordinates lookup for one field.
   *
   * catchError sits INSIDE switchMap so a failed lookup completes only the
   * inner observable. Outside, a single error would kill the outer
   * valueChanges stream and the field would stop resolving for good.
   */
  private wireGeocoding(
    control: FormControl<string | null>,
    coords: ReturnType<typeof signal<GeocodeResult | null>>,
    resolving: ReturnType<typeof signal<boolean>>
  ): void {
    control.valueChanges
      .pipe(
        debounceTime(GEOCODE_DEBOUNCE_MS),
        distinctUntilChanged(),
        tap(() => {
          // Clear immediately: stale coordinates paired with a newly typed
          // address is the one state that could book the wrong trip.
          coords.set(null);
          resolving.set(false);
        }),
        filter((address): address is string => !!address && address.trim().length >= 3),
        tap(() => resolving.set(true)),
        switchMap((address) =>
          this.tripService.geocode(address).pipe(
            catchError(() => {
              resolving.set(false);
              return EMPTY;
            })
          )
        ),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((result) => {
        coords.set(result);
        resolving.set(false);
      });
  }

  /**
   * Re-estimates whenever either resolved coordinate changes - driven off the
   * coordinate signals rather than raw form input, so the estimate reflects
   * where the rider is actually going.
   */
  private wireFareEstimate(): void {
    toObservable(computed(() => ({ pickup: this.pickupCoords(), dropoff: this.dropoffCoords() })))
      .pipe(
        filter((c): c is { pickup: GeocodeResult; dropoff: GeocodeResult } =>
          c.pickup !== null && c.dropoff !== null
        ),
        tap(() => {
          this.estimating.set(true);
          this.estimateError.set(false);
        }),
        // switchMap cancels an in-flight estimate when a newer edit arrives, so
        // a slow early response can never overwrite a newer one.
        switchMap(({ pickup, dropoff }) =>
          this.tripService
            .estimateFare({
              pickupLat: pickup.lat,
              pickupLng: pickup.lng,
              dropoffLat: dropoff.lat,
              dropoffLng: dropoff.lng
            })
            .pipe(
              catchError(() => {
                this.estimating.set(false);
                this.estimateError.set(true);
                return EMPTY;
              })
            )
        ),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((estimate) => {
        this.fareEstimate.set(estimate);
        this.estimating.set(false);
      });
  }

  submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    const pickup = this.pickupCoords();
    const dropoff = this.dropoffCoords();
    // Guard rather than fall back to placeholder coordinates: booking a trip to
    // the wrong place is worse than refusing to book one.
    if (!pickup || !dropoff) {
      this.submitError.set('Waiting for both addresses to resolve.');
      return;
    }

    this.submitting.set(true);
    this.submitError.set(null);

    const raw = this.form.getRawValue();

    this.tripService
      .requestTrip({
        pickupLat: pickup.lat,
        pickupLng: pickup.lng,
        pickupAddress: raw.pickupAddress!,
        dropoffLat: dropoff.lat,
        dropoffLng: dropoff.lng,
        dropoffAddress: raw.dropoffAddress!
      })
      .subscribe({
        next: (trip) => {
          this.submitting.set(false);
          this.router.navigate(['/trips', trip.id]);
        },
        error: (err: HttpErrorResponse) => {
          this.submitting.set(false);
          this.submitError.set(this.toRiderMessage(err));
        }
      });
  }

  /**
   * Turns an ApiErrorResponse into something worth showing a rider.
   *
   * A 400 from bean validation carries the generic "Validation failed for one or
   * more fields" in `message`; the actionable text is in `fieldErrors`, so
   * prefer that when present.
   */
  private toRiderMessage(err: HttpErrorResponse): string {
    const apiError = err.error as ApiErrorResponse | undefined;

    // 429 first: the server's own message is accurate but reads like an API
    // error. Retry-After is only readable because SecurityConfig exposes it.
    if (err.status === 429) {
      const retryAfter = err.headers.get('Retry-After');
      return retryAfter
        ? `You're requesting rides too quickly. Try again in ${retryAfter} seconds.`
        : `You're requesting rides too quickly. Try again in a moment.`;
    }

    const fieldMessages = apiError?.fieldErrors?.map((fe) => fe.message).filter(Boolean) ?? [];
    if (fieldMessages.length > 0) {
      return fieldMessages.join(' ');
    }

    if (apiError?.message) {
      return apiError.message;
    }

    // status 0 means the request never reached the server (offline, CORS, DNS).
    return err.status === 0
      ? 'Could not reach the server. Check your connection and try again.'
      : 'Unable to request your ride. Please try again.';
  }
}
