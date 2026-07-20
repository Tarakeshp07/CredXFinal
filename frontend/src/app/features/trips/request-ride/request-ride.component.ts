import { Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { EMPTY, catchError, debounceTime, distinctUntilChanged, startWith, switchMap, tap } from 'rxjs';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';

import { TripService } from '../../../core/services/trip.service';
import { FareEstimateResponse } from '../../../core/models/trip.model';
import { ApiErrorResponse } from '../../../core/models/dashboard.model';

/**
 * NOTE: pickup/dropoff coordinates here are hardcoded placeholders. A real
 * implementation would geocode the typed addresses (e.g. via a maps
 * provider's Places/Geocoding API) to get lat/lng - out of scope for this
 * challenge, so we just use fixed San Francisco coordinates so the fare
 * estimate + trip request endpoints have something valid to work with.
 *
 * Because the coordinates are fixed, the re-fetched estimate currently resolves
 * to the same amount every time. The stream below is still wired up correctly so
 * that swapping these constants for geocoded values makes the preview live with
 * no further changes.
 */
const PLACEHOLDER_PICKUP = { lat: 37.7749, lng: -122.4194 };
const PLACEHOLDER_DROPOFF = { lat: 37.7849, lng: -122.4094 };

/** Delay before a keystroke triggers a re-estimate. */
const ESTIMATE_DEBOUNCE_MS = 300;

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

  readonly fareEstimate = signal<FareEstimateResponse | null>(null);
  readonly estimating = signal(false);
  readonly estimateError = signal(false);
  readonly submitting = signal(false);
  readonly submitError = signal<string | null>(null);

  ngOnInit(): void {
    // Live preview: re-estimate whenever the rider edits either address.
    // startWith drives the initial on-load estimate through the same path, so
    // there is only one place that sets fareEstimate.
    this.form.valueChanges
      .pipe(
        startWith(this.form.getRawValue()),
        debounceTime(ESTIMATE_DEBOUNCE_MS),
        distinctUntilChanged(
          (a, b) => a.pickupAddress === b.pickupAddress && a.dropoffAddress === b.dropoffAddress
        ),
        tap(() => {
          this.estimating.set(true);
          this.estimateError.set(false);
        }),
        // switchMap cancels an in-flight estimate when a newer edit arrives, so
        // a slow early response can never overwrite a newer one.
        switchMap(() =>
          this.tripService
            .estimateFare({
              pickupLat: PLACEHOLDER_PICKUP.lat,
              pickupLng: PLACEHOLDER_PICKUP.lng,
              dropoffLat: PLACEHOLDER_DROPOFF.lat,
              dropoffLng: PLACEHOLDER_DROPOFF.lng
            })
            .pipe(
              // catchError sits INSIDE switchMap: a failed estimate completes
              // the inner observable only. Placed outside, one error would kill
              // the outer valueChanges stream and freeze the preview for good -
              // the exact bug we are fixing.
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

    this.submitting.set(true);
    this.submitError.set(null);

    const raw = this.form.getRawValue();

    this.tripService
      .requestTrip({
        pickupLat: PLACEHOLDER_PICKUP.lat,
        pickupLng: PLACEHOLDER_PICKUP.lng,
        pickupAddress: raw.pickupAddress!,
        dropoffLat: PLACEHOLDER_DROPOFF.lat,
        dropoffLng: PLACEHOLDER_DROPOFF.lng,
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
