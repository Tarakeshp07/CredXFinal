import { HttpErrorResponse, HttpEvent, HttpHandlerFn, HttpInterceptorFn, HttpRequest } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { BehaviorSubject, Observable, catchError, filter, switchMap, take, throwError } from 'rxjs';
import { AuthService } from '../services/auth.service';

/**
 * On 401: transparently refresh the access token once and replay the failed
 * request. Only if the refresh itself fails do we clear the session and bounce
 * to /login. Other error statuses are passed through for the calling component
 * to handle (e.g. surfacing a validation message, or the 429 retry hint).
 *
 * Single-flight refresh state lives at module scope on purpose: functional
 * interceptors are invoked per request, so instance state would not be shared
 * and every concurrent 401 would start its own refresh. Refresh tokens rotate
 * and are single-use, so a burst of parallel refreshes looks exactly like token
 * reuse to the server, which revokes the whole family and logs the user out.
 * Hence: exactly one refresh in flight, everyone else queues behind it.
 */
let refreshInProgress = false;
const refreshedToken$ = new BehaviorSubject<string | null>(null);

function withToken(request: HttpRequest<unknown>, token: string): HttpRequest<unknown> {
  return request.clone({ setHeaders: { Authorization: `Bearer ${token}` } });
}

export const errorInterceptor: HttpInterceptorFn = (req, next) => {
  const authService = inject(AuthService);
  const router = inject(Router);

  return next(req).pipe(
    catchError((error: HttpErrorResponse) => {
      if (error.status !== 401) {
        return throwError(() => error);
      }

      // A 401 from an auth endpoint is terminal. Retrying would recurse:
      // /auth/refresh 401s -> refresh -> 401s -> ...
      if (req.url.includes('/auth/')) {
        return throwError(() => error);
      }

      return handleUnauthorized(req, next, authService, router, error);
    })
  );
};

function handleUnauthorized(
  req: HttpRequest<unknown>,
  next: HttpHandlerFn,
  authService: AuthService,
  router: Router,
  originalError: HttpErrorResponse
): Observable<HttpEvent<unknown>> {
  if (refreshInProgress) {
    // Wait for the in-flight refresh, then retry with the token it produced.
    return refreshedToken$.pipe(
      filter((token): token is string => token !== null),
      take(1),
      switchMap((token) => next(withToken(req, token)))
    );
  }

  refreshInProgress = true;
  // Cleared before starting so queued requests wait for THIS refresh instead of
  // immediately replaying the token from a previous cycle.
  refreshedToken$.next(null);

  return authService.refresh().pipe(
    switchMap((response) => {
      refreshInProgress = false;
      refreshedToken$.next(response.token);
      return next(withToken(req, response.token));
    }),
    catchError(() => {
      refreshInProgress = false;
      // clearSession rather than logout: the refresh token is already dead, so
      // POSTing it to /auth/logout is pointless noise.
      authService.clearSession();
      router.navigate(['/login']);
      return throwError(() => originalError);
    })
  );
}
